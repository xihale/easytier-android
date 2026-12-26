package com.easytier.android.core.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
}
