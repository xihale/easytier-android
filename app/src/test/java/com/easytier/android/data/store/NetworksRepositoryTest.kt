package com.easytier.android.data.store

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.PortForwardEntry
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class NetworksRepositoryTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    private class InMemoryPreferencesDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }

    private fun sampleNetwork(
        index: Int,
        createdAt: Long = 1_000L + index,
        enabled: Boolean = index % 2 == 0,
    ): SavedNetwork =
        SavedNetwork(
            id = "net-$index",
            config =
                NetworkConfig(
                    instanceId = "net-$index",
                    networkName = "network-$index",
                    networkSecret = "secret-$index",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    peerUrls = listOf("tcp://10.0.0.$index:11010", "udp://10.0.1.$index:11010"),
                    proxyCidrs = listOf("192.168.$index.0/24"),
                    portForwards =
                        listOf(
                            PortForwardEntry(
                                bindIp = "0.0.0.0",
                                bindPort = 10000 + index,
                                dstIp = "10.126.126.${(index % 250) + 1}",
                                dstPort = 8080,
                            ),
                        ),
                ),
            enabled = enabled,
            createdAt = createdAt,
            updatedAt = createdAt,
        )

    @Test
    fun `single edit re-decodes only changed entry and save updates cache`() =
        runBlocking {
            val dataStore = InMemoryPreferencesDataStore()
            val initialNetworks = (1..20).map { i -> sampleNetwork(i, createdAt = (21 - i).toLong()) }
            dataStore.edit { prefs ->
                initialNetworks.forEach { net ->
                    prefs[stringPreferencesKey(net.id)] = json.encodeToString(net)
                }
            }

            val decodeCount = AtomicInteger(0)
            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo =
                    NetworksRepository(
                        dataStore = dataStore,
                        scope = repoScope,
                        decodeNetwork = { raw ->
                            decodeCount.incrementAndGet()
                            json.decodeFromString(raw)
                        },
                    )

                // Initial cold load decodes all 20 entries once and sorts by createdAt
                val firstEmission = repo.networks.first()
                assertEquals(20, firstEmission.size)
                assertEquals(initialNetworks.sortedBy { it.createdAt }, firstEmission)
                assertEquals(20, decodeCount.get())

                // Subsequent getAll() reuses cache with 0 decodes
                val allAfterColdLoad = repo.getAll()
                assertEquals(firstEmission, allAfterColdLoad)
                assertEquals(20, decodeCount.get())

                // External DataStore mutation of 1 entry only re-decodes that 1 entry (O(1))
                val updatedExternal =
                    initialNetworks
                        .first { it.id == "net-5" }
                        .let { it.copy(config = it.config.copy(networkName = "network-5-edited")) }
                dataStore.edit { prefs ->
                    prefs[stringPreferencesKey(updatedExternal.id)] = json.encodeToString(updatedExternal)
                }
                val afterExternalEdit = repo.getAll()
                assertEquals(21, decodeCount.get())
                assertEquals("network-5-edited", afterExternalEdit.first { it.id == "net-5" }.config.networkName)

                // save() populates cache so subsequent reads do 0 extra decodes
                val savedViaRepo =
                    updatedExternal.copy(
                        config = updatedExternal.config.copy(networkName = "network-5-saved"),
                    )
                repo.save(savedViaRepo)
                assertEquals("network-5-saved", repo.get("net-5")?.config?.networkName)
                assertEquals(
                    "network-5-saved",
                    repo
                        .getAll()
                        .first { it.id == "net-5" }
                        .config.networkName,
                )
                assertEquals(21, decodeCount.get())

                // delete() evicts removed key from cache and store
                repo.delete("net-5")
                assertNull(repo.get("net-5"))
                assertEquals(19, repo.getAll().size)
                assertEquals(21, decodeCount.get())

                // Re-inserting deleted key externally requires decoding it fresh
                dataStore.edit { prefs ->
                    prefs[stringPreferencesKey(savedViaRepo.id)] = json.encodeToString(savedViaRepo)
                }
                assertEquals(savedViaRepo, repo.get("net-5"))
                assertEquals(22, decodeCount.get())
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `get performs single-key lookup without decoding unrelated entries`() =
        runBlocking {
            val dataStore = InMemoryPreferencesDataStore()
            val networks = (1..15).map { sampleNetwork(it) }
            dataStore.edit { prefs ->
                networks.forEach { net ->
                    prefs[stringPreferencesKey(net.id)] = json.encodeToString(net)
                }
            }

            val decodeCount = AtomicInteger(0)
            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo =
                    NetworksRepository(
                        dataStore = dataStore,
                        scope = repoScope,
                        decodeNetwork = { raw ->
                            decodeCount.incrementAndGet()
                            json.decodeFromString(raw)
                        },
                    )

                val target = repo.get("net-7")
                assertEquals(networks.first { it.id == "net-7" }, target)
                assertEquals("get() should decode only the requested key", 1, decodeCount.get())

                // Repeated get() hits cache
                assertEquals(target, repo.get("net-7"))
                assertEquals(1, decodeCount.get())

                // Missing key returns null without decoding anything
                assertNull(repo.get("does-not-exist"))
                assertEquals(1, decodeCount.get())
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `corrupt JSON and non-string values skip cleanly and evict prior cached entries`() =
        runBlocking {
            val dataStore = InMemoryPreferencesDataStore()
            val net1 = sampleNetwork(1, createdAt = 10L)
            val net2 = sampleNetwork(2, createdAt = 20L)
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey(net1.id)] = json.encodeToString(net1)
                prefs[stringPreferencesKey(net2.id)] = json.encodeToString(net2)
            }

            val decodeCount = AtomicInteger(0)
            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo =
                    NetworksRepository(
                        dataStore = dataStore,
                        scope = repoScope,
                        decodeNetwork = { raw ->
                            decodeCount.incrementAndGet()
                            json.decodeFromString(raw)
                        },
                    )

                // Populate cache for both entries
                assertEquals(listOf(net1, net2), repo.getAll())
                assertEquals(2, decodeCount.get())

                // Corrupt net-1: must skip cleanly and evict prior cached entry
                dataStore.edit { prefs ->
                    prefs[stringPreferencesKey(net1.id)] = "{not-valid-json"
                }
                assertEquals(listOf(net2), repo.getAll())
                assertNull(repo.get(net1.id))

                // Replace net-2 with a non-string preference under same key name
                dataStore.edit { prefs ->
                    prefs.remove(stringPreferencesKey(net2.id))
                    prefs[intPreferencesKey(net2.id)] = 42
                }
                assertEquals(emptyList<SavedNetwork>(), repo.getAll())
                assertNull(repo.get(net2.id))

                // Restore original valid JSON for net-1: must re-decode because prior entry was evicted
                val beforeRestoreDecodes = decodeCount.get()
                dataStore.edit { prefs ->
                    prefs[stringPreferencesKey(net1.id)] = json.encodeToString(net1)
                }
                assertEquals(net1, repo.get(net1.id))
                assertEquals(beforeRestoreDecodes + 1, decodeCount.get())
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `getAll, get, and networks flow decode on decodeDispatcher off caller thread`() =
        runBlocking {
            val workerName = "networks-repo-decode-worker"
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, workerName).apply { isDaemon = true }
                }
            val decodeDispatcher = executor.asCoroutineDispatcher()
            val callerThreadName = Thread.currentThread().name
            val observedThreads = CopyOnWriteArrayList<String>()

            val dataStore = InMemoryPreferencesDataStore()
            val net1 = sampleNetwork(1)
            val net2 = sampleNetwork(2)
            val net3 = sampleNetwork(3)
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey(net1.id)] = json.encodeToString(net1)
                prefs[stringPreferencesKey(net2.id)] = json.encodeToString(net2)
                prefs[stringPreferencesKey(net3.id)] = json.encodeToString(net3)
            }

            val repoScope = CoroutineScope(SupervisorJob() + decodeDispatcher)
            try {
                val repo =
                    NetworksRepository(
                        dataStore = dataStore,
                        scope = repoScope,
                        decodeDispatcher = decodeDispatcher,
                        decodeNetwork = { raw ->
                            observedThreads.add(Thread.currentThread().name)
                            json.decodeFromString(raw)
                        },
                    )

                assertEquals(net1, repo.get(net1.id))
                assertEquals(3, repo.getAll().size)

                // Mutate net3 so networks flow performs a decode
                val net3Updated = net3.copy(config = net3.config.copy(networkName = "net-3-flow"))
                dataStore.edit { prefs ->
                    prefs[stringPreferencesKey(net3.id)] = json.encodeToString(net3Updated)
                }
                val fromFlow = repo.networks.first()
                assertEquals("net-3-flow", fromFlow.first { it.id == net3.id }.config.networkName)

                assertTrue("Expected at least 4 decode calls, got ${observedThreads.size}", observedThreads.size >= 4)
                observedThreads.forEach { threadName ->
                    assertTrue(
                        "Expected decode on $workerName, got $threadName",
                        threadName.startsWith(workerName),
                    )
                    assertNotEquals(callerThreadName, threadName)
                }
            } finally {
                repoScope.cancel()
                decodeDispatcher.close()
            }
        }

    @Test
    fun `networks flow falls back to empty list on IOException`() =
        runBlocking {
            val failingDataStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            throw IOException("simulated disk corruption")
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        throw IOException("simulated disk corruption")
                }

            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo = NetworksRepository(dataStore = failingDataStore, scope = repoScope)
                assertEquals(emptyList<SavedNetwork>(), repo.networks.first())
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `cached decode count and runtime improve over uncached decoding on multi-network dataset`() =
        runBlocking {
            val networkCount = 80
            val editIterations = 25
            val initialNetworks = (1..networkCount).map { sampleNetwork(it) }

            val dataStore = InMemoryPreferencesDataStore()
            dataStore.edit { prefs ->
                initialNetworks.forEach { net ->
                    prefs[stringPreferencesKey(net.id)] = json.encodeToString(net)
                }
            }

            // Baseline: uncached full re-decode on every edit
            val uncachedDecodes = AtomicInteger(0)
            val uncachedStartNs = System.nanoTime()
            repeat(editIterations) { step ->
                val targetIndex = (step % networkCount) + 1
                val edited =
                    sampleNetwork(targetIndex).copy(
                        config = sampleNetwork(targetIndex).config.copy(networkName = "uncached-$step"),
                    )
                dataStore.edit { prefs ->
                    prefs[stringPreferencesKey(edited.id)] = json.encodeToString(edited)
                }
                val snapshot = dataStore.data.first()
                snapshot
                    .asMap()
                    .values
                    .mapNotNull { v ->
                        (v as? String)?.let {
                            uncachedDecodes.incrementAndGet()
                            json.decodeFromString<SavedNetwork>(it)
                        }
                    }.sortedBy { it.createdAt }
            }
            val uncachedElapsedMs = (System.nanoTime() - uncachedStartNs) / 1_000_000.0

            // Cached repository: cold load + same single-entry edits
            val cachedDecodes = AtomicInteger(0)
            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo =
                    NetworksRepository(
                        dataStore = dataStore,
                        scope = repoScope,
                        decodeNetwork = { raw ->
                            cachedDecodes.incrementAndGet()
                            json.decodeFromString(raw)
                        },
                    )

                val cachedStartNs = System.nanoTime()
                // Cold load
                assertEquals(networkCount, repo.getAll().size)
                repeat(editIterations) { step ->
                    val targetIndex = (step % networkCount) + 1
                    val edited =
                        sampleNetwork(targetIndex).copy(
                            config = sampleNetwork(targetIndex).config.copy(networkName = "cached-$step"),
                        )
                    dataStore.edit { prefs ->
                        prefs[stringPreferencesKey(edited.id)] = json.encodeToString(edited)
                    }
                    assertEquals(networkCount, repo.getAll().size)
                }
                val cachedElapsedMs = (System.nanoTime() - cachedStartNs) / 1_000_000.0

                println(
                    "NetworksRepository benchmark ($networkCount networks, $editIterations edits): " +
                        "uncached=${uncachedDecodes.get()} decodes (${"%.2f".format(uncachedElapsedMs)}ms) vs " +
                        "cached=${cachedDecodes.get()} decodes (${"%.2f".format(cachedElapsedMs)}ms)",
                )

                assertEquals(networkCount * editIterations, uncachedDecodes.get())
                assertEquals(networkCount + editIterations, cachedDecodes.get())
                assertTrue(
                    "Cached decodes (${cachedDecodes.get()}) should be >10x fewer than uncached (${uncachedDecodes.get()})",
                    cachedDecodes.get() * 10 < uncachedDecodes.get(),
                )
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `saveAll commits multiple networks in one DataStore transaction and populates cache`() =
        runBlocking {
            val updateCalls = AtomicInteger(0)
            val delegate = InMemoryPreferencesDataStore()
            val countingStore =
                object : DataStore<Preferences> by delegate {
                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                        updateCalls.incrementAndGet()
                        return delegate.updateData(transform)
                    }
                }

            val decodeCount = AtomicInteger(0)
            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo =
                    NetworksRepository(
                        dataStore = countingStore,
                        scope = repoScope,
                        decodeNetwork = { raw ->
                            decodeCount.incrementAndGet()
                            json.decodeFromString(raw)
                        },
                    )

                val batch =
                    listOf(
                        sampleNetwork(1, createdAt = 100L, enabled = true),
                        sampleNetwork(2, createdAt = 200L, enabled = false),
                        sampleNetwork(3, createdAt = 300L, enabled = true),
                    )
                repo.saveAll(batch)

                assertEquals("saveAll must commit in a single DataStore transaction", 1, updateCalls.get())
                val persisted = repo.getAll()
                assertEquals(batch, persisted)
                assertEquals("saveAll must populate decodeCache so getAll does 0 decodes", 0, decodeCount.get())
                assertEquals(false, persisted[1].enabled)
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `legacy SavedNetwork JSON without splitTunnelOverride deserializes as null and override round-trips`() =
        runBlocking {
            val dataStore = InMemoryPreferencesDataStore()
            val legacyJson =
                """
                {
                  "id": "legacy-net-1",
                  "config": {
                    "instance_id": "legacy-net-1",
                    "network_name": "home-lab"
                  },
                  "enabled": true,
                  "createdAt": 1000,
                  "updatedAt": 1000
                }
                """.trimIndent()
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("legacy-net-1")] = legacyJson
            }

            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo = NetworksRepository(dataStore = dataStore, scope = repoScope)
                val legacy = repo.get("legacy-net-1")
                assertEquals("home-lab", legacy?.config?.networkName)
                assertNull("Missing splitTunnelOverride must deserialize as null", legacy?.splitTunnelOverride)

                val withOverride =
                    sampleNetwork(99).copy(
                        splitTunnelOverride =
                            SplitTunnelOverride(
                                mode = SplitTunnelMode.Include,
                                apps = setOf("com.slack", "com.github.android"),
                            ),
                    )
                repo.save(withOverride)
                val reloaded = repo.get(withOverride.id)
                assertEquals(withOverride.splitTunnelOverride, reloaded?.splitTunnelOverride)
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `deleteAll removes multiple networks in one atomic DataStore transaction and evicts cache`() =
        runBlocking {
            val updateCalls = AtomicInteger(0)
            val delegate = InMemoryPreferencesDataStore()
            val countingStore =
                object : DataStore<Preferences> by delegate {
                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                        updateCalls.incrementAndGet()
                        return delegate.updateData(transform)
                    }
                }

            val decodeCount = AtomicInteger(0)
            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo =
                    NetworksRepository(
                        dataStore = countingStore,
                        scope = repoScope,
                        decodeNetwork = { raw ->
                            decodeCount.incrementAndGet()
                            json.decodeFromString(raw)
                        },
                    )

                val batch =
                    listOf(
                        sampleNetwork(1, createdAt = 100L),
                        sampleNetwork(2, createdAt = 200L),
                        sampleNetwork(3, createdAt = 300L),
                        sampleNetwork(4, createdAt = 400L),
                    )
                repo.saveAll(batch)
                assertEquals(1, updateCalls.get())

                // Empty deleteAll must be a no-op with 0 DataStore writes
                repo.deleteAll(emptyList())
                assertEquals(1, updateCalls.get())

                // Deleting 3 networks must execute in exactly 1 DataStore transaction
                repo.deleteAll(listOf("net-1", "net-3", "net-4"))
                assertEquals("deleteAll must commit in a single DataStore transaction", 2, updateCalls.get())

                val remaining = repo.getAll()
                assertEquals(listOf(batch[1]), remaining)
                assertNull(repo.get("net-1"))
                assertNull(repo.get("net-3"))
                assertNull(repo.get("net-4"))

                // Re-inserting a deleted key externally must trigger a fresh decode (proving cache eviction)
                val beforeReinsertDecodes = decodeCount.get()
                delegate.edit { prefs ->
                    prefs[stringPreferencesKey(batch[0].id)] = json.encodeToString(batch[0])
                }
                assertEquals(batch[0], repo.get("net-1"))
                assertEquals(beforeReinsertDecodes + 1, decodeCount.get())
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `legacy SavedNetwork JSON without lastUsedAt decodes with 0 and markUsed updates targeted entries atomically`() =
        runBlocking {
            val dataStore = InMemoryPreferencesDataStore()
            val legacyJson =
                """{"id":"legacy-1","config":{"network_name":"legacy-mesh"},"enabled":true,"createdAt":100,"updatedAt":100}"""
            val otherNet = sampleNetwork(2, createdAt = 200L)
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("legacy-1")] = legacyJson
                prefs[stringPreferencesKey(otherNet.id)] = json.encodeToString(otherNet)
            }

            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo = NetworksRepository(dataStore = dataStore, scope = repoScope)
                val decodedLegacy = repo.get("legacy-1")
                assertEquals(0L, decodedLegacy?.lastUsedAt)
                assertEquals("legacy-mesh", decodedLegacy?.config?.networkName)

                repo.markUsed(listOf("legacy-1", "missing-id"), timestamp = 987654321L)

                assertEquals(987654321L, repo.get("legacy-1")?.lastUsedAt)
                assertEquals(0L, repo.get(otherNet.id)?.lastUsedAt)
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `legacy SavedNetwork JSON with removed mapped_listeners field decodes cleanly`() =
        runBlocking {
            val dataStore = InMemoryPreferencesDataStore()
            val legacyJson =
                """
                {
                  "id": "legacy-mapped-listeners",
                  "config": {
                    "instance_id": "legacy-mapped-listeners",
                    "network_name": "office-mesh",
                    "mtu": 1380,
                    "mapped_listeners": ["tcp://203.0.113.10:11010", "udp://203.0.113.10:11010"]
                  },
                  "enabled": true,
                  "createdAt": 1234,
                  "updatedAt": 5678
                }
                """.trimIndent()
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("legacy-mapped-listeners")] = legacyJson
            }

            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo = NetworksRepository(dataStore = dataStore, scope = repoScope)
                val decoded = repo.get("legacy-mapped-listeners")
                assertEquals("legacy-mapped-listeners", decoded?.id)
                assertEquals("office-mesh", decoded?.config?.networkName)
                assertEquals(1380, decoded?.config?.mtu)
                assertEquals(true, decoded?.enabled)
                assertEquals(listOf(decoded), repo.getAll())
            } finally {
                repoScope.cancel()
            }
        }

    @Test
    fun `legacy SavedNetwork JSON without isPinned or sortOrder decodes with defaults and saveAll persists custom order atomically`() =
        runBlocking {
            val updateCalls = AtomicInteger(0)
            val delegate = InMemoryPreferencesDataStore()
            val countingStore =
                object : DataStore<Preferences> by delegate {
                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                        updateCalls.incrementAndGet()
                        return delegate.updateData(transform)
                    }
                }
            val legacyJsonA =
                """{"id":"legacy-a","config":{"network_name":"alpha"},"enabled":true,"createdAt":100,"updatedAt":100}"""
            val legacyJsonB =
                """{"id":"legacy-b","config":{"network_name":"beta"},"enabled":false,"createdAt":200,"updatedAt":200}"""
            delegate.edit { prefs ->
                prefs[stringPreferencesKey("legacy-a")] = legacyJsonA
                prefs[stringPreferencesKey("legacy-b")] = legacyJsonB
            }

            val repoScope = CoroutineScope(SupervisorJob())
            try {
                val repo = NetworksRepository(dataStore = countingStore, scope = repoScope)
                val decodedA = repo.get("legacy-a")
                val decodedB = repo.get("legacy-b")
                assertEquals(false, decodedA?.isPinned)
                assertEquals(Int.MAX_VALUE, decodedA?.sortOrder)
                assertEquals(false, decodedB?.isPinned)
                assertEquals(Int.MAX_VALUE, decodedB?.sortOrder)

                val reordered =
                    listOf(
                        requireNotNull(decodedB).copy(isPinned = true, sortOrder = 0),
                        requireNotNull(decodedA).copy(isPinned = false, sortOrder = 1),
                    )
                repo.saveAll(reordered)
                assertEquals("saveAll must persist reordered networks in one DataStore transaction", 1, updateCalls.get())

                // Reload via a fresh repository instance to verify JSON round-trip from DataStore
                val freshScope = CoroutineScope(SupervisorJob())
                try {
                    val freshRepo = NetworksRepository(dataStore = delegate, scope = freshScope)
                    val reloadedA = freshRepo.get("legacy-a")
                    val reloadedB = freshRepo.get("legacy-b")
                    assertEquals(true, reloadedB?.isPinned)
                    assertEquals(0, reloadedB?.sortOrder)
                    assertEquals(false, reloadedA?.isPinned)
                    assertEquals(1, reloadedA?.sortOrder)
                } finally {
                    freshScope.cancel()
                }
            } finally {
                repoScope.cancel()
            }
        }
}
