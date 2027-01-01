package com.easytier.android.data.network

import com.easytier.android.ui.screens.toml.MAX_IMPORT_TOML_BYTES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class RemoteTomlFetcherTest {
    @Test
    fun `validateRemoteTomlUrl accepts valid https urls and trims whitespace`() {
        val standard = validateRemoteTomlUrl("  https://config.example.com/office-mesh.toml  ")
        assertTrue(standard is RemoteTomlUrlValidationResult.Valid)
        assertEquals(
            "https://config.example.com/office-mesh.toml",
            (standard as RemoteTomlUrlValidationResult.Valid).url.toString(),
        )

        val withPortAndQuery = validateRemoteTomlUrl("https://config.example.com:8443/team/net.toml?v=1")
        assertTrue(withPortAndQuery is RemoteTomlUrlValidationResult.Valid)

        val ipv6 = validateRemoteTomlUrl("https://[2001:db8::1]/net.toml")
        assertTrue(ipv6 is RemoteTomlUrlValidationResult.Valid)
    }

    @Test
    fun `validateRemoteTomlUrl rejects empty, non-https, userinfo, trailing dot, and backslashes`() {
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.Empty),
            validateRemoteTomlUrl("   "),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.NotHttps),
            validateRemoteTomlUrl("http://example.com/net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.NotHttps),
            validateRemoteTomlUrl("ftp://example.com/net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.NotHttps),
            validateRemoteTomlUrl("example.com/net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl),
            validateRemoteTomlUrl("https://user:pass@example.com/net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl),
            validateRemoteTomlUrl("https://example.com./net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl),
            validateRemoteTomlUrl("https://example.com\\net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl),
            validateRemoteTomlUrl("https:///net.toml"),
        )
        assertEquals(
            RemoteTomlUrlValidationResult.Invalid(RemoteTomlUrlValidationError.InvalidUrl),
            validateRemoteTomlUrl("https://example.com/bad space.toml"),
        )
    }

    @Test
    fun `fetch does not open connection when initial url is invalid`() =
        runBlocking {
            val connectionCalls = AtomicInteger(0)
            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        connectionCalls.incrementAndGet()
                        FakeHttpURLConnection(url = url)
                    },
                )

            val result = fetcher.fetch("http://example.com/net.toml")
            assertEquals(
                RemoteTomlFetchResult.Failure(
                    RemoteTomlFetchError.InvalidUrl(RemoteTomlUrlValidationError.NotHttps),
                ),
                result,
            )
            assertEquals(0, connectionCalls.get())
        }

    @Test
    fun `fetch downloads valid utf8 toml and strips utf8 bom`() =
        runBlocking {
            val expectedToml =
                """
                [network_identity]
                network_name = "office-mesh"
                """.trimIndent()
            val payload = ("\uFEFF$expectedToml").toByteArray(Charsets.UTF_8)
            var capturedFollowRedirects = true
            var capturedConnectTimeout = 0
            var capturedReadTimeout = 0
            val disconnected = AtomicBoolean(false)

            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            body = payload,
                            onDisconnect = { disconnected.set(true) },
                        ).also { conn ->
                            conn.onResponseCodeHook = {
                                capturedFollowRedirects = conn.instanceFollowRedirects
                                capturedConnectTimeout = conn.connectTimeout
                                capturedReadTimeout = conn.readTimeout
                            }
                        }
                    },
                )

            val result = fetcher.fetch("https://config.example.com/office-mesh.toml")
            assertEquals(RemoteTomlFetchResult.Success(expectedToml), result)
            assertFalse(capturedFollowRedirects)
            assertEquals(RemoteTomlFetcher.DEFAULT_CONNECT_TIMEOUT_MS, capturedConnectTimeout)
            assertEquals(RemoteTomlFetcher.DEFAULT_READ_TIMEOUT_MS, capturedReadTimeout)
            assertTrue(disconnected.get())
        }

    @Test
    fun `fetch follows up to 5 https redirects including relative locations`() =
        runBlocking {
            val requestedUrls = mutableListOf<String>()
            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        requestedUrls += url.toString()
                        when (url.toString()) {
                            "https://config.example.com/hop0" -> {
                                FakeHttpURLConnection(url, statusCode = 301, headers = mapOf("Location" to "/hop1"))
                            }

                            "https://config.example.com/hop1" -> {
                                FakeHttpURLConnection(url, statusCode = 302, headers = mapOf("Location" to "https://cdn.example.com/hop2"))
                            }

                            "https://cdn.example.com/hop2" -> {
                                FakeHttpURLConnection(url, statusCode = 303, headers = mapOf("Location" to "/hop3"))
                            }

                            "https://cdn.example.com/hop3" -> {
                                FakeHttpURLConnection(url, statusCode = 307, headers = mapOf("Location" to "/hop4"))
                            }

                            "https://cdn.example.com/hop4" -> {
                                FakeHttpURLConnection(url, statusCode = 308, headers = mapOf("Location" to "/final.toml"))
                            }

                            "https://cdn.example.com/final.toml" -> {
                                FakeHttpURLConnection(url, statusCode = 200, body = "ipv4 = \"10.144.144.1\"".toByteArray())
                            }

                            else -> {
                                error("Unexpected URL: $url")
                            }
                        }
                    },
                )

            val result = fetcher.fetch("https://config.example.com/hop0")
            assertEquals(RemoteTomlFetchResult.Success("ipv4 = \"10.144.144.1\""), result)
            assertEquals(6, requestedUrls.size)
        }

    @Test
    fun `fetch rejects more than 5 redirects`() =
        runBlocking {
            val hops = AtomicInteger(0)
            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        val next = hops.incrementAndGet()
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 302,
                            headers = mapOf("Location" to "https://config.example.com/hop$next"),
                        )
                    },
                )

            val result = fetcher.fetch("https://config.example.com/start")
            assertEquals(RemoteTomlFetchResult.Failure(RemoteTomlFetchError.TooManyRedirects), result)
            assertEquals(6, hops.get())
        }

    @Test
    fun `fetch rejects redirect downgrade to http without opening downgraded url`() =
        runBlocking {
            val requestedUrls = mutableListOf<String>()
            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        requestedUrls += url.toString()
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 302,
                            headers = mapOf("Location" to "http://insecure.example.com/net.toml"),
                        )
                    },
                )

            val result = fetcher.fetch("https://config.example.com/net.toml")
            assertEquals(RemoteTomlFetchResult.Failure(RemoteTomlFetchError.RedirectToNonHttps), result)
            assertEquals(listOf("https://config.example.com/net.toml"), requestedUrls)
        }

    @Test
    fun `fetch rejects redirect with embedded userinfo or backslash`() =
        runBlocking {
            val fetcherWithUserInfo =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 302,
                            headers = mapOf("Location" to "https://user:pass@config.example.com/net.toml"),
                        )
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.RedirectToNonHttps),
                fetcherWithUserInfo.fetch("https://config.example.com/net.toml"),
            )

            val fetcherWithBackslash =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 302,
                            headers = mapOf("Location" to "https://config.example.com\\net.toml"),
                        )
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.RedirectToNonHttps),
                fetcherWithBackslash.fetch("https://config.example.com/net.toml"),
            )
        }

    @Test
    fun `fetch maps http 4xx, 5xx, missing redirect location, and socket timeout`() =
        runBlocking {
            val fetcher404 =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url -> FakeHttpURLConnection(url, statusCode = 404) },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(404)),
                fetcher404.fetch("https://config.example.com/missing.toml"),
            )

            val fetcher503 =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url -> FakeHttpURLConnection(url, statusCode = 503) },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(503)),
                fetcher503.fetch("https://config.example.com/down.toml"),
            )

            val fetcherMissingLocation =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url -> FakeHttpURLConnection(url, statusCode = 302) },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(302)),
                fetcherMissingLocation.fetch("https://config.example.com/redirect.toml"),
            )

            val fetcherTimeout =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            onResponseCode = { throw SocketTimeoutException("Read timed out") },
                        )
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.Timeout),
                fetcherTimeout.fetch("https://config.example.com/slow.toml"),
            )
        }

    @Test
    fun `fetch enforces 1 MiB size cap on content length and streaming body`() =
        runBlocking {
            val exactLimitBytes = ByteArray(MAX_IMPORT_TOML_BYTES) { 'a'.code.toByte() }
            val exactFetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            body = exactLimitBytes,
                        )
                    },
                )
            val exactResult = exactFetcher.fetch("https://config.example.com/exact.toml")
            assertTrue(exactResult is RemoteTomlFetchResult.Success)
            assertEquals(MAX_IMPORT_TOML_BYTES, (exactResult as RemoteTomlFetchResult.Success).tomlText.length)

            val oversizedHeaderFetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            declaredContentLength = (MAX_IMPORT_TOML_BYTES + 1).toLong(),
                            inputStreamProvider = { throw AssertionError("Should not open body when Content-Length exceeds cap") },
                        )
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.ResponseTooLarge),
                oversizedHeaderFetcher.fetch("https://config.example.com/huge-header.toml"),
            )

            val oversizedBodyBytes = ByteArray(MAX_IMPORT_TOML_BYTES + 1) { 'a'.code.toByte() }
            val oversizedStreamFetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            declaredContentLength = -1L,
                            body = oversizedBodyBytes,
                        )
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.ResponseTooLarge),
                oversizedStreamFetcher.fetch("https://config.example.com/huge-stream.toml"),
            )
        }

    @Test
    fun `fetch maps generic IOException to NetworkError`() =
        runBlocking {
            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url = url,
                            onResponseCode = { throw IOException("Connection reset") },
                        )
                    },
                )

            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.NetworkError),
                fetcher.fetch("https://config.example.com/unreachable.toml"),
            )
        }

    @Test
    fun `fetch rejects empty, whitespace-only, binary, and invalid utf8 payloads`() =
        runBlocking {
            val emptyFetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url -> FakeHttpURLConnection(url, statusCode = 200, body = ByteArray(0)) },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.EmptyResponse),
                emptyFetcher.fetch("https://config.example.com/empty.toml"),
            )

            val blankFetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(url, statusCode = 200, body = "  \n\t ".toByteArray())
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.EmptyResponse),
                blankFetcher.fetch("https://config.example.com/blank.toml"),
            )

            val binaryFetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(url, statusCode = 200, body = byteArrayOf(0x50, 0x4B, 0x00, 0x04))
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.InvalidUtf8OrBinary),
                binaryFetcher.fetch("https://config.example.com/binary.bin"),
            )

            val invalidUtf8Fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
                            url,
                            statusCode = 200,
                            body = byteArrayOf(0xC3.toByte(), 0x28.toByte()),
                        )
                    },
                )
            assertEquals(
                RemoteTomlFetchResult.Failure(RemoteTomlFetchError.InvalidUtf8OrBinary),
                invalidUtf8Fetcher.fetch("https://config.example.com/bad-utf8.toml"),
            )
        }

    @Test
    fun `fetch disconnects and propagates CancellationException when blocked in responseCode`() =
        runBlocking {
            val responseCodeEntered = CountDownLatch(1)
            val responseCodeExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val caughtCancellation = AtomicBoolean(false)
            val resultRef = AtomicReference<RemoteTomlFetchResult?>(null)

            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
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
                            onDisconnect = { disconnected.countDown() },
                        )
                    },
                )

            val job =
                launch(Dispatchers.Default) {
                    try {
                        resultRef.set(fetcher.fetch("https://config.example.com/net.toml"))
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
    fun `fetch disconnects and propagates CancellationException when blocked in body read`() =
        runBlocking {
            val readBlocked = CountDownLatch(1)
            val readExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val caughtCancellation = AtomicBoolean(false)
            val resultRef = AtomicReference<RemoteTomlFetchResult?>(null)

            val fetcher =
                RemoteTomlFetcher(
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        FakeHttpURLConnection(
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
                                            val partial = "network_name = \"mesh\"\n".toByteArray()
                                            partial.copyInto(destination = b, destinationOffset = off)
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
                )

            val job =
                launch(Dispatchers.Default) {
                    try {
                        resultRef.set(fetcher.fetch("https://config.example.com/net.toml"))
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

    private class FakeHttpURLConnection(
        url: URL,
        private val statusCode: Int = 200,
        private val headers: Map<String, String> = emptyMap(),
        private val body: ByteArray = ByteArray(0),
        private val declaredContentLength: Long = body.size.toLong(),
        private val onResponseCode: (() -> Int)? = null,
        private val inputStreamProvider: (() -> InputStream)? = null,
        private val onDisconnect: () -> Unit = {},
    ) : HttpURLConnection(url) {
        var onResponseCodeHook: (() -> Unit)? = null

        override fun connect() {}

        override fun disconnect() {
            onDisconnect()
        }

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int {
            onResponseCodeHook?.invoke()
            return onResponseCode?.invoke() ?: statusCode
        }

        override fun getHeaderField(name: String?): String? {
            if (name == null) return null
            return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        override fun getContentLengthLong(): Long = declaredContentLength

        override fun getInputStream(): InputStream = inputStreamProvider?.invoke() ?: ByteArrayInputStream(body)

        override fun getErrorStream(): InputStream? = null
    }
}
