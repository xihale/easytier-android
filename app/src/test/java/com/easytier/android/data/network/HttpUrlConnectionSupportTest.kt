package com.easytier.android.data.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HttpUrlConnectionSupportTest {
    @Test
    fun `withCancellationDisconnect returns result without disconnecting on normal completion`() =
        runBlocking {
            val disconnectCalls = AtomicInteger(0)
            val connection =
                FakeConnection(
                    url = URL("https://example.com/resource"),
                    onDisconnect = { disconnectCalls.incrementAndGet() },
                )

            val result =
                withCancellationDisconnect(connection) {
                    "ok"
                }

            assertEquals("ok", result)
            assertEquals(0, disconnectCalls.get())
        }

    @Test
    fun `withCancellationDisconnect disconnects and propagates CancellationException on cancel`() =
        runBlocking {
            val blockEntered = CountDownLatch(1)
            val blockExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val disconnectCalls = AtomicInteger(0)
            val caughtCancellation = AtomicBoolean(false)

            val connection =
                FakeConnection(
                    url = URL("https://example.com/slow"),
                    onDisconnect = {
                        disconnectCalls.incrementAndGet()
                        disconnected.countDown()
                        throw RuntimeException("Simulated disconnect failure")
                    },
                )

            val job =
                launch(Dispatchers.Default) {
                    try {
                        withContext(Dispatchers.IO) {
                            withCancellationDisconnect(connection) {
                                blockEntered.countDown()
                                try {
                                    if (!disconnected.await(5, TimeUnit.SECONDS)) {
                                        throw AssertionError("disconnect() was not called on cancellation")
                                    }
                                    throw IOException("Socket closed")
                                } finally {
                                    blockExited.countDown()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        caughtCancellation.set(true)
                        throw e
                    }
                }

            assertTrue(blockEntered.await(3, TimeUnit.SECONDS))
            job.cancel()
            withTimeout(2_000L) {
                job.join()
            }

            assertTrue(disconnected.await(2, TimeUnit.SECONDS))
            assertTrue(blockExited.await(2, TimeUnit.SECONDS))
            assertEquals(1, disconnectCalls.get())
            assertTrue(job.isCancelled)
            assertTrue(caughtCancellation.get())
        }

    @Test
    fun `withCancellationDisconnect rethrows IOException when coroutine is active`() =
        runBlocking {
            val disconnectCalls = AtomicInteger(0)
            val connection =
                FakeConnection(
                    url = URL("https://example.com/error"),
                    onDisconnect = { disconnectCalls.incrementAndGet() },
                )

            try {
                withCancellationDisconnect(connection) {
                    throw IOException("Network failure")
                }
                fail("Expected IOException")
            } catch (e: IOException) {
                assertEquals("Network failure", e.message)
            }

            assertEquals(0, disconnectCalls.get())
        }

    @Test
    fun `readBytesLimited reads up to exact limit across multiple chunks`() =
        runBlocking {
            val payload = ByteArray(100) { (it % 127).toByte() }
            val result =
                readBytesLimited(
                    input = ByteArrayInputStream(payload),
                    maxBytes = payload.size,
                    bufferSize = 17,
                )

            assertArrayEquals(payload, result)
        }

    @Test
    fun `readBytesLimited throws default IOException when stream exceeds maxBytes`() =
        runBlocking {
            val payload = ByteArray(65) { 'x'.code.toByte() }
            try {
                readBytesLimited(
                    input = ByteArrayInputStream(payload),
                    maxBytes = 64,
                    bufferSize = 16,
                )
                fail("Expected IOException on limit overflow")
            } catch (e: IOException) {
                assertEquals("Response exceeds 64 bytes", e.message)
            }
        }

    @Test
    fun `readBytesLimited invokes custom onLimitExceeded handler when stream exceeds maxBytes`() =
        runBlocking {
            class CustomLimitException(
                message: String,
            ) : IOException(message)

            val payload = ByteArray(33) { 'a'.code.toByte() }
            try {
                readBytesLimited(
                    input = ByteArrayInputStream(payload),
                    maxBytes = 32,
                    bufferSize = 8,
                    onLimitExceeded = { throw CustomLimitException("Custom cap 32") },
                )
                fail("Expected CustomLimitException")
            } catch (e: CustomLimitException) {
                assertEquals("Custom cap 32", e.message)
            }
        }

    @Test
    fun `readBytesLimited propagates CancellationException when cancelled between reads`() =
        runBlocking {
            val readBlocked = CountDownLatch(1)
            val allowContinue = CountDownLatch(1)
            val caughtCancellation = AtomicBoolean(false)

            val stream =
                object : InputStream() {
                    private var reads = 0

                    override fun read(): Int = throw UnsupportedOperationException()

                    override fun read(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        if (reads == 0) {
                            reads++
                            readBlocked.countDown()
                            assertTrue(allowContinue.await(5, TimeUnit.SECONDS))
                            b[off] = 'a'.code.toByte()
                            return 1
                        }
                        throw AssertionError("Should not invoke subsequent read after cancellation")
                    }
                }

            val job =
                launch(Dispatchers.IO) {
                    try {
                        readBytesLimited(input = stream, maxBytes = 1024, bufferSize = 8)
                    } catch (e: CancellationException) {
                        caughtCancellation.set(true)
                        throw e
                    }
                }

            assertTrue(readBlocked.await(3, TimeUnit.SECONDS))
            job.cancel()
            allowContinue.countDown()
            withTimeout(2_000L) {
                job.join()
            }

            assertTrue(job.isCancelled)
            assertTrue(caughtCancellation.get())
        }

    @Test
    fun `readUtf8Limited decodes multi-byte UTF-8 across buffer boundaries and enforces byte limit`() =
        runBlocking {
            val text = "你好，EasyTier！".repeat(5)
            val bytes = text.toByteArray(Charsets.UTF_8)

            val decoded =
                readUtf8Limited(
                    input = ByteArrayInputStream(bytes),
                    maxBytes = bytes.size,
                    bufferSize = 5,
                )
            assertEquals(text, decoded)

            try {
                readUtf8Limited(
                    input = ByteArrayInputStream(bytes),
                    maxBytes = bytes.size - 1,
                    bufferSize = 5,
                )
                fail("Expected IOException when UTF-8 byte count exceeds maxBytes")
            } catch (e: IOException) {
                assertEquals("Response exceeds ${bytes.size - 1} bytes", e.message)
            }
        }

    private class FakeConnection(
        url: URL,
        private val onDisconnect: () -> Unit = {},
    ) : HttpURLConnection(url) {
        override fun connect() = Unit

        override fun disconnect() {
            onDisconnect()
        }

        override fun usingProxy(): Boolean = false
    }
}
