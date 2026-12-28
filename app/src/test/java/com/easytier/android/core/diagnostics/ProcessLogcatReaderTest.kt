package com.easytier.android.core.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ProcessLogcatReaderTest {
    @Test
    fun `parser parses threadtime lines with severity levels, tags, timestamps, and skips headers`() {
        val nowCal =
            Calendar.getInstance().apply {
                set(2026, Calendar.DECEMBER, 26, 14, 30, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val nowMs = nowCal.timeInMillis

        assertNull(
            ProcessLogcatParser.parseLine(
                line = "--------- beginning of main",
                id = 1L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            ),
        )
        assertNull(
            ProcessLogcatParser.parseLine(
                line = "   ",
                id = 2L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            ),
        )

        val errEntry =
            ProcessLogcatParser.parseLine(
                line = "12-26 14:22:08.412  1234  5678 E easytier_core: peer handshake timeout",
                id = 3L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            )
        assertNotNull(errEntry)
        assertEquals(DiagnosticLogLevel.ERROR, errEntry!!.level)
        assertEquals("easytier_core", errEntry.tag)
        assertEquals("peer handshake timeout", errEntry.message)
        val parsedCal = Calendar.getInstance().apply { timeInMillis = errEntry.timestampMs }
        assertEquals(2026, parsedCal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, parsedCal.get(Calendar.MONTH))
        assertEquals(26, parsedCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(14, parsedCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(22, parsedCal.get(Calendar.MINUTE))
        assertEquals(8, parsedCal.get(Calendar.SECOND))
        assertEquals(412, parsedCal.get(Calendar.MILLISECOND))

        val warnEntry =
            ProcessLogcatParser.parseLine(
                line = "12-26 14:22:07.890  1234  5678 W easytier_stun : STUN probe retry backoff",
                id = 4L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            )
        assertEquals(DiagnosticLogLevel.WARN, warnEntry!!.level)
        assertEquals("easytier_stun", warnEntry.tag)
        assertEquals("STUN probe retry backoff", warnEntry.message)

        val infoEntry =
            ProcessLogcatParser.parseLine(
                line = "12-26 14:22:05.104  1234  5678 I EasyTierVpnService: TUN fd=48",
                id = 5L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            )
        assertEquals(DiagnosticLogLevel.INFO, infoEntry!!.level)

        val verboseEntry =
            ProcessLogcatParser.parseLine(
                line = "12-26 14:22:01.209  1234  5678 V VpnController: trace detail",
                id = 6L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            )
        assertEquals(DiagnosticLogLevel.DEBUG, verboseEntry!!.level)

        val fatalEntry =
            ProcessLogcatParser.parseLine(
                line = "12-26 14:22:01.210  1234  5678 F libc    : fatal abort",
                id = 7L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = nowMs,
            )
        assertEquals(DiagnosticLogLevel.ERROR, fatalEntry!!.level)
        assertEquals("libc", fatalEntry.tag)
    }

    @Test
    fun `parser handles year rollover for December logs read on January 1`() {
        val jan1Cal =
            Calendar.getInstance().apply {
                set(2027, Calendar.JANUARY, 1, 0, 5, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val entry =
            ProcessLogcatParser.parseLine(
                line = "12-31 23:59:58.100  1000  1001 W easytier_core: late dec log",
                id = 1L,
                sortedSecrets = emptyList(),
                secretSet = emptySet(),
                nowMs = jan1Cal.timeInMillis,
            )
        assertNotNull(entry)
        val parsedCal = Calendar.getInstance().apply { timeInMillis = entry!!.timestampMs }
        assertEquals(2026, parsedCal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, parsedCal.get(Calendar.MONTH))
        assertEquals(31, parsedCal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun `parser redacts known network secrets and credential patterns`() {
        val secretSet = setOf("my-super-mesh-secret")
        val sortedSecrets = LogRedactor.prepareSecrets(secretSet)
        val line =
            "12-26 14:22:08.412  1234  5678 E easytier_core: " +
                "handshake failed secret=inlinepass token=abc123 raw=my-super-mesh-secret " +
                "url=tcp://admin:topsecret@203.0.113.42:11010"

        val entry =
            ProcessLogcatParser.parseLine(
                line = line,
                id = 10L,
                sortedSecrets = sortedSecrets,
                secretSet = secretSet,
            )
        assertNotNull(entry)
        val msg = entry!!.message
        assertFalse("Known secret must be redacted: $msg", msg.contains("my-super-mesh-secret"))
        assertFalse("Inline secret must be redacted: $msg", msg.contains("inlinepass"))
        assertFalse("Token must be redacted: $msg", msg.contains("abc123"))
        assertFalse("URL credentials must be redacted: $msg", msg.contains("topsecret"))
        assertTrue(msg.contains(LogRedactor.REDACTED))
        assertTrue(entry.sanitizedByStore)
        assertEquals(secretSet, entry.sanitizedSecrets)
    }

    @Test
    fun `ring buffer evicts oldest entries when capacity is exceeded`() {
        val buffer = ProcessLogcatBuffer(maxEntries = 3)
        repeat(5) { idx ->
            buffer.append(
                DiagnosticLogEntry(
                    id = idx.toLong() + 1L,
                    timestampMs = 1_700_000_000_000L + idx,
                    level = DiagnosticLogLevel.INFO,
                    tag = "easytier_core",
                    message = "line-$idx",
                ),
            )
        }
        val snapshot = buffer.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(listOf("line-2", "line-3", "line-4"), snapshot.map { it.message })

        buffer.clear()
        assertTrue(buffer.snapshot().isEmpty())
    }

    @Test
    fun `reader executes pid-filtered threadtime command, redacts output, and destroys process on cancellation`() =
        runBlocking {
            val capturedCommand = AtomicReference<List<String>>()
            val destroyed = AtomicBoolean(false)
            val streamClosed = AtomicBoolean(false)
            val pipeOut = PipedOutputStream()
            val pipeIn = PipedInputStream(pipeOut)
            val firstBatch = CompletableDeferred<List<DiagnosticLogEntry>>()

            val fakeProcess =
                object : Process() {
                    private val trackedInput =
                        object : InputStream() {
                            override fun read(): Int = pipeIn.read()

                            override fun read(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Int = pipeIn.read(b, off, len)

                            override fun available(): Int = pipeIn.available()

                            override fun close() {
                                streamClosed.set(true)
                                pipeIn.close()
                            }
                        }

                    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

                    override fun getInputStream(): InputStream = trackedInput

                    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

                    override fun waitFor(): Int = 0

                    override fun exitValue(): Int = 0

                    override fun destroy() {
                        destroyed.set(true)
                        runCatching { pipeOut.close() }
                        runCatching { pipeIn.close() }
                    }
                }

            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "logcat-reader-test").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { cmd ->
                            capturedCommand.set(cmd)
                            fakeProcess
                        },
                        ioDispatcher = dispatcher,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 10)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { setOf("live-mesh-secret") },
                            onEntriesUpdated = { entries ->
                                if (entries.isNotEmpty()) {
                                    firstBatch.complete(entries)
                                }
                            },
                        )
                    }

                pipeOut.write(
                    (
                        "--------- beginning of main\n" +
                            "12-26 14:22:08.412  4242  4243 E easytier_core: failed with live-mesh-secret\n"
                    ).toByteArray(StandardCharsets.UTF_8),
                )
                pipeOut.flush()

                val entries = withTimeout(5_000) { firstBatch.await() }
                assertEquals(listOf("logcat", "--pid=4242", "-v", "threadtime"), capturedCommand.get())
                assertEquals(1, entries.size)
                assertEquals("easytier_core", entries[0].tag)
                assertFalse(entries[0].message.contains("live-mesh-secret"))
                assertTrue(entries[0].message.contains(LogRedactor.REDACTED))

                // Cancel streaming and verify immediate process destruction & stream closure
                job.cancel(CancellationException("tab switched"))
                job.join()

                assertTrue("Child logcat process must be destroyed on cancel", destroyed.get())
                assertTrue("Process input stream must be closed on cancel", streamClosed.get())
            } finally {
                runCatching { pipeOut.close() }
                runCatching { pipeIn.close() }
                dispatcher.close()
            }
        }

    @Test
    fun `resolveTimestampMs matches reference calendar for same-hour cache hits and cross-hour updates`() {
        withDefaultTimeZone("UTC") {
            val nowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.JULY, 15, 16, 45, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis

            // Same hour: exercises cache miss on first call, then cache hits for subsequent calls.
            val sameHourSamples =
                listOf(
                    Triple(0, 0, 0),
                    Triple(1, 2, 3),
                    Triple(15, 30, 456),
                    Triple(44, 59, 999),
                    Triple(59, 59, 999),
                )
            for ((minute, second, millis) in sameHourSamples) {
                val expected = referenceResolveTimestampMs(7, 15, 16, minute, second, millis, nowMs)
                val actual = ProcessLogcatParser.resolveTimestampMs(7, 15, 16, minute, second, millis, nowMs)
                assertEquals("Same-hour mismatch at 16:$minute:$second.$millis", expected, actual)
            }

            // Cross-hour and cross-day updates.
            val crossHourSamples =
                listOf(
                    intArrayOf(7, 15, 15, 59, 59, 999),
                    intArrayOf(7, 15, 16, 0, 0, 1),
                    intArrayOf(7, 15, 17, 12, 34, 567),
                    intArrayOf(7, 14, 23, 59, 59, 999),
                    intArrayOf(7, 15, 0, 0, 0, 0),
                )
            for (s in crossHourSamples) {
                val expected = referenceResolveTimestampMs(s[0], s[1], s[2], s[3], s[4], s[5], nowMs)
                val actual = ProcessLogcatParser.resolveTimestampMs(s[0], s[1], s[2], s[3], s[4], s[5], nowMs)
                assertEquals("Cross-hour mismatch for ${s.joinToString(",")}", expected, actual)
            }
        }
    }

    @Test
    fun `resolveTimestampMs matches reference calendar for year rollover, leap-year rollover, and lenient dates`() {
        withDefaultTimeZone("UTC") {
            // Dec 31 read on Jan 1 (year rollover)
            val jan1NowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2027, Calendar.JANUARY, 1, 0, 5, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            for (minute in listOf(0, 30, 59)) {
                val expected = referenceResolveTimestampMs(12, 31, 23, minute, 58, 123, jan1NowMs)
                val actual = ProcessLogcatParser.resolveTimestampMs(12, 31, 23, minute, 58, 123, jan1NowMs)
                assertEquals("Year rollover mismatch at 23:$minute", expected, actual)
            }

            // Leap-year rollover: Feb 29 read on Jan 1 of a leap year (2024) rolls back to 2023-02-28 via Calendar.add
            val leapJan1NowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2024, Calendar.JANUARY, 1, 12, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            assertEquals(
                referenceResolveTimestampMs(2, 29, 10, 15, 20, 300, leapJan1NowMs),
                ProcessLogcatParser.resolveTimestampMs(2, 29, 10, 15, 20, 300, leapJan1NowMs),
            )

            // Lenient GregorianCalendar dates such as Feb 30 and Apr 31
            val marchNowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.MAY, 15, 12, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            val lenientCases =
                listOf(
                    intArrayOf(2, 30, 10, 0, 0, 0),
                    intArrayOf(2, 30, 10, 15, 30, 500),
                    intArrayOf(4, 31, 8, 45, 12, 345),
                )
            for (c in lenientCases) {
                assertEquals(
                    "Lenient date mismatch for ${c.joinToString(",")}",
                    referenceResolveTimestampMs(c[0], c[1], c[2], c[3], c[4], c[5], marchNowMs),
                    ProcessLogcatParser.resolveTimestampMs(c[0], c[1], c[2], c[3], c[4], c[5], marchNowMs),
                )
            }
        }
    }

    @Test
    fun `resolveTimestampMs matches reference calendar across DST spring-forward and fall-back transitions`() {
        // 1-hour DST transitions in America/New_York (2026-03-08 02:00 spring-forward, 2026-11-01 02:00 fall-back)
        withDefaultTimeZone("America/New_York") {
            val springNowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.MARCH, 8, 5, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            for (hour in 0..4) {
                for (minute in listOf(0, 15, 30, 45, 59)) {
                    val expected = referenceResolveTimestampMs(3, 8, hour, minute, 30, 250, springNowMs)
                    val actual = ProcessLogcatParser.resolveTimestampMs(3, 8, hour, minute, 30, 250, springNowMs)
                    assertEquals("NY spring-forward mismatch at $hour:$minute", expected, actual)
                }
            }

            val fallNowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.NOVEMBER, 1, 5, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            for (hour in 0..4) {
                for (minute in listOf(0, 15, 30, 45, 59)) {
                    val expected = referenceResolveTimestampMs(11, 1, hour, minute, 30, 250, fallNowMs)
                    val actual = ProcessLogcatParser.resolveTimestampMs(11, 1, hour, minute, 30, 250, fallNowMs)
                    assertEquals("NY fall-back mismatch at $hour:$minute", expected, actual)
                }
            }
        }

        // 30-minute DST transitions in Australia/Lord_Howe (2026-04-05 fall-back, 2026-10-04 spring-forward)
        withDefaultTimeZone("Australia/Lord_Howe") {
            val springNowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.OCTOBER, 4, 5, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            for (hour in 1..3) {
                for (minute in listOf(0, 15, 29, 30, 45, 59)) {
                    val expected = referenceResolveTimestampMs(10, 4, hour, minute, 10, 100, springNowMs)
                    val actual = ProcessLogcatParser.resolveTimestampMs(10, 4, hour, minute, 10, 100, springNowMs)
                    assertEquals("Lord Howe spring-forward mismatch at $hour:$minute", expected, actual)
                }
            }

            val fallNowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.APRIL, 5, 5, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            for (hour in 1..3) {
                for (minute in listOf(0, 15, 29, 30, 45, 59)) {
                    val expected = referenceResolveTimestampMs(4, 5, hour, minute, 10, 100, fallNowMs)
                    val actual = ProcessLogcatParser.resolveTimestampMs(4, 5, hour, minute, 10, 100, fallNowMs)
                    assertEquals("Lord Howe fall-back mismatch at $hour:$minute", expected, actual)
                }
            }
        }
    }

    @Test
    fun `resolveTimestampMs invalidates caches on runtime timezone changes`() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val nowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.AUGUST, 10, 14, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
            val utcExpected = referenceResolveTimestampMs(8, 10, 12, 34, 56, 789, nowMs)
            val utcActual = ProcessLogcatParser.resolveTimestampMs(8, 10, 12, 34, 56, 789, nowMs)
            assertEquals(utcExpected, utcActual)

            // Switch default timezone at runtime and query the exact same local hour/date.
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            val tokyoExpected = referenceResolveTimestampMs(8, 10, 12, 34, 56, 789, nowMs)
            val tokyoActual = ProcessLogcatParser.resolveTimestampMs(8, 10, 12, 34, 56, 789, nowMs)
            assertEquals(tokyoExpected, tokyoActual)
            assertEquals(utcActual - 9L * 60L * 60L * 1000L, tokyoActual)

            // Switch again to a negative-offset timezone.
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            val laExpected = referenceResolveTimestampMs(8, 10, 12, 34, 56, 789, nowMs)
            val laActual = ProcessLogcatParser.resolveTimestampMs(8, 10, 12, 34, 56, 789, nowMs)
            assertEquals(laExpected, laActual)
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun `resolveTimestampMs returns nowMs for invalid date or time ranges`() {
        val nowMs = 1_766_759_400_000L
        val invalidCases =
            listOf(
                intArrayOf(0, 10, 12, 0, 0, 0),
                intArrayOf(13, 10, 12, 0, 0, 0),
                intArrayOf(6, 0, 12, 0, 0, 0),
                intArrayOf(6, 32, 12, 0, 0, 0),
                intArrayOf(6, 10, -1, 0, 0, 0),
                intArrayOf(6, 10, 24, 0, 0, 0),
                intArrayOf(6, 10, 12, -1, 0, 0),
                intArrayOf(6, 10, 12, 60, 0, 0),
                intArrayOf(6, 10, 12, 0, -1, 0),
                intArrayOf(6, 10, 12, 0, 60, 0),
                intArrayOf(6, 10, 12, 0, 0, -1),
                intArrayOf(6, 10, 12, 0, 0, 1000),
            )
        for (c in invalidCases) {
            assertEquals(
                "Invalid range ${c.joinToString(",")} must return nowMs",
                nowMs,
                ProcessLogcatParser.resolveTimestampMs(c[0], c[1], c[2], c[3], c[4], c[5], nowMs),
            )
        }
    }

    @Test
    fun `resolveTimestampMs matches reference calendar across 4000 logcat lines with fast throughput`() {
        withDefaultTimeZone("America/New_York") {
            val nowMs =
                Calendar
                    .getInstance()
                    .apply {
                        set(2026, Calendar.DECEMBER, 26, 15, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis

            val count = ProcessLogcatBuffer.DEFAULT_MAX_LINES
            val lines =
                Array(count) { i ->
                    val hour = 13 + (i / 2000)
                    val minute = (i / 60) % 60
                    val second = i % 60
                    val millis = (i * 7) % 1000
                    String.format(
                        "12-26 %02d:%02d:%02d.%03d  1234  5678 I easytier_core: peer sync packet #%d",
                        hour,
                        minute,
                        second,
                        millis,
                        i,
                    )
                }

            // Warmup both paths and verify exact parity across all 4,000 entries.
            for (i in 0 until count) {
                val hour = 13 + (i / 2000)
                val minute = (i / 60) % 60
                val second = i % 60
                val millis = (i * 7) % 1000
                val expected = referenceResolveTimestampMs(12, 26, hour, minute, second, millis, nowMs)
                val entry =
                    ProcessLogcatParser.parseLine(
                        line = lines[i],
                        id = i.toLong() + 1L,
                        sortedSecrets = emptyList(),
                        secretSet = emptySet(),
                        nowMs = nowMs,
                    )
                assertNotNull(entry)
                assertEquals("Mismatch on line $i", expected, entry!!.timestampMs)
            }

            // Measure 4,000 timestamp resolutions: reference Calendar.getInstance() vs cached resolver.
            var refChecksum = 0L
            val refStartNs = System.nanoTime()
            for (i in 0 until count) {
                val hour = 13 + (i / 2000)
                val minute = (i / 60) % 60
                val second = i % 60
                val millis = (i * 7) % 1000
                refChecksum += referenceResolveTimestampMs(12, 26, hour, minute, second, millis, nowMs)
            }
            val refElapsedNs = System.nanoTime() - refStartNs

            var optChecksum = 0L
            val optStartNs = System.nanoTime()
            for (i in 0 until count) {
                val hour = 13 + (i / 2000)
                val minute = (i / 60) % 60
                val second = i % 60
                val millis = (i * 7) % 1000
                optChecksum += ProcessLogcatParser.resolveTimestampMs(12, 26, hour, minute, second, millis, nowMs)
            }
            val optElapsedNs = System.nanoTime() - optStartNs

            assertEquals(refChecksum, optChecksum)
            println(
                "ProcessLogcatParser 4000-line resolveTimestampMs: " +
                    "reference=${refElapsedNs / 1_000_000.0}ms, " +
                    "cached=${optElapsedNs / 1_000_000.0}ms",
            )
            assertTrue(
                "Expected cached resolver (${optElapsedNs}ns) to be faster than reference (${refElapsedNs}ns)",
                optElapsedNs < refElapsedNs,
            )
        }
    }

    private fun withDefaultTimeZone(
        timeZoneId: String,
        block: () -> Unit,
    ) {
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(timeZoneId))
        try {
            block()
        } finally {
            TimeZone.setDefault(original)
        }
    }

    private fun referenceResolveTimestampMs(
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        millis: Int,
        nowMs: Long,
    ): Long {
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59 || millis !in 0..999) {
            return nowMs
        }
        val calendar =
            Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.MONTH, month - 1)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, second)
                set(Calendar.MILLISECOND, millis)
            }
        if (calendar.timeInMillis > nowMs + 24L * 60L * 60L * 1000L) {
            calendar.add(Calendar.YEAR, -1)
        }
        return calendar.timeInMillis
    }

    @Test
    fun `multiple live lines within one flushIntervalMs window trigger a single callback`() =
        runBlocking {
            val harness = createPipeProcessHarness()
            val dispatcher = newSingleThreadTestDispatcher("logcat-batch-window-test")
            val callbackCount = AtomicInteger(0)
            val batchDelivered = CompletableDeferred<List<DiagnosticLogEntry>>()
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { harness.process },
                        ioDispatcher = dispatcher,
                        batchSize = 64,
                        flushIntervalMs = 200L,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 100)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { emptySet() },
                            onEntriesUpdated = { entries ->
                                callbackCount.incrementAndGet()
                                if (entries.size >= 5) {
                                    batchDelivered.complete(entries)
                                }
                            },
                        )
                    }

                repeat(5) { idx ->
                    harness.writeLine("12-26 14:22:08.41$idx  4242  4243 I easytier_core: live-line-$idx")
                    if (idx < 4) {
                        delay(10L)
                    }
                }

                val entries = withTimeout(5_000L) { batchDelivered.await() }
                assertEquals(1, callbackCount.get())
                assertEquals(5, entries.size)
                assertEquals((0..4).map { "live-line-$it" }, entries.map { it.message })

                job.cancel(CancellationException("done"))
                job.join()
                assertTrue(harness.destroyed.get())
                assertTrue(harness.streamClosed.get())
            } finally {
                harness.close()
                dispatcher.close()
            }
        }

    @Test
    fun `burst exceeding batchSize drains into buffer and flushes on flushIntervalMs boundary`() =
        runBlocking {
            val harness = createPipeProcessHarness()
            val dispatcher = newSingleThreadTestDispatcher("logcat-burst-test")
            val batchDelivered = CompletableDeferred<List<DiagnosticLogEntry>>()
            val callbackCount = AtomicInteger(0)
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { harness.process },
                        ioDispatcher = dispatcher,
                        batchSize = 8,
                        flushIntervalMs = 200L,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 100)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { emptySet() },
                            onEntriesUpdated = { entries ->
                                callbackCount.incrementAndGet()
                                if (entries.size >= 32) {
                                    batchDelivered.complete(entries)
                                }
                            },
                        )
                    }

                val startNanos = System.nanoTime()
                val burst =
                    (0 until 32).joinToString(separator = "\n", postfix = "\n") { idx ->
                        val ms = idx.toString().padStart(3, '0')
                        "12-26 14:22:08.$ms  4242  4243 I easytier_core: burst-$idx"
                    }
                harness.writeRaw(burst)

                val entries = withTimeout(2_000L) { batchDelivered.await() }
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                assertEquals(1, callbackCount.get())
                assertEquals(32, entries.size)
                assertEquals((0 until 32).map { "burst-$it" }, entries.map { it.message })
                assertTrue("Expected burst flush to wait for flushIntervalMs, got ${elapsedMs}ms", elapsedMs >= 140L)

                job.cancel(CancellationException("done"))
                job.join()
                assertTrue(harness.destroyed.get())
                assertTrue(harness.streamClosed.get())
            } finally {
                harness.close()
                dispatcher.close()
            }
        }

    @Test
    fun `4000-line burst with default settings coalesces callbacks by flushIntervalMs in order`() =
        runBlocking {
            val harness = createPipeProcessHarness()
            val dispatcher = newSingleThreadTestDispatcher("logcat-4000-burst-test")
            val callbackCount = AtomicInteger(0)
            val allDelivered = CompletableDeferred<List<DiagnosticLogEntry>>()
            val lineCount = ProcessLogcatBuffer.DEFAULT_MAX_LINES
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { harness.process },
                        ioDispatcher = dispatcher,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = lineCount)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { emptySet() },
                            onEntriesUpdated = { entries ->
                                callbackCount.incrementAndGet()
                                if (entries.size == lineCount && !allDelivered.isCompleted) {
                                    allDelivered.complete(entries)
                                }
                            },
                        )
                    }

                val payload =
                    buildString(lineCount * 64) {
                        for (idx in 0 until lineCount) {
                            val sec = (idx / 1000) % 60
                            val ms = idx % 1000
                            append("12-26 14:22:")
                            append(sec.toString().padStart(2, '0'))
                            append('.')
                            append(ms.toString().padStart(3, '0'))
                            append("  4242  4243 I easytier_core: burst-4k-")
                            append(idx)
                            append('\n')
                        }
                    }
                val startNanos = System.nanoTime()
                val writerJob =
                    launch(Dispatchers.IO) {
                        harness.writeRaw(payload)
                    }

                val entries = withTimeout(5_000L) { allDelivered.await() }
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                writerJob.join()
                val callbacks = callbackCount.get()
                val uncoalescedBatches = lineCount / DefaultProcessLogcatReader.DEFAULT_BATCH_SIZE
                val maxExpectedCallbacks =
                    maxOf(
                        2,
                        (elapsedMs / DefaultProcessLogcatReader.DEFAULT_FLUSH_INTERVAL_MS).toInt() + 2,
                    )
                assertTrue(
                    "Expected coalesced callbacks (<= $maxExpectedCallbacks and < $uncoalescedBatches) " +
                        "for 4000-line burst in ${elapsedMs}ms, got $callbacks",
                    callbacks in 1..maxExpectedCallbacks && callbacks < uncoalescedBatches,
                )
                assertEquals(lineCount, entries.size)
                assertEquals("burst-4k-0", entries.first().message)
                assertEquals("burst-4k-${lineCount - 1}", entries.last().message)

                job.cancel(CancellationException("done"))
                job.join()
                assertTrue(harness.destroyed.get())
                assertTrue(harness.streamClosed.get())
            } finally {
                harness.close()
                dispatcher.close()
            }
        }

    @Test
    fun `isolated live line flushes promptly after flushIntervalMs`() =
        runBlocking {
            val harness = createPipeProcessHarness()
            val dispatcher = newSingleThreadTestDispatcher("logcat-isolated-test")
            val lineDelivered = CompletableDeferred<List<DiagnosticLogEntry>>()
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { harness.process },
                        ioDispatcher = dispatcher,
                        batchSize = 64,
                        flushIntervalMs = 80L,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 100)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { emptySet() },
                            onEntriesUpdated = { entries ->
                                if (entries.isNotEmpty()) {
                                    lineDelivered.complete(entries)
                                }
                            },
                        )
                    }

                val startNanos = System.nanoTime()
                harness.writeLine("12-26 14:22:08.412  4242  4243 W easytier_core: isolated-event")

                val entries = withTimeout(2_000L) { lineDelivered.await() }
                val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                assertEquals(1, entries.size)
                assertEquals("isolated-event", entries[0].message)
                assertTrue("Expected flush after flushIntervalMs, got ${elapsedMs}ms", elapsedMs >= 50L)

                job.cancel(CancellationException("done"))
                job.join()
                assertTrue(harness.destroyed.get())
                assertTrue(harness.streamClosed.get())
            } finally {
                harness.close()
                dispatcher.close()
            }
        }

    @Test
    fun `200 live lines spaced 5 ms apart batch into at most 15 flushes`() =
        runBlocking {
            val harness = createPipeProcessHarness()
            val dispatcher = newSingleThreadTestDispatcher("logcat-200-lines-test")
            val callbackCount = AtomicInteger(0)
            val lastSnapshot = AtomicReference<List<DiagnosticLogEntry>>(emptyList())
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { harness.process },
                        ioDispatcher = dispatcher,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 500)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { emptySet() },
                            onEntriesUpdated = { entries ->
                                callbackCount.incrementAndGet()
                                lastSnapshot.set(entries)
                            },
                        )
                    }

                repeat(200) { idx ->
                    val ms = (idx % 1000).toString().padStart(3, '0')
                    harness.writeLine("12-26 14:22:08.$ms  4242  4243 I easytier_core: line-$idx")
                    delay(5L)
                }
                harness.closeWriter()

                withTimeout(5_000L) { job.join() }

                val count = callbackCount.get()
                val entries = lastSnapshot.get()
                assertEquals(200, entries.size)
                assertEquals("line-0", entries.first().message)
                assertEquals("line-199", entries.last().message)
                assertTrue(
                    "Expected at most 15 flush callbacks for 200 live lines spaced 5 ms apart, but got $count",
                    count in 1..15,
                )
            } finally {
                harness.close()
                dispatcher.close()
            }
        }

    @Test
    fun `constructor rejects non-positive batchSize or flushIntervalMs`() {
        assertThrows(IllegalArgumentException::class.java) {
            DefaultProcessLogcatReader(batchSize = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DefaultProcessLogcatReader(batchSize = -5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DefaultProcessLogcatReader(flushIntervalMs = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DefaultProcessLogcatReader(flushIntervalMs = -100L)
        }
    }

    @Test
    fun `stream invokes onStreamReady after process starts before any log line arrives`() =
        runBlocking {
            val harness = createPipeProcessHarness()
            val dispatcher = newSingleThreadTestDispatcher("logcat-ready-test")
            val streamReady = CompletableDeferred<Unit>()
            val readyCalls = AtomicInteger(0)
            val entriesCalls = AtomicInteger(0)
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { harness.process },
                        ioDispatcher = dispatcher,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 10)

                val job =
                    launch {
                        reader.stream(
                            buffer = buffer,
                            knownSecretsProvider = { emptySet() },
                            onEntriesUpdated = { entriesCalls.incrementAndGet() },
                            onStreamReady = {
                                readyCalls.incrementAndGet()
                                streamReady.complete(Unit)
                            },
                        )
                    }

                withTimeout(5_000L) { streamReady.await() }
                assertEquals(1, readyCalls.get())
                assertEquals(0, entriesCalls.get())

                job.cancel(CancellationException("done"))
                job.join()
                assertTrue(harness.destroyed.get())
            } finally {
                harness.close()
                dispatcher.close()
            }
        }

    @Test
    fun `stream does not invoke onStreamReady when process startup fails`() =
        runBlocking {
            val dispatcher = newSingleThreadTestDispatcher("logcat-ready-fail-test")
            val readyCalls = AtomicInteger(0)
            try {
                val reader =
                    DefaultProcessLogcatReader(
                        pidProvider = { 4242 },
                        processStarter = { throw java.io.IOException("logcat binary missing") },
                        ioDispatcher = dispatcher,
                    )
                val buffer = ProcessLogcatBuffer(maxEntries = 10)
                var caught: Throwable? = null
                try {
                    reader.stream(
                        buffer = buffer,
                        knownSecretsProvider = { emptySet() },
                        onEntriesUpdated = {},
                        onStreamReady = { readyCalls.incrementAndGet() },
                    )
                } catch (e: java.io.IOException) {
                    caught = e
                }
                assertNotNull(caught)
                assertEquals(0, readyCalls.get())
            } finally {
                dispatcher.close()
            }
        }

    private fun newSingleThreadTestDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    private class PipeProcessHarness(
        val process: Process,
        val destroyed: AtomicBoolean,
        val streamClosed: AtomicBoolean,
        private val pipeOut: PipedOutputStream,
        private val pipeIn: PipedInputStream,
    ) {
        fun writeLine(line: String) {
            writeRaw("$line\n")
        }

        fun writeRaw(text: String) {
            pipeOut.write(text.toByteArray(StandardCharsets.UTF_8))
            pipeOut.flush()
        }

        fun closeWriter() {
            try {
                pipeOut.close()
            } catch (_: Throwable) {
            }
        }

        fun close() {
            try {
                pipeOut.close()
            } catch (_: Throwable) {
            }
            try {
                pipeIn.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun createPipeProcessHarness(): PipeProcessHarness {
        val destroyed = AtomicBoolean(false)
        val streamClosed = AtomicBoolean(false)
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut, 64 * 1024)
        val fakeProcess =
            object : Process() {
                private val trackedInput =
                    object : InputStream() {
                        override fun read(): Int = pipeIn.read()

                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int = pipeIn.read(b, off, len)

                        override fun available(): Int = pipeIn.available()

                        override fun close() {
                            streamClosed.set(true)
                            pipeIn.close()
                        }
                    }

                override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

                override fun getInputStream(): InputStream = trackedInput

                override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

                override fun waitFor(): Int = 0

                override fun exitValue(): Int = 0

                override fun destroy() {
                    destroyed.set(true)
                    try {
                        pipeOut.close()
                    } catch (_: Throwable) {
                    }
                    try {
                        pipeIn.close()
                    } catch (_: Throwable) {
                    }
                }
            }
        return PipeProcessHarness(
            process = fakeProcess,
            destroyed = destroyed,
            streamClosed = streamClosed,
            pipeOut = pipeOut,
            pipeIn = pipeIn,
        )
    }
}
