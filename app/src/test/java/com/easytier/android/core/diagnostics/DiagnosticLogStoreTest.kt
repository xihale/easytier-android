package com.easytier.android.core.diagnostics

import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DiagnosticLogStoreTest {
    @Test
    fun `ring buffer retains newest 500 entries and evicts oldest`() {
        val store = DiagnosticLogStore()
        for (i in 1..650) {
            store.append(
                level = DiagnosticLogLevel.INFO,
                tag = "TestTag",
                message = "entry-$i",
                timestampMs = i.toLong(),
            )
        }

        val snapshot = store.snapshot()
        assertEquals(DiagnosticLogStore.MAX_ENTRIES, snapshot.size)
        assertEquals("entry-151", snapshot.first().message)
        assertEquals("entry-650", snapshot.last().message)
        assertEquals(snapshot, store.entries.value)
    }

    @Test
    fun `concurrent writes preserve thread safety and ring buffer bound`() {
        val store = DiagnosticLogStore()
        val threadCount = 8
        val writesPerThread = 200
        val pool = Executors.newFixedThreadPool(threadCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)

        repeat(threadCount) { t ->
            pool.submit {
                startLatch.await()
                try {
                    repeat(writesPerThread) { i ->
                        store.append(
                            level = if (i % 4 == 0) DiagnosticLogLevel.ERROR else DiagnosticLogLevel.INFO,
                            tag = "Worker-$t",
                            message = "msg-$t-$i",
                        )
                    }
                } finally {
                    doneLatch.countDown()
                }
            }
        }

        startLatch.countDown()
        assertTrue("Workers did not finish in time", doneLatch.await(15, TimeUnit.SECONDS))
        pool.shutdownNow()

        val snapshot = store.snapshot()
        assertEquals(DiagnosticLogStore.MAX_ENTRIES, snapshot.size)
        val ids = snapshot.map { it.id }
        assertEquals("IDs must be unique", snapshot.size, ids.toSet().size)
        assertEquals("IDs must be strictly ascending", ids.sorted(), ids)
    }

    @Test
    fun `single log lines longer than 1024 characters are truncated`() {
        val store = DiagnosticLogStore()
        val hugeMessage = "A".repeat(2500)
        val entry = store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", hugeMessage)

        assertEquals(LogRedactor.MAX_LINE_LENGTH, entry.message.length)
        assertTrue(entry.message.endsWith("…"))
    }

    @Test
    fun `redacts registered networkSecret and common secret key patterns`() {
        val store = DiagnosticLogStore()
        store.updateKnownSecrets(listOf("super-secret-mesh-pass-99"))

        val e1 =
            store.append(
                DiagnosticLogLevel.ERROR,
                "EasyTierEngine",
                "Failed to join with secret super-secret-mesh-pass-99 on peer",
            )
        assertFalse(e1.message.contains("super-secret-mesh-pass-99"))
        assertTrue(e1.message.contains(LogRedactor.REDACTED))

        val e2 =
            store.append(
                DiagnosticLogLevel.WARN,
                "VpnController",
                """toml: network_secret = "raw-toml-secret" token=abc123xyz Authorization: Bearer eyJhbGciOiJIUzI1NiJ9 https://alice:p4ssw0rd@relay.example.com/ws""",
            )
        assertFalse(e2.message.contains("raw-toml-secret"))
        assertFalse(e2.message.contains("abc123xyz"))
        assertFalse(e2.message.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(e2.message.contains("alice:p4ssw0rd"))
        assertTrue(e2.message.contains("relay.example.com/ws"))
    }

    @Test
    fun `registering networkSecret retroactively redacts existing buffered entries`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "connecting with late-secret-value")
        assertTrue(
            store
                .snapshot()
                .single()
                .message
                .contains("late-secret-value"),
        )

        store.updateKnownSecrets(listOf("late-secret-value"))
        val updated = store.snapshot().single().message
        assertFalse(updated.contains("late-secret-value"))
        assertTrue(updated.contains(LogRedactor.REDACTED))
    }

    @Test
    fun `severity filter and keyword search filter entries accurately`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.DEBUG, "VpnController", "sleep timer scheduled")
        store.append(DiagnosticLogLevel.INFO, "EasyTierVpnService", "TUN ready on 10.144.144.1/24")
        store.append(DiagnosticLogLevel.WARN, "EasyTierVpnService", "skipped reserved route 169.254.0.0/16")
        store.append(DiagnosticLogLevel.ERROR, "EasyTierEngine", "peer handshake timeout")

        val all = store.snapshot()
        assertEquals(4, DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "").size)

        val warnings = DiagnosticLogStore.filterEntries(all, LogSeverityFilter.WARNING, "")
        assertEquals(listOf(DiagnosticLogLevel.WARN, DiagnosticLogLevel.ERROR), warnings.map { it.level })

        val errors = DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ERROR, "")
        assertEquals(listOf(DiagnosticLogLevel.ERROR), errors.map { it.level })

        val searchByTagAndMsg = DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "vpnservice route")
        assertEquals(1, searchByTagAndMsg.size)
        assertEquals(DiagnosticLogLevel.WARN, searchByTagAndMsg.single().level)

        val combined = DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ERROR, "handshake")
        assertEquals(1, combined.size)
        assertTrue(combined.single().message.contains("handshake"))
    }

    @Test
    fun `EasyTierEngine routes lifecycle and error events into DiagnosticLogStore`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val store = DiagnosticLogStore()
            val fakeBridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = -1

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String? = null

                    override fun getLastError(): String = "bind failed: address in use"
                }
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = fakeBridge,
                    ioDispatcher = dispatcher,
                    diagnosticLogStore = store,
                )

            val network =
                SavedNetwork(
                    id = "net-1",
                    config = NetworkConfig(networkName = "office-mesh", networkSecret = "top-secret"),
                )
            val result = engine.start(network, "network_name = \"office-mesh\"")
            assertTrue(result.isFailure)

            // DiagnosticLogStore receives both INFO start and ERROR failure
            val logs = store.snapshot()
            assertEquals(2, logs.size)
            assertEquals(DiagnosticLogLevel.INFO, logs[0].level)
            assertEquals("EasyTierEngine", logs[0].tag)
            assertEquals(DiagnosticLogLevel.ERROR, logs[1].level)
            assertTrue(logs[1].message.contains("bind failed"))

            engine.shutdown()
        }
}
