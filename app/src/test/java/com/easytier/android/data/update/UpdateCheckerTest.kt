package com.easytier.android.data.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.util.concurrent.atomic.AtomicReference

class UpdateCheckerTest {
    @Test
    fun `checkNow disconnects and propagates CancellationException when blocked in responseCode`() =
        runBlocking {
            val responseCodeEntered = CountDownLatch(1)
            val responseCodeExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val disconnectCalls = AtomicInteger(0)
            val caughtCancellation = AtomicBoolean(false)
            val resultRef = AtomicReference<UpdateCheckResult?>(null)

            val checker =
                UpdateChecker(
                    settingsRepository = null,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            onResponseCode = {
                                responseCodeEntered.countDown()
                                try {
                                    if (!disconnected.await(5, TimeUnit.SECONDS)) {
                                        throw AssertionError("disconnect() was not called on cancellation")
                                    }
                                    throw IOException("Socket closed")
                                } finally {
                                    responseCodeExited.countDown()
                                }
                            },
                            onDisconnect = {
                                val count = disconnectCalls.incrementAndGet()
                                disconnected.countDown()
                                if (count > 1) {
                                    throw RuntimeException("Simulated double disconnect failure")
                                }
                            },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val job =
                launch(Dispatchers.Default) {
                    try {
                        resultRef.set(checker.checkNow())
                    } catch (e: CancellationException) {
                        caughtCancellation.set(true)
                        throw e
                    }
                }

            assertTrue(responseCodeEntered.await(3, TimeUnit.SECONDS))
            job.cancel()
            withTimeout(2_000L) {
                job.join()
            }

            assertTrue(disconnected.await(2, TimeUnit.SECONDS))
            assertTrue(responseCodeExited.await(2, TimeUnit.SECONDS))
            assertTrue(job.isCancelled)
            assertTrue(caughtCancellation.get())
            assertNull(resultRef.get())
        }

    @Test
    fun `checkNow disconnects and propagates CancellationException when blocked in body read`() =
        runBlocking {
            val readBlocked = CountDownLatch(1)
            val readExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val caughtCancellation = AtomicBoolean(false)
            val resultRef = AtomicReference<UpdateCheckResult?>(null)

            val checker =
                UpdateChecker(
                    settingsRepository = null,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            inputStreamProvider = {
                                object : InputStream() {
                                    private var firstChunkSent = false

                                    override fun read(): Int = throw UnsupportedOperationException()

                                    override fun read(
                                        b: ByteArray,
                                        off: Int,
                                        len: Int,
                                    ): Int {
                                        if (!firstChunkSent) {
                                            firstChunkSent = true
                                            val partial = """{"tag_name":"v0.3.0",""".toByteArray()
                                            System.arraycopy(partial, 0, b, off, partial.size)
                                            return partial.size
                                        }
                                        readBlocked.countDown()
                                        try {
                                            if (!disconnected.await(5, TimeUnit.SECONDS)) {
                                                throw AssertionError("disconnect() was not called on cancellation")
                                            }
                                            throw IOException("Stream closed on disconnect")
                                        } finally {
                                            readExited.countDown()
                                        }
                                    }
                                }
                            },
                            onDisconnect = { disconnected.countDown() },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val job =
                launch(Dispatchers.Default) {
                    try {
                        resultRef.set(checker.checkNow())
                    } catch (e: CancellationException) {
                        caughtCancellation.set(true)
                        throw e
                    }
                }

            assertTrue(readBlocked.await(3, TimeUnit.SECONDS))
            job.cancel()
            withTimeout(2_000L) {
                job.join()
            }

            assertTrue(disconnected.await(2, TimeUnit.SECONDS))
            assertTrue(readExited.await(2, TimeUnit.SECONDS))
            assertTrue(job.isCancelled)
            assertTrue(caughtCancellation.get())
            assertNull(resultRef.get())
        }

    @Test
    fun `checkNow maps non-cancellation IOException to Error`() =
        runBlocking {
            val checker =
                UpdateChecker(
                    settingsRepository = null,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { _ -> throw IOException("Network unreachable") },
                    currentVersionProvider = { "0.2.0" },
                )

            assertEquals(UpdateCheckResult.Error, checker.checkNow())
        }

    @Test
    fun `checkNow parses valid newer release response`() =
        runBlocking {
            val responseJson =
                """
                {
                  "tag_name": "v0.3.0",
                  "html_url": "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                  "body": "Release notes"
                }
                """.trimIndent()
            val checker =
                UpdateChecker(
                    settingsRepository = null,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            inputStreamProvider = { ByteArrayInputStream(responseJson.toByteArray()) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val result = checker.checkNow()
            assertTrue(result is UpdateCheckResult.Newer)
            val newer = result as UpdateCheckResult.Newer
            assertEquals("0.3.0", newer.info.version)
            assertEquals("https://github.com/xihale/easytier-android/releases/tag/v0.3.0", newer.info.url)
        }

    @Test
    fun `checkNow enforces MAX_RESPONSE_BYTES streaming cap`() =
        runBlocking {
            val prefix =
                """{"tag_name":"v0.3.0","html_url":"https://github.com/xihale/easytier-android/releases/tag/v0.3.0","body":""""
            val suffix = """"}"""
            val exactBodyPadding =
                "a".repeat(UpdateChecker.MAX_RESPONSE_BYTES - prefix.toByteArray().size - suffix.toByteArray().size)
            val exactJsonBytes = (prefix + exactBodyPadding + suffix).toByteArray(Charsets.UTF_8)
            assertEquals(UpdateChecker.MAX_RESPONSE_BYTES, exactJsonBytes.size)

            val exactChecker =
                UpdateChecker(
                    settingsRepository = null,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            inputStreamProvider = { ByteArrayInputStream(exactJsonBytes) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val exactResult = exactChecker.checkNow()
            assertTrue(exactResult is UpdateCheckResult.Newer)
            assertEquals("0.3.0", (exactResult as UpdateCheckResult.Newer).info.version)

            val oversizedBytes = ByteArray(UpdateChecker.MAX_RESPONSE_BYTES + 1) { 'a'.code.toByte() }
            val oversizedChecker =
                UpdateChecker(
                    settingsRepository = null,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            inputStreamProvider = { ByteArrayInputStream(oversizedBytes) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            assertEquals(UpdateCheckResult.Error, oversizedChecker.checkNow())
        }

    private class BlockingHttpURLConnection(
        url: URL,
        private val statusCode: Int = 200,
        private val onResponseCode: (() -> Int)? = null,
        private val inputStreamProvider: (() -> InputStream)? = null,
        private val onDisconnect: () -> Unit = {},
    ) : HttpURLConnection(url) {
        override fun connect() = Unit

        override fun disconnect() {
            onDisconnect()
        }

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int = onResponseCode?.invoke() ?: statusCode

        override fun getInputStream(): InputStream = inputStreamProvider?.invoke() ?: ByteArrayInputStream(ByteArray(0))
    }
}
