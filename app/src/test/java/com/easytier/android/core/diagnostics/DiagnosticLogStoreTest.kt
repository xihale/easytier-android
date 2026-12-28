package com.easytier.android.core.diagnostics

import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    fun `filterEntries matches mixed-case queries across tag message and level name`() {
        val store = DiagnosticLogStore()
        val debugEntry = store.append(DiagnosticLogLevel.DEBUG, "VpnController", "Sleep Timer Scheduled")
        val infoEntry = store.append(DiagnosticLogLevel.INFO, "EasyTierVpnService", "TUN Ready on 10.144.144.1/24")
        val warnEntry = store.append(DiagnosticLogLevel.WARN, "EasyTierVpnService", "Skipped Reserved Route 169.254.0.0/16")
        val errorEntry = store.append(DiagnosticLogLevel.ERROR, "EasyTierEngine", "Peer Handshake Timeout")
        val all = store.snapshot()

        // Mixed-case tag match preserves order
        assertEquals(
            listOf(infoEntry, warnEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "eAsYtIeRvPnSeRvIcE"),
        )

        // Mixed-case message match
        assertEquals(
            listOf(debugEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "sLeEp TiMeR"),
        )

        // Mixed-case level name match
        assertEquals(
            listOf(warnEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "wArN"),
        )
        assertEquals(
            listOf(errorEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "eRrOr"),
        )

        // Multi-token query with irregular whitespace spanning tag, message, and level name
        assertEquals(
            listOf(warnEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "  VPNSERVICE \t  rOuTe \n WaRn  "),
        )

        // Blank / whitespace-only queries behave identically to empty query
        assertEquals(all, DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "   \t\n  "))
        assertEquals(
            listOf(warnEntry, errorEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.WARNING, "   \t  "),
        )
        assertEquals(
            listOf(errorEntry),
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ERROR, " \n "),
        )

        // Fails severity filter even though query matches tag and message
        assertTrue(
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.WARNING, "VpnController Sleep").isEmpty(),
        )
        assertTrue(
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ERROR, "EasyTierVpnService Route").isEmpty(),
        )

        // Fails token match when one token matches and another does not
        assertTrue(
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "EasyTierEngine NonExistent").isEmpty(),
        )
        assertTrue(
            DiagnosticLogStore.filterEntries(all, LogSeverityFilter.ALL, "INFO ERROR").isEmpty(),
        )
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

    @Test
    fun `append redacts correctly under concurrent updateKnownSecrets calls without leaking secrets`() {
        val store = DiagnosticLogStore()
        val allSecrets = (0 until 20).map { "concurrent-secret-token-${it.toString().padStart(2, '0')}" }
        val writerThreads = 4
        val writesPerThread = 250
        val pool = Executors.newFixedThreadPool(writerThreads + 1)
        val startLatch = CountDownLatch(1)
        val writersDone = CountDownLatch(writerThreads)
        val updaterRunning = AtomicBoolean(true)
        val updaterDone = CountDownLatch(1)

        // Continuously update secrets while writers append messages containing those secrets
        pool.submit {
            startLatch.await()
            try {
                var step = 0
                while (updaterRunning.get() || step < allSecrets.size) {
                    val count = (step % allSecrets.size) + 1
                    store.updateKnownSecrets(allSecrets.take(count))
                    step++
                }
                store.updateKnownSecrets(allSecrets)
            } finally {
                updaterDone.countDown()
            }
        }

        repeat(writerThreads) { workerId ->
            pool.submit {
                startLatch.await()
                try {
                    repeat(writesPerThread) { i ->
                        val secret = allSecrets[(workerId + i) % allSecrets.size]
                        store.append(
                            level = DiagnosticLogLevel.WARN,
                            tag = "ConcurrentWriter-$workerId",
                            message = "peer=$workerId iter=$i secret=$secret raw=$secret",
                        )
                    }
                } finally {
                    writersDone.countDown()
                }
            }
        }

        startLatch.countDown()
        assertTrue("Writers did not finish in time", writersDone.await(20, TimeUnit.SECONDS))
        updaterRunning.set(false)
        assertTrue("Secret updater did not finish in time", updaterDone.await(20, TimeUnit.SECONDS))
        pool.shutdownNow()

        val snapshot = store.snapshot()
        assertEquals(DiagnosticLogStore.MAX_ENTRIES, snapshot.size)
        val ids = snapshot.map { it.id }
        assertEquals("IDs must be unique", snapshot.size, ids.toSet().size)
        assertEquals("IDs must be strictly ascending", ids.sorted(), ids)

        for (entry in snapshot) {
            for (secret in allSecrets) {
                assertFalse(
                    "Secret $secret leaked in entry ${entry.id}: ${entry.message}",
                    entry.message.contains(secret),
                )
            }
            assertTrue(entry.message.contains(LogRedactor.REDACTED))
        }
        assertEquals(snapshot, store.entries.value)
    }

    @Test
    fun `entries publishes latest snapshot when subscriber attaches after unsubscribed appends`() =
        runBlocking {
            val store = DiagnosticLogStore()

            // Append while zero subscribers exist
            for (i in 1..20) {
                store.append(
                    level = DiagnosticLogLevel.INFO,
                    tag = "LazySync",
                    message = "before-subscribe-$i",
                    timestampMs = i.toLong(),
                )
            }

            // First subscriber attaches and must immediately observe all 20 buffered entries
            val initialEmission = CompletableDeferred<List<DiagnosticLogEntry>>()
            val liveEmission = CompletableDeferred<List<DiagnosticLogEntry>>()
            val collectorJob1 =
                launch(Dispatchers.Default) {
                    store.entries.collect { list ->
                        if (!initialEmission.isCompleted && list.size == 20) {
                            initialEmission.complete(list)
                        } else if (list.size == 21 && !liveEmission.isCompleted) {
                            liveEmission.complete(list)
                        }
                    }
                }

            val firstSnapshot = withTimeout(5_000) { initialEmission.await() }
            assertEquals(store.snapshot(), firstSnapshot)
            assertEquals("before-subscribe-1", firstSnapshot.first().message)
            assertEquals("before-subscribe-20", firstSnapshot.last().message)

            // Live append while subscribed must publish immediately
            store.append(
                level = DiagnosticLogLevel.WARN,
                tag = "LazySync",
                message = "while-subscribed-21",
                timestampMs = 21L,
            )
            val secondSnapshot = withTimeout(5_000) { liveEmission.await() }
            assertEquals(21, secondSnapshot.size)
            assertEquals("while-subscribed-21", secondSnapshot.last().message)

            // Unsubscribe, append more entries, then re-subscribe
            collectorJob1.cancel()
            collectorJob1.join()

            for (i in 22..26) {
                store.append(
                    level = DiagnosticLogLevel.ERROR,
                    tag = "LazySync",
                    message = "after-unsubscribe-$i",
                    timestampMs = i.toLong(),
                )
            }

            val resubscribeEmission = CompletableDeferred<List<DiagnosticLogEntry>>()
            val collectorJob2 =
                launch(Dispatchers.Default) {
                    store.entries.collect { list ->
                        if (!resubscribeEmission.isCompleted && list.size == 26) {
                            resubscribeEmission.complete(list)
                        }
                    }
                }

            val finalSnapshot = withTimeout(5_000) { resubscribeEmission.await() }
            collectorJob2.cancel()
            assertEquals(store.snapshot(), finalSnapshot)
            assertEquals("after-unsubscribe-26", finalSnapshot.last().message)
        }

    @Test
    fun `formatEntries skips redundant work for store entries while redacting extra secrets and raw entries`() {
        val store = DiagnosticLogStore()
        store.updateKnownSecrets(listOf("known-secret-1"))
        val stored =
            store.append(
                level = DiagnosticLogLevel.INFO,
                tag = "EasyTierEngine",
                message = "connected with known-secret-1 and late-extra-secret",
                timestampMs = 1_700_000_000_000L,
            )

        // Formatting with store's current secrets preserves redacted message
        val formattedCurrent = DiagnosticLogStore.formatEntries(listOf(stored), store.currentKnownSecrets())
        assertFalse(formattedCurrent.contains("known-secret-1"))
        assertTrue(formattedCurrent.contains(LogRedactor.REDACTED))

        // Passing an additional secret not yet registered in store still redacts it
        val formattedExtra = DiagnosticLogStore.formatEntries(listOf(stored), listOf("known-secret-1", "late-extra-secret"))
        assertFalse(formattedExtra.contains("late-extra-secret"))

        // Externally constructed raw entry still receives full regex redaction and truncation
        val rawEntry =
            DiagnosticLogEntry(
                id = 99L,
                timestampMs = 1_700_000_000_000L,
                level = DiagnosticLogLevel.ERROR,
                tag = "External",
                message = """network_secret = "raw-toml-secret" Bearer abc.def.ghi """ + "X".repeat(1200),
            )
        val formattedRaw = DiagnosticLogStore.formatEntries(listOf(rawEntry))
        assertFalse(formattedRaw.contains("raw-toml-secret"))
        assertFalse(formattedRaw.contains("abc.def.ghi"))
        assertTrue(formattedRaw.contains(LogRedactor.REDACTED))
        assertTrue(formattedRaw.endsWith("…"))
    }

    @Test
    fun `active-subscriber burst of 500 appends coalesces snapshots within window`() =
        runBlocking {
            val store = DiagnosticLogStore()
            val initialReceived = CompletableDeferred<Unit>()
            val burstComplete = CompletableDeferred<List<DiagnosticLogEntry>>()
            val updateEmissions = AtomicInteger(0)

            val collectorJob =
                launch(Dispatchers.Default) {
                    var seenInitial = false
                    store.entries.collect { list ->
                        if (!seenInitial) {
                            seenInitial = true
                            initialReceived.complete(Unit)
                            return@collect
                        }
                        updateEmissions.incrementAndGet()
                        if (list.size == DiagnosticLogStore.MAX_ENTRIES && !burstComplete.isCompleted) {
                            burstComplete.complete(list)
                        }
                    }
                }

            withTimeout(5_000L) { initialReceived.await() }

            val appendStartNs = System.nanoTime()
            for (i in 1..DiagnosticLogStore.MAX_ENTRIES) {
                store.append(
                    level = DiagnosticLogLevel.INFO,
                    tag = "Burst",
                    message = "event-$i",
                    timestampMs = i.toLong(),
                )
            }
            val appendElapsedMs = (System.nanoTime() - appendStartNs) / 1_000_000L

            val finalSnapshot = withTimeout(5_000L) { burstComplete.await() }
            collectorJob.cancel()
            collectorJob.join()

            val emissions = updateEmissions.get()
            val maxExpectedEmissions =
                maxOf(
                    2,
                    (appendElapsedMs / DiagnosticLogStore.DEFAULT_COALESCE_WINDOW_MS).toInt() + 2,
                )
            assertTrue(
                "Expected coalesced burst to emit at most $maxExpectedEmissions snapshots in ${appendElapsedMs}ms, " +
                    "got $emissions",
                emissions in 1..maxExpectedEmissions && emissions < DiagnosticLogStore.MAX_ENTRIES / 10,
            )
            assertEquals(DiagnosticLogStore.MAX_ENTRIES, finalSnapshot.size)
            assertEquals("event-1", finalSnapshot.first().message)
            assertEquals("event-${DiagnosticLogStore.MAX_ENTRIES}", finalSnapshot.last().message)
        }

    @Test
    fun `clear immediately publishes empty list during active coalescing window`() =
        runBlocking {
            val store = DiagnosticLogStore(coalesceWindowMs = 5_000L)
            val initialReceived = CompletableDeferred<Unit>()
            val firstEventReceived = CompletableDeferred<Unit>()
            val clearedReceived = CompletableDeferred<List<DiagnosticLogEntry>>()

            val collectorJob =
                launch(Dispatchers.Default) {
                    var seenFirstEvent = false
                    store.entries.collect { list ->
                        if (!initialReceived.isCompleted) {
                            initialReceived.complete(Unit)
                        } else if (!seenFirstEvent && list.size == 1) {
                            seenFirstEvent = true
                            firstEventReceived.complete(Unit)
                        } else if (seenFirstEvent && list.isEmpty() && !clearedReceived.isCompleted) {
                            clearedReceived.complete(list)
                        }
                    }
                }

            withTimeout(5_000L) { initialReceived.await() }
            store.append(DiagnosticLogLevel.INFO, "ClearTest", "first")
            withTimeout(5_000L) { firstEventReceived.await() }

            // Trigger coalescing window with additional appends, then clear immediately
            repeat(10) { idx ->
                store.append(DiagnosticLogLevel.INFO, "ClearTest", "queued-$idx")
            }
            val clearStartNs = System.nanoTime()
            store.clear()

            val cleared = withTimeout(1_000L) { clearedReceived.await() }
            val elapsedMs = (System.nanoTime() - clearStartNs) / 1_000_000L
            collectorJob.cancel()
            collectorJob.join()

            assertTrue(cleared.isEmpty())
            assertTrue("Expected clear() to publish immediately, took ${elapsedMs}ms", elapsedMs < 1_000L)
        }

    @Test
    fun `retroactive updateKnownSecrets immediately publishes redacted snapshot during active coalescing window`() =
        runBlocking {
            val store = DiagnosticLogStore(coalesceWindowMs = 5_000L)
            val initialReceived = CompletableDeferred<Unit>()
            val firstEventReceived = CompletableDeferred<Unit>()
            val redactedReceived = CompletableDeferred<List<DiagnosticLogEntry>>()

            val collectorJob =
                launch(Dispatchers.Default) {
                    var seenFirstEvent = false
                    store.entries.collect { list ->
                        if (!initialReceived.isCompleted) {
                            initialReceived.complete(Unit)
                        } else if (!seenFirstEvent && list.size == 1) {
                            seenFirstEvent = true
                            firstEventReceived.complete(Unit)
                        } else if (
                            seenFirstEvent &&
                            list.size == 2 &&
                            list.all { !it.message.contains("retro-secret-xyz") } &&
                            !redactedReceived.isCompleted
                        ) {
                            redactedReceived.complete(list)
                        }
                    }
                }

            withTimeout(5_000L) { initialReceived.await() }
            store.append(DiagnosticLogLevel.INFO, "SecretTest", "first with retro-secret-xyz")
            withTimeout(5_000L) { firstEventReceived.await() }

            // Enter coalescing window with a second unredacted append
            store.append(DiagnosticLogLevel.INFO, "SecretTest", "second with retro-secret-xyz")
            val updateStartNs = System.nanoTime()
            store.updateKnownSecrets(listOf("retro-secret-xyz"))

            val redacted = withTimeout(1_000L) { redactedReceived.await() }
            val elapsedMs = (System.nanoTime() - updateStartNs) / 1_000_000L
            collectorJob.cancel()
            collectorJob.join()

            assertEquals(2, redacted.size)
            assertTrue(redacted.all { it.message.contains(LogRedactor.REDACTED) })
            assertTrue(
                "Expected retroactive updateKnownSecrets() to publish immediately, took ${elapsedMs}ms",
                elapsedMs < 1_000L,
            )
        }

    @Test
    fun `entries value and snapshot stay immediately consistent during active coalescing window`() =
        runBlocking {
            val store = DiagnosticLogStore(coalesceWindowMs = 5_000L)
            val initialReceived = CompletableDeferred<Unit>()
            val firstEventReceived = CompletableDeferred<Unit>()

            val collectorJob =
                launch(Dispatchers.Default) {
                    store.entries.collect { list ->
                        if (!initialReceived.isCompleted) {
                            initialReceived.complete(Unit)
                        } else if (list.size == 1 && !firstEventReceived.isCompleted) {
                            firstEventReceived.complete(Unit)
                        }
                    }
                }

            withTimeout(5_000L) { initialReceived.await() }
            store.append(DiagnosticLogLevel.INFO, "SyncTest", "entry-1")
            withTimeout(5_000L) { firstEventReceived.await() }

            for (i in 2..6) {
                store.append(DiagnosticLogLevel.INFO, "SyncTest", "entry-$i")
            }

            val valueNow = store.entries.value
            val snapshotNow = store.snapshot()
            collectorJob.cancel()
            collectorJob.join()

            assertEquals(6, valueNow.size)
            assertEquals(snapshotNow, valueNow)
            assertEquals("entry-6", valueNow.last().message)
        }

    @Test
    fun `appendFormattedEntries matches formatEntries for empty pre-sanitized and raw entries`() {
        val emptyBuilder = StringBuilder()
        DiagnosticLogStore.appendFormattedEntries(emptyBuilder, emptyList())
        assertEquals("", emptyBuilder.toString())
        assertEquals(DiagnosticLogStore.formatEntries(emptyList()), emptyBuilder.toString())

        val store = DiagnosticLogStore()
        store.updateKnownSecrets(listOf("store-secret-1"))
        val sanitizedEntry =
            store.append(
                level = DiagnosticLogLevel.INFO,
                tag = "EasyTierEngine",
                message = "started with store-secret-1 and extra-secret-2",
                timestampMs = 1_700_000_000_000L,
            )
        val rawEntry =
            DiagnosticLogEntry(
                id = 42L,
                timestampMs = 1_700_000_001_000L,
                level = DiagnosticLogLevel.WARN,
                tag = "External",
                message = """network_secret = "raw-secret-3" Bearer tok.en.val """ + "Z".repeat(1200),
            )
        val mixedEntries = listOf(sanitizedEntry, rawEntry)

        val currentSecrets = store.currentKnownSecrets()
        val sanitizedOnlyOut = StringBuilder()
        DiagnosticLogStore.appendFormattedEntries(sanitizedOnlyOut, listOf(sanitizedEntry), currentSecrets)
        assertEquals(
            DiagnosticLogStore.formatEntries(listOf(sanitizedEntry), currentSecrets),
            sanitizedOnlyOut.toString(),
        )

        val extraSecrets = listOf("store-secret-1", "extra-secret-2")
        val mixedOut = StringBuilder()
        DiagnosticLogStore.appendFormattedEntries(mixedOut, mixedEntries, extraSecrets)
        assertEquals(
            DiagnosticLogStore.formatEntries(mixedEntries, extraSecrets),
            mixedOut.toString(),
        )
        assertFalse(mixedOut.toString().contains("store-secret-1"))
        assertFalse(mixedOut.toString().contains("extra-secret-2"))
        assertFalse(mixedOut.toString().contains("raw-secret-3"))
        assertFalse(mixedOut.toString().contains("tok.en.val"))
    }
}
