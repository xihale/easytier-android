package com.easytier.android.ui.screens.toml

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TomlIoStreamTest {
    private fun newBackgroundDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    @Test
    fun writeTomlToStreamRunsOnInjectedDispatcherAndWritesUtf8() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val workerThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-write-worker")
            try {
                val content = "# 中文注释\n[network_identity]\nnetwork_name = \"office-mesh\"\n"
                val output = ByteArrayOutputStream()

                val result =
                    writeTomlToStream(
                        content = content,
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) {
                        workerThread.set(Thread.currentThread().name)
                        output
                    }

                assertTrue(result.isSuccess)
                assertTrue(
                    "Expected worker thread prefix 'toml-write-worker', got '${workerThread.get()}'",
                    workerThread.get()?.startsWith("toml-write-worker") == true,
                )
                assertNotEquals(callerThread, workerThread.get())
                assertEquals(content, output.toString(Charsets.UTF_8.name()))
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readTomlFromStreamRunsOnInjectedDispatcherAndRoundTripsUtf8() =
        runBlocking {
            val callerThread = Thread.currentThread().name
            val workerThread = AtomicReference<String>()
            val dispatcher = newBackgroundDispatcher("toml-read-worker")
            try {
                val content = "# 配置导出\n[network_identity]\nnetwork_name = \"测试网络\"\n"
                val output = ByteArrayOutputStream()

                val writeResult =
                    writeTomlToStream(
                        content = content,
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) { output }
                assertTrue(writeResult.isSuccess)

                val readResult =
                    readTomlFromStream(dispatcher = dispatcher) {
                        workerThread.set(Thread.currentThread().name)
                        ByteArrayInputStream(output.toByteArray())
                    }

                assertTrue(readResult.isSuccess)
                assertTrue(
                    "Expected worker thread prefix 'toml-read-worker', got '${workerThread.get()}'",
                    workerThread.get()?.startsWith("toml-read-worker") == true,
                )
                assertNotEquals(callerThread, workerThread.get())
                assertEquals(content, readResult.getOrNull())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun writeTomlToStreamFailsWhenStreamIsNull() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-write-null")
            try {
                val result =
                    writeTomlToStream(
                        content = "network_name = \"test\"",
                        nullStreamErrorMessage = "Cannot write to selected location",
                        dispatcher = dispatcher,
                    ) { null }

                assertTrue(result.isFailure)
                assertEquals("Cannot write to selected location", result.exceptionOrNull()?.message)
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readTomlFromStreamReturnsNullWhenStreamIsNull() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-null")
            try {
                val result = readTomlFromStream(dispatcher = dispatcher) { null }

                assertTrue(result.isSuccess)
                assertNull(result.getOrNull())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readTomlFromStreamAcceptsExactLimitAndRejectsOversizedInput() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-limit")
            try {
                val exactBytes = ByteArray(MAX_IMPORT_TOML_BYTES) { 'a'.code.toByte() }
                val exactResult =
                    readTomlFromStream(dispatcher = dispatcher) {
                        ByteArrayInputStream(exactBytes)
                    }
                assertTrue(exactResult.isSuccess)
                assertEquals(MAX_IMPORT_TOML_BYTES, exactResult.getOrNull()?.length)

                val readCalls = AtomicInteger(0)
                val oversizedStream =
                    object : InputStream() {
                        private var remaining = MAX_IMPORT_TOML_BYTES + 65_536

                        override fun read(): Int = if (remaining-- > 0) 'x'.code else -1

                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int {
                            readCalls.incrementAndGet()
                            if (remaining <= 0) return -1
                            val toRead = minOf(len, remaining)
                            b.fill('x'.code.toByte(), off, off + toRead)
                            remaining -= toRead
                            return toRead
                        }
                    }

                val oversizedResult = readTomlFromStream(dispatcher = dispatcher) { oversizedStream }
                assertTrue(oversizedResult.isFailure)
                assertTrue(
                    "Expected size limit error message, got: ${oversizedResult.exceptionOrNull()?.message}",
                    oversizedResult.exceptionOrNull()?.message?.contains(MAX_IMPORT_TOML_BYTES.toString()) == true,
                )
                // Verify reading stopped promptly once limit was exceeded rather than draining the whole stream.
                assertTrue(readCalls.get() <= (MAX_IMPORT_TOML_BYTES / DEFAULT_BUFFER_SIZE) + 2)
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun writeTomlToStreamPropagatesCancellationException() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-write-cancel")
            try {
                try {
                    writeTomlToStream(
                        content = "network_name = \"test\"",
                        nullStreamErrorMessage = "Cannot write",
                        dispatcher = dispatcher,
                    ) {
                        throw CancellationException("write cancelled")
                    }
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("write cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readTomlFromStreamPropagatesCancellationException() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-cancel")
            try {
                try {
                    readTomlFromStream(dispatcher = dispatcher) {
                        throw CancellationException("read cancelled")
                    }
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("read cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun readTomlFromStreamCancelsInFlightChunkedRead() =
        runBlocking {
            val dispatcher = newBackgroundDispatcher("toml-read-inflight-cancel")
            try {
                val firstChunkRead = CountDownLatch(1)
                val allowSecondChunk = CountDownLatch(1)
                val completedNormally = AtomicReference<Boolean>(false)

                val job =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        readTomlFromStream(dispatcher = dispatcher) {
                            object : InputStream() {
                                private var chunks = 0

                                override fun read(): Int = 'a'.code

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    chunks++
                                    if (chunks == 1) {
                                        b[off] = 'a'.code.toByte()
                                        firstChunkRead.countDown()
                                        return 1
                                    }
                                    allowSecondChunk.await(5, TimeUnit.SECONDS)
                                    b[off] = 'b'.code.toByte()
                                    return 1
                                }
                            }
                        }
                        completedNormally.set(true)
                    }

                assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
                job.cancel()
                allowSecondChunk.countDown()
                job.join()

                assertTrue(job.isCancelled)
                assertEquals(false, completedNormally.get())
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun blockingStreamsDoNotBlockCallerThread() {
        val blockingDelayMs = 250L
        val callerDispatcher = newBackgroundDispatcher("fake-main-thread")
        val ioDispatcher = newBackgroundDispatcher("toml-io-worker")
        val scope = CoroutineScope(callerDispatcher)
        try {
            val writeDone = CountDownLatch(1)
            val readDone = CountDownLatch(1)
            val writeReturnElapsedMs = AtomicReference<Long>()
            val readReturnElapsedMs = AtomicReference<Long>()

            val launchFinished = CountDownLatch(2)

            // Simulate main-thread callback launching writeTomlToStream
            scope.launch {
                val startNs = System.nanoTime()
                launch {
                    val result =
                        writeTomlToStream(
                            content = "network_name = \"slow-cloud\"",
                            nullStreamErrorMessage = "Cannot write",
                            dispatcher = ioDispatcher,
                        ) {
                            object : OutputStream() {
                                override fun write(b: Int) {
                                    Thread.sleep(blockingDelayMs)
                                }

                                override fun write(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ) {
                                    Thread.sleep(blockingDelayMs)
                                }
                            }
                        }
                    assertTrue(result.isSuccess)
                    writeDone.countDown()
                }
                writeReturnElapsedMs.set((System.nanoTime() - startNs) / 1_000_000L)
                launchFinished.countDown()
            }

            // Simulate main-thread callback launching readTomlFromStream
            scope.launch {
                val startNs = System.nanoTime()
                launch {
                    val result =
                        readTomlFromStream(dispatcher = ioDispatcher) {
                            Thread.sleep(blockingDelayMs)
                            ByteArrayInputStream("network_name = \"slow-cloud\"".toByteArray(Charsets.UTF_8))
                        }
                    assertTrue(result.isSuccess)
                    assertEquals("network_name = \"slow-cloud\"", result.getOrNull())
                    readDone.countDown()
                }
                readReturnElapsedMs.set((System.nanoTime() - startNs) / 1_000_000L)
                launchFinished.countDown()
            }

            assertTrue("Caller callbacks did not return in time", launchFinished.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Expected write callback to return in < 5ms on caller thread, took ${writeReturnElapsedMs.get()}ms",
                writeReturnElapsedMs.get() < 5L,
            )
            assertTrue(
                "Expected read callback to return in < 5ms on caller thread, took ${readReturnElapsedMs.get()}ms",
                readReturnElapsedMs.get() < 5L,
            )
            assertTrue("Background write did not complete", writeDone.await(5, TimeUnit.SECONDS))
            assertTrue("Background read did not complete", readDone.await(5, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
            callerDispatcher.close()
            ioDispatcher.close()
        }
    }
}
