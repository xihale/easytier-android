package com.easytier.android.data.store

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.networksDataStore by preferencesDataStore(name = "networks")

internal interface NetworksSource {
    val networks: Flow<List<SavedNetwork>>
}

/**
 * 已保存网络配置仓库（DataStore 持久化）。
 * 每个 SavedNetwork 以 instance_id 为 key 存储 JSON。
 */
class NetworksRepository(
    private val context: Context,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : NetworksSource {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    override val networks: Flow<List<SavedNetwork>> =
        context.networksDataStore.data
            // DataStore 读取中途文件损坏/IO 异常会让整个 Flow 永久报错，UI 卡死在加载态；
            // 这里降级为空配置并记日志，让用户至少还能新建/重建网络。
            .catch { e ->
                if (e is IOException) {
                    Log.w(TAG, "Failed to read networks prefs", e)
                    emit(emptyPreferences())
                } else {
                    throw e
                }
            }.map { prefs ->
                prefs
                    .asMap()
                    .values
                    .mapNotNull { v ->
                        (v as? String)?.let {
                            runCatching { json.decodeFromString<SavedNetwork>(it) }
                                .onFailure { e -> Log.w(TAG, "Skipping corrupt network entry", e) }
                                .getOrNull()
                        }
                    }.sortedBy { it.createdAt }
            }.shareIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L, replayExpirationMillis = 0L),
                replay = 1,
            )

    suspend fun save(network: SavedNetwork) {
        context.networksDataStore.edit { prefs ->
            prefs[stringPreferencesKey(network.id)] = json.encodeToString(network)
        }
    }

    suspend fun delete(id: String) {
        context.networksDataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey(id))
        }
    }

    suspend fun getAll(): List<SavedNetwork> =
        context.networksDataStore.data
            .first()
            .asMap()
            .values
            .mapNotNull { v ->
                (v as? String)?.let {
                    runCatching { json.decodeFromString<SavedNetwork>(it) }
                        .onFailure { e -> Log.w(TAG, "Skipping corrupt network entry", e) }
                        .getOrNull()
                }
            }.sortedBy { it.createdAt }

    suspend fun get(id: String): SavedNetwork? =
        context.networksDataStore.data
            .first()[stringPreferencesKey(id)]
            ?.let { runCatching { json.decodeFromString<SavedNetwork>(it) }.getOrNull() }

    companion object {
        private const val TAG = "NetworksRepository"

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
