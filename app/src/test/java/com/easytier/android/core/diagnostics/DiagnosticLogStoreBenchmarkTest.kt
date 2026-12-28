package com.easytier.android.core.diagnostics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DiagnosticLogStoreBenchmarkTest {
    @Test
    fun `benchmark concurrent append and formatEntries on 500 entries`() {
        val secrets = (1..10).map { "super-secret-network-key-00$it" }
        val sampleMessages =
            listOf(
                "Peer 10.144.144.2 handshake succeeded in 14ms via udp://relay.example.com:11010",
                "TUN route synced: 10.144.144.0/24 mtu=1380 activePeers=6",
                """Reconnecting with network_secret = "inline-secret-value" token=tok_12345""",
                "Heartbeat ok rtt=22ms rx=1048576 tx=524288 using super-secret-network-key-005",
            )

        // Warmup
        run {
            val warmupStore = DiagnosticLogStore()
            warmupStore.updateKnownSecrets(secrets)
            repeat(500) { i ->
                warmupStore.append(DiagnosticLogLevel.INFO, "Warmup", sampleMessages[i % sampleMessages.size])
            }
            val snap = warmupStore.snapshot()
            repeat(20) {
                DiagnosticLogStore.formatEntries(snap, warmupStore.currentKnownSecrets())
            }
        }

        // 1. Concurrent append benchmark (4 threads x 2000 appends = 8000 appends, 0 subscribers)
        val threadCount = 4
        val appendsPerThread = 2_000
        val store = DiagnosticLogStore()
        store.updateKnownSecrets(secrets)
        val pool = Executors.newFixedThreadPool(threadCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)

        repeat(threadCount) { t ->
            pool.submit {
                startLatch.await()
                try {
                    repeat(appendsPerThread) { i ->
                        store.append(
                            level = DiagnosticLogLevel.INFO,
                            tag = "Worker-$t",
                            message = sampleMessages[(t + i) % sampleMessages.size],
                        )
                    }
                } finally {
                    doneLatch.countDown()
                }
            }
        }

        val appendStartNs = System.nanoTime()
        startLatch.countDown()
        assertTrue("Benchmark writers timed out", doneLatch.await(30, TimeUnit.SECONDS))
        val appendElapsedMs = (System.nanoTime() - appendStartNs) / 1_000_000.0
        pool.shutdownNow()

        val snapshot = store.snapshot()
        assertEquals(DiagnosticLogStore.MAX_ENTRIES, snapshot.size)

        // 2. formatEntries benchmark on 500 stored (pre-sanitized) entries vs 500 externally created raw entries
        val formatIterations = 200
        val formatStore = DiagnosticLogStore()
        formatStore.updateKnownSecrets(secrets)
        val rawEntries =
            (0 until DiagnosticLogStore.MAX_ENTRIES).map { i ->
                val msg = sampleMessages[i % sampleMessages.size]
                val ts = 1_700_000_000_000L + i
                formatStore.append(DiagnosticLogLevel.INFO, "Benchmark", msg, timestampMs = ts)
                DiagnosticLogEntry(
                    id = i + 1L,
                    timestampMs = ts,
                    level = DiagnosticLogLevel.INFO,
                    tag = "Benchmark",
                    message = msg,
                )
            }
        val storedEntries = formatStore.snapshot()
        val knownSecrets = formatStore.currentKnownSecrets()

        var sanitizedLength = 0
        val sanitizedStartNs = System.nanoTime()
        repeat(formatIterations) {
            sanitizedLength = DiagnosticLogStore.formatEntries(storedEntries, knownSecrets).length
        }
        val sanitizedElapsedMs = (System.nanoTime() - sanitizedStartNs) / 1_000_000.0

        var rawLength = 0
        val rawStartNs = System.nanoTime()
        repeat(formatIterations) {
            rawLength = DiagnosticLogStore.formatEntries(rawEntries, knownSecrets).length
        }
        val rawElapsedMs = (System.nanoTime() - rawStartNs) / 1_000_000.0

        assertEquals(rawLength, sanitizedLength)
        assertTrue(sanitizedLength > 0)
        assertTrue(
            "Expected pre-sanitized formatEntries (${sanitizedElapsedMs}ms) to be faster than raw (${rawElapsedMs}ms)",
            sanitizedElapsedMs < rawElapsedMs,
        )

        println(
            "BENCHMARK_RESULT: concurrent_append_8000=${"%.2f".format(appendElapsedMs)}ms " +
                "(${"%.0f".format((threadCount * appendsPerThread) / (appendElapsedMs / 1000.0))} ops/s), " +
                "formatEntries_sanitized_500x$formatIterations=${"%.2f".format(sanitizedElapsedMs)}ms " +
                "(${"%.3f".format(sanitizedElapsedMs / formatIterations)}ms/call), " +
                "formatEntries_raw_500x$formatIterations=${"%.2f".format(rawElapsedMs)}ms " +
                "(${"%.3f".format(rawElapsedMs / formatIterations)}ms/call)",
        )
    }

    @Test
    fun `benchmark filterEntries on 4000 logcat entries`() {
        val entryCount = ProcessLogcatBuffer.DEFAULT_MAX_LINES
        val levels =
            listOf(
                DiagnosticLogLevel.DEBUG,
                DiagnosticLogLevel.INFO,
                DiagnosticLogLevel.WARN,
                DiagnosticLogLevel.ERROR,
            )
        val tags =
            listOf(
                "VpnController",
                "EasyTierVpnService",
                "EasyTierEngine",
                "NetworkMonitor",
            )
        val sampleMessages =
            listOf(
                "Sleep timer scheduled for background keepalive interval=30s",
                "TUN route synced: 10.144.144.0/24 mtu=1380 activePeers=6",
                "Peer 10.144.144.2 Handshake timeout after 1400ms via udp://relay.example.com:11010",
                "Connectivity changed: transport=WIFI validated=true metered=false",
            )
        val entries =
            List(entryCount) { i ->
                val bucket = i % 4
                DiagnosticLogEntry(
                    id = i + 1L,
                    timestampMs = 1_700_000_000_000L + i,
                    level = levels[bucket],
                    tag = tags[bucket],
                    message = "${sampleMessages[bucket]} seq=$i",
                )
            }

        val matchingQuery = "eAsYtIeR HaNdShAkE"
        val nonMatchingQuery = "UnmatchedDiagnosticToken"
        val warmupIterations = 50
        val benchmarkIterations = 200

        // Warmup
        repeat(warmupIterations) {
            DiagnosticLogStore.filterEntries(entries, LogSeverityFilter.ALL, matchingQuery)
            DiagnosticLogStore.filterEntries(entries, LogSeverityFilter.ALL, nonMatchingQuery)
        }

        var matchCount = 0
        val matchStartNs = System.nanoTime()
        repeat(benchmarkIterations) {
            matchCount = DiagnosticLogStore.filterEntries(entries, LogSeverityFilter.ALL, matchingQuery).size
        }
        val matchElapsedMs = (System.nanoTime() - matchStartNs) / 1_000_000.0

        var missCount = -1
        val missStartNs = System.nanoTime()
        repeat(benchmarkIterations) {
            missCount = DiagnosticLogStore.filterEntries(entries, LogSeverityFilter.ALL, nonMatchingQuery).size
        }
        val missElapsedMs = (System.nanoTime() - missStartNs) / 1_000_000.0

        assertEquals(entryCount / 4, matchCount)
        assertEquals(0, missCount)

        println(
            "BENCHMARK_RESULT: filterEntries_match_${entryCount}x$benchmarkIterations=" +
                "${"%.2f".format(matchElapsedMs)}ms (${"%.3f".format(matchElapsedMs / benchmarkIterations)}ms/call), " +
                "filterEntries_miss_${entryCount}x$benchmarkIterations=" +
                "${"%.2f".format(missElapsedMs)}ms (${"%.3f".format(missElapsedMs / benchmarkIterations)}ms/call)",
        )
    }

    @Test
    fun `benchmark active-subscriber burst append coalescing on 500 entries`() =
        runBlocking {
            val store = DiagnosticLogStore()
            repeat(DiagnosticLogStore.MAX_ENTRIES) { i ->
                store.append(DiagnosticLogLevel.INFO, "Prefill", "prefill-message-$i", timestampMs = i.toLong())
            }

            val initialReceived = CompletableDeferred<Unit>()
            val burstDelivered = CompletableDeferred<List<DiagnosticLogEntry>>()
            val updateEmissions = AtomicInteger(0)
            val burstCount = DiagnosticLogStore.MAX_ENTRIES
            val lastMessage = "burst-event-${burstCount - 1}"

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
                        if (list.lastOrNull()?.message == lastMessage && !burstDelivered.isCompleted) {
                            burstDelivered.complete(list)
                        }
                    }
                }

            withTimeout(5_000L) { initialReceived.await() }

            val appendStartNs = System.nanoTime()
            repeat(burstCount) { i ->
                store.append(
                    level = DiagnosticLogLevel.INFO,
                    tag = "BurstWorker",
                    message = "burst-event-$i",
                    timestampMs = 1_000L + i,
                )
            }
            val appendElapsedMs = (System.nanoTime() - appendStartNs) / 1_000_000.0

            val finalSnapshot = withTimeout(5_000L) { burstDelivered.await() }
            collectorJob.cancel()
            collectorJob.join()

            val emissions = updateEmissions.get()
            val maxExpectedEmissions =
                maxOf(
                    2,
                    (appendElapsedMs / DiagnosticLogStore.DEFAULT_COALESCE_WINDOW_MS).toInt() + 2,
                )
            assertEquals(DiagnosticLogStore.MAX_ENTRIES, finalSnapshot.size)
            assertEquals(lastMessage, finalSnapshot.last().message)
            assertTrue(
                "Expected coalesced emissions (<= $maxExpectedEmissions) for $burstCount " +
                    "active-subscriber appends in ${"%.1f".format(appendElapsedMs)}ms, got $emissions",
                emissions in 1..maxExpectedEmissions && emissions < burstCount / 10,
            )

            println(
                "BENCHMARK_RESULT: active_subscriber_burst_$burstCount=${"%.2f".format(appendElapsedMs)}ms " +
                    "(emissions=$emissions)",
            )
        }

    @Test
    fun `benchmark 4000-line logcat burst snapshot coalescing`() =
        runBlocking {
            val lineCount = ProcessLogcatBuffer.DEFAULT_MAX_LINES
            val payload =
                buildString(lineCount * 64) {
                    for (idx in 0 until lineCount) {
                        val sec = (idx / 1000) % 60
                        val ms = idx % 1000
                        append("12-26 14:22:")
                        append(sec.toString().padStart(2, '0'))
                        append('.')
                        append(ms.toString().padStart(3, '0'))
                        append("  4242  4243 I easytier_core: logcat-bench-")
                        append(idx)
                        append('\n')
                    }
                }.toByteArray(StandardCharsets.UTF_8)

            val fakeProcess =
                object : Process() {
                    private val input = ByteArrayInputStream(payload)

                    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

                    override fun getInputStream(): InputStream = input

                    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

                    override fun waitFor(): Int = 0

                    override fun exitValue(): Int = 0

                    override fun destroy() {
                        input.close()
                    }
                }

            val ioDispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "logcat-bench-io").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                // Warmup ProcessLogcatParser and DefaultProcessLogcatReader before measuring
                run {
                    val warmupLines =
                        (0 until 200)
                            .joinToString(separator = "\n", postfix = "\n") { idx ->
                                "12-26 14:22:00.${idx.toString().padStart(3, '0')}  4242  4243 I easytier_core: warmup-$idx"
                            }.toByteArray(StandardCharsets.UTF_8)
                    val warmupProcess =
                        object : Process() {
                            private val input = ByteArrayInputStream(warmupLines)

                            override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

                            override fun getInputStream(): InputStream = input

                            override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

                            override fun waitFor(): Int = 0

                            override fun exitValue(): Int = 0

                            override fun destroy() {
                                input.close()
                            }
                        }
                    val warmupReader =
                        DefaultProcessLogcatReader(
                            pidProvider = { 4242 },
                            processStarter = { warmupProcess },
                            ioDispatcher = ioDispatcher,
                        )
                    warmupReader.stream(
                        buffer = ProcessLogcatBuffer(maxEntries = 200),
                        knownSecretsProvider = { emptySet() },
                        onEntriesUpdated = {},
                    )
                }

                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { fakeProcess },
                        ioDispatcher = ioDispatcher,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = lineCount)
                val callbackCount = AtomicInteger(0)
                var copiedReferences = 0L
                var finalSize = 0

                val startNs = System.nanoTime()
                reader.stream(
                    buffer = buffer,
                    knownSecretsProvider = { emptySet() },
                    onEntriesUpdated = { entries ->
                        callbackCount.incrementAndGet()
                        copiedReferences += entries.size
                        finalSize = entries.size
                    },
                )
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

                val callbacks = callbackCount.get()
                val uncoalescedBatches = lineCount / DefaultProcessLogcatReader.DEFAULT_BATCH_SIZE
                val maxExpectedCallbacks =
                    maxOf(
                        2,
                        (elapsedMs / DefaultProcessLogcatReader.DEFAULT_FLUSH_INTERVAL_MS).toInt() + 2,
                    )
                assertEquals(lineCount, finalSize)
                assertTrue(
                    "Expected coalesced snapshot callbacks (<= $maxExpectedCallbacks and < $uncoalescedBatches) " +
                        "for $lineCount-line logcat burst in ${"%.1f".format(elapsedMs)}ms, got $callbacks",
                    callbacks in 1..maxExpectedCallbacks && callbacks < uncoalescedBatches,
                )

                println(
                    "BENCHMARK_RESULT: logcat_burst_$lineCount=${"%.2f".format(elapsedMs)}ms " +
                        "(callbacks=$callbacks, copiedRefs=$copiedReferences)",
                )
            } finally {
                ioDispatcher.close()
            }
        }
}
