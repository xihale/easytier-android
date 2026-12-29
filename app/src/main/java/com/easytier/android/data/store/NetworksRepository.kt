package com.easytier.android.data.store

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private val Context.networksDataStore by preferencesDataStore(name = "networks")

internal interface NetworksSource {
    val networks: Flow<List<SavedNetwork>>
}

/**
 * 已保存网络配置仓库（DataStore 持久化）。
 * 每个 SavedNetwork 以 instance_id 为 key 存储 JSON。
 */
class NetworksRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val decodeNetwork: (String) -> SavedNetwork = { raw -> DEFAULT_JSON.decodeFromString(raw) },
) : NetworksSource {
    constructor(
        context: Context,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        dataStore = context.networksDataStore,
        scope = scope,
    )

    private data class CachedEntry(
        val rawJson: String,
        val network: SavedNetwork,
    )

    private val decodeCache = ConcurrentHashMap<String, CachedEntry>()

    override val networks: Flow<List<SavedNetwork>> =
        dataStore.data
            // DataStore 读取中途文件损坏/IO 异常会让整个 Flow 永久报错，UI 卡死在加载态；
            // 这里降级为空配置并记日志，让用户至少还能新建/重建网络。
            .catch { e ->
                if (e is IOException) {
                    Log.w(TAG, "Failed to read networks prefs", e)
                    emit(emptyPreferences())
                } else {
                    throw e
                }
            }.map { prefs -> decodeAll(prefs) }
            .flowOn(decodeDispatcher)
            .shareIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L, replayExpirationMillis = 0L),
                replay = 1,
            )

    suspend fun save(network: SavedNetwork) {
        dataStore.edit { prefs ->
            val encoded = DEFAULT_JSON.encodeToString(network)
            prefs[stringPreferencesKey(network.id)] = encoded
            decodeCache[network.id] = CachedEntry(encoded, network)
        }
    }

    suspend fun saveAll(networks: List<SavedNetwork>) {
        if (networks.isEmpty()) return
        dataStore.edit { prefs ->
            for (network in networks) {
                val encoded = DEFAULT_JSON.encodeToString(network)
                prefs[stringPreferencesKey(network.id)] = encoded
                decodeCache[network.id] = CachedEntry(encoded, network)
            }
        }
    }

    /** Atomically replaces all saved networks in a single DataStore edit transaction. */
    suspend fun replaceAll(networks: List<SavedNetwork>) {
        dataStore.edit { prefs ->
            prefs.clear()
            decodeCache.clear()
            for (network in networks) {
                val encoded = DEFAULT_JSON.encodeToString(network)
                prefs[stringPreferencesKey(network.id)] = encoded
                decodeCache[network.id] = CachedEntry(encoded, network)
            }
        }
    }

    suspend fun markUsed(
        ids: Collection<String>,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        if (ids.isEmpty()) return
        val targetIds = ids.toSet()
        dataStore.edit { prefs ->
            for (id in targetIds) {
                val key = stringPreferencesKey(id)
                val existing = decodeEntry(id, prefs[key]) ?: continue
                val updated = existing.copy(lastUsedAt = timestamp)
                val encoded = DEFAULT_JSON.encodeToString(updated)
                prefs[key] = encoded
                decodeCache[id] = CachedEntry(encoded, updated)
            }
        }
    }

    suspend fun delete(id: String) {
        dataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey(id))
        }
        decodeCache.remove(id)
    }

    suspend fun deleteAll(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dataStore.edit { prefs ->
            for (id in ids) {
                prefs.remove(stringPreferencesKey(id))
            }
        }
        for (id in ids) {
            decodeCache.remove(id)
        }
    }

    suspend fun getAll(): List<SavedNetwork> =
        withContext(decodeDispatcher) {
            decodeAll(dataStore.data.first())
        }

    suspend fun get(id: String): SavedNetwork? =
        withContext(decodeDispatcher) {
            val rawValue = dataStore.data.first().asMap()[stringPreferencesKey(id)]
            if (rawValue == null) {
                decodeCache.remove(id)
                null
            } else {
                decodeEntry(id, rawValue)
            }
        }

    private fun decodeAll(prefs: Preferences): List<SavedNetwork> {
        val entries = prefs.asMap()
        val activeKeys = HashSet<String>(entries.size)
        val result = ArrayList<SavedNetwork>(entries.size)
        for ((prefKey, rawValue) in entries) {
            val keyName = prefKey.name
            activeKeys.add(keyName)
            decodeEntry(keyName, rawValue)?.let { result.add(it) }
        }
        decodeCache.keys.retainAll(activeKeys)
        result.sortBy { it.createdAt }
        return result
    }

    private fun decodeEntry(
        key: String,
        rawValue: Any?,
    ): SavedNetwork? {
        val rawJson =
            rawValue as? String ?: run {
                decodeCache.remove(key)
                return null
            }
        val fast = decodeCache[key]
        if (fast != null && fast.rawJson == rawJson) {
            return fast.network
        }
        return decodeCache
            .compute(key) { _, existing ->
                if (existing != null && existing.rawJson == rawJson) {
                    existing
                } else {
                    val decoded =
                        runCatching { decodeNetwork(rawJson) }
                            .onFailure { e -> Log.w(TAG, "Skipping corrupt network entry", e) }
                            .getOrNull()
                    decoded?.let { CachedEntry(rawJson, it) }
                }
            }?.network
    }

    companion object {
        private const val TAG = "NetworksRepository"

        private val DEFAULT_JSON =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = false
            }

        fun newNetwork(
            config: NetworkConfig =
                NetworkConfig(
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                ),
        ): SavedNetwork {
            val id =
                config.instanceId ?: java.util.UUID
                    .randomUUID()
                    .toString()
            return SavedNetwork(
                id = id,
                config = if (config.instanceId == null) config.copy(instanceId = id) else config,
            )
        }
    }
}
