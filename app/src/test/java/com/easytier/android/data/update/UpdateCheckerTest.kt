package com.easytier.android.data.update

import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.UpdateCheckSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

    @Test
    fun `checkNow saves ETag on UpToDate 200 and sends If-None-Match to resolve 304 with zero bytes read`() =
        runBlocking {
            val store = FakeUpdateCheckSettingsStore()
            val seenIfNoneMatch = mutableListOf<String?>()
            val inputStreamCalls = AtomicInteger(0)
            val requestCount = AtomicInteger(0)
            val releaseJson =
                """
                {
                  "tag_name": "v0.2.0",
                  "html_url": "https://github.com/xihale/easytier-android/releases/tag/v0.2.0",
                  "body": "Current release"
                }
                """.trimIndent()

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        val attempt = requestCount.incrementAndGet()
                        if (attempt == 1) {
                            BlockingHttpURLConnection(
                                url = url,
                                statusCode = 200,
                                responseHeaders = mapOf("ETag" to "W/\"etag-v020\""),
                                onRequestProperty = { name, value ->
                                    if (name.equals("If-None-Match", ignoreCase = true)) {
                                        seenIfNoneMatch.add(value)
                                    }
                                },
                                inputStreamProvider = { ByteArrayInputStream(releaseJson.toByteArray()) },
                            )
                        } else {
                            BlockingHttpURLConnection(
                                url = url,
                                statusCode = HttpURLConnection.HTTP_NOT_MODIFIED,
                                onRequestProperty = { name, value ->
                                    if (name.equals("If-None-Match", ignoreCase = true)) {
                                        seenIfNoneMatch.add(value)
                                    }
                                },
                                inputStreamProvider = {
                                    inputStreamCalls.incrementAndGet()
                                    throw AssertionError("HTTP 304 must not read response body")
                                },
                            )
                        }
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            assertEquals(UpdateCheckResult.UpToDate, checker.checkNow())
            assertEquals("W/\"etag-v020\"", store.current.updateCheckEtag)
            assertEquals("0.2.0", store.current.updateCheckCachedVersion)
            assertTrue(seenIfNoneMatch.isEmpty())

            assertEquals(UpdateCheckResult.UpToDate, checker.checkNow())
            assertEquals(listOf("W/\"etag-v020\""), seenIfNoneMatch)
            assertEquals(0, inputStreamCalls.get())
            assertEquals(2, requestCount.get())
        }

    @Test
    fun `checkNow resolves 304 to Newer from stored pending fields with zero bytes read`() =
        runBlocking {
            val sha256 = "a".repeat(64)
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckEtag = "\"etag-v030\"",
                        updateCheckCachedVersion = "0.3.0",
                        pendingUpdateVersion = "0.3.0",
                        pendingUpdateUrl = "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                        pendingUpdateNotes = "Bug fixes",
                        pendingUpdateApkUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/app-arm64-v8a.apk",
                        pendingUpdateApkSize = 12_345L,
                        pendingUpdateApkSha256 = sha256,
                        pendingUpdateApkChecksumUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/SHA256SUMS",
                    ),
                )
            val capturedHeaders = mutableMapOf<String, String?>()
            val inputStreamCalls = AtomicInteger(0)

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = HttpURLConnection.HTTP_NOT_MODIFIED,
                            onRequestProperty = { name, value -> capturedHeaders[name] = value },
                            inputStreamProvider = {
                                inputStreamCalls.incrementAndGet()
                                throw AssertionError("HTTP 304 must not read response body")
                            },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val result = checker.checkNow()
            assertEquals("\"etag-v030\"", capturedHeaders["If-None-Match"])
            assertEquals(0, inputStreamCalls.get())
            assertTrue(result is UpdateCheckResult.Newer)
            val info = (result as UpdateCheckResult.Newer).info
            assertEquals("0.3.0", info.version)
            assertEquals("https://github.com/xihale/easytier-android/releases/tag/v0.3.0", info.url)
            assertEquals("Bug fixes", info.notes)
            assertEquals(
                "https://github.com/xihale/easytier-android/releases/download/v0.3.0/app-arm64-v8a.apk",
                info.apkUrl,
            )
            assertEquals(12_345L, info.apkSize)
            assertEquals(sha256, info.apkSha256)
            assertEquals(
                "https://github.com/xihale/easytier-android/releases/download/v0.3.0/SHA256SUMS",
                info.apkChecksumUrl,
            )
        }

    @Test
    fun `checkNow resolves 304 to UpToDate after app upgrades past cached version`() =
        runBlocking {
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckEtag = "\"etag-v030\"",
                        updateCheckCachedVersion = "0.3.0",
                    ),
                )
            val capturedHeaders = mutableMapOf<String, String?>()
            val inputStreamCalls = AtomicInteger(0)

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = HttpURLConnection.HTTP_NOT_MODIFIED,
                            onRequestProperty = { name, value -> capturedHeaders[name] = value },
                            inputStreamProvider = {
                                inputStreamCalls.incrementAndGet()
                                throw AssertionError("HTTP 304 must not read response body")
                            },
                        )
                    },
                    currentVersionProvider = { "0.3.0" },
                )

            assertEquals(UpdateCheckResult.UpToDate, checker.checkNow())
            assertEquals("\"etag-v030\"", capturedHeaders["If-None-Match"])
            assertEquals(0, inputStreamCalls.get())
        }

    @Test
    fun `checkNow updates stored ETag and cached version when 200 returns a newer release`() =
        runBlocking {
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckEtag = "\"etag-v020\"",
                        updateCheckCachedVersion = "0.2.0",
                    ),
                )
            val capturedHeaders = mutableMapOf<String, String?>()
            val newReleaseJson =
                """
                {
                  "tag_name": "v0.4.0",
                  "html_url": "https://github.com/xihale/easytier-android/releases/tag/v0.4.0",
                  "body": "Major update"
                }
                """.trimIndent()

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            responseHeaders = mapOf("ETag" to "\"etag-v040\""),
                            onRequestProperty = { name, value -> capturedHeaders[name] = value },
                            inputStreamProvider = { ByteArrayInputStream(newReleaseJson.toByteArray()) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val result = checker.checkNow()
            assertEquals("\"etag-v020\"", capturedHeaders["If-None-Match"])
            assertTrue(result is UpdateCheckResult.Newer)
            assertEquals("0.4.0", (result as UpdateCheckResult.Newer).info.version)
            assertEquals("\"etag-v040\"", store.current.updateCheckEtag)
            assertEquals("0.4.0", store.current.updateCheckCachedVersion)
        }

    @Test
    fun `checkNow does not save ETag when 200 returns invalid JSON or invalid release URL`() =
        runBlocking {
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckEtag = "\"etag-existing\"",
                        updateCheckCachedVersion = "0.2.0",
                    ),
                )
            val invalidJsonChecker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            responseHeaders = mapOf("ETag" to "\"etag-bad-json\""),
                            inputStreamProvider = { ByteArrayInputStream("{not valid json".toByteArray()) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            assertEquals(UpdateCheckResult.Error, invalidJsonChecker.checkNow())
            assertEquals("\"etag-existing\"", store.current.updateCheckEtag)
            assertEquals("0.2.0", store.current.updateCheckCachedVersion)

            val invalidUrlJson =
                """
                {
                  "tag_name": "v0.3.0",
                  "html_url": "https://evil.example/xihale/easytier-android/releases/tag/v0.3.0",
                  "body": "Untrusted URL"
                }
                """.trimIndent()
            val invalidUrlChecker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            responseHeaders = mapOf("ETag" to "\"etag-bad-url\""),
                            inputStreamProvider = { ByteArrayInputStream(invalidUrlJson.toByteArray()) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            assertEquals(UpdateCheckResult.Error, invalidUrlChecker.checkNow())
            assertEquals("\"etag-existing\"", store.current.updateCheckEtag)
            assertEquals("0.2.0", store.current.updateCheckCachedVersion)
        }

    @Test
    fun `checkNow skips If-None-Match when cached version is newer but pending fields are cleared`() =
        runBlocking {
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckEtag = "\"etag-v030\"",
                        updateCheckCachedVersion = "0.3.0",
                    ),
                )
            val sawIfNoneMatch = AtomicBoolean(false)
            val releaseJson =
                """
                {
                  "tag_name": "v0.3.0",
                  "html_url": "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                  "body": "Fresh notes"
                }
                """.trimIndent()

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            responseHeaders = mapOf("ETag" to "\"etag-v030-refreshed\""),
                            onRequestProperty = { name, _ ->
                                if (name.equals("If-None-Match", ignoreCase = true)) {
                                    sawIfNoneMatch.set(true)
                                }
                            },
                            inputStreamProvider = { ByteArrayInputStream(releaseJson.toByteArray()) },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val result = checker.checkNow()
            assertFalse(sawIfNoneMatch.get())
            assertTrue(result is UpdateCheckResult.Newer)
            assertEquals("0.3.0", (result as UpdateCheckResult.Newer).info.version)
            assertEquals("\"etag-v030-refreshed\"", store.current.updateCheckEtag)
            assertEquals("0.3.0", store.current.updateCheckCachedVersion)
        }

    @Test
    fun `checkNow falls back to one unconditional GET when HTTP 304 lacks valid cached metadata`() =
        runBlocking {
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckEtag = "\"etag-v030\"",
                        updateCheckCachedVersion = "0.3.0",
                        pendingUpdateVersion = "0.3.0",
                        pendingUpdateUrl = "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                    ),
                )
            val seenIfNoneMatch = mutableListOf<String?>()
            val requestCount = AtomicInteger(0)
            val releaseJson =
                """
                {
                  "tag_name": "v0.3.0",
                  "html_url": "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                  "body": "Recovered via fallback GET"
                }
                """.trimIndent()

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        val attempt = requestCount.incrementAndGet()
                        var recordedIfNoneMatch: String? = null
                        if (attempt == 1) {
                            BlockingHttpURLConnection(
                                url = url,
                                onRequestProperty = { name, value ->
                                    if (name.equals("If-None-Match", ignoreCase = true)) {
                                        recordedIfNoneMatch = value
                                    }
                                },
                                onResponseCode = {
                                    seenIfNoneMatch.add(recordedIfNoneMatch)
                                    // Simulate pending fields being cleared while the conditional GET is in flight.
                                    store.clearPendingUpdateSync()
                                    HttpURLConnection.HTTP_NOT_MODIFIED
                                },
                            )
                        } else {
                            BlockingHttpURLConnection(
                                url = url,
                                statusCode = 200,
                                responseHeaders = mapOf("ETag" to "\"etag-v030-new\""),
                                onRequestProperty = { name, value ->
                                    if (name.equals("If-None-Match", ignoreCase = true)) {
                                        recordedIfNoneMatch = value
                                    }
                                },
                                onResponseCode = {
                                    seenIfNoneMatch.add(recordedIfNoneMatch)
                                    200
                                },
                                inputStreamProvider = { ByteArrayInputStream(releaseJson.toByteArray()) },
                            )
                        }
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            val result = checker.checkNow()
            assertEquals(2, requestCount.get())
            assertEquals(listOf("\"etag-v030\"", null), seenIfNoneMatch)
            assertTrue(result is UpdateCheckResult.Newer)
            assertEquals("Recovered via fallback GET", (result as UpdateCheckResult.Newer).info.notes)
            assertEquals("\"etag-v030-new\"", store.current.updateCheckEtag)
            assertEquals("0.3.0", store.current.updateCheckCachedVersion)
        }

    @Test
    fun `maybeAutoCheck reuses ETag cache on HTTP 304 without reading response body`() =
        runBlocking {
            val store =
                FakeUpdateCheckSettingsStore(
                    AppSettings(
                        updateCheckInterval = UpdateChecker.Interval.STARTUP,
                        updateCheckEtag = "\"etag-v020\"",
                        updateCheckCachedVersion = "0.2.0",
                    ),
                )
            val inputStreamCalls = AtomicInteger(0)
            val capturedIfNoneMatch = AtomicReference<String?>(null)

            val checker =
                UpdateChecker(
                    settingsRepository = store,
                    ioDispatcher = Dispatchers.IO,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = HttpURLConnection.HTTP_NOT_MODIFIED,
                            onRequestProperty = { name, value ->
                                if (name.equals("If-None-Match", ignoreCase = true)) {
                                    capturedIfNoneMatch.set(value)
                                }
                            },
                            inputStreamProvider = {
                                inputStreamCalls.incrementAndGet()
                                throw AssertionError("HTTP 304 must not read response body")
                            },
                        )
                    },
                    currentVersionProvider = { "0.2.0" },
                )

            checker.maybeAutoCheck()
            assertEquals("\"etag-v020\"", capturedIfNoneMatch.get())
            assertEquals(0, inputStreamCalls.get())
            assertTrue(store.current.lastUpdateCheckAt > 0L)
            assertEquals("", store.current.pendingUpdateVersion)
        }

    private class FakeUpdateCheckSettingsStore(
        initial: AppSettings = AppSettings(),
    ) : UpdateCheckSettingsStore {
        private val state = MutableStateFlow(initial)

        val current: AppSettings
            get() = state.value

        override val settings: Flow<AppSettings> = state

        fun clearPendingUpdateSync() {
            state.value =
                state.value.copy(
                    pendingUpdateVersion = "",
                    pendingUpdateUrl = "",
                    pendingUpdateNotes = "",
                    pendingUpdateApkUrl = "",
                    pendingUpdateApkSize = 0L,
                    pendingUpdateApkSha256 = "",
                    pendingUpdateApkChecksumUrl = "",
                )
        }

        override suspend fun clearPendingUpdate() {
            clearPendingUpdateSync()
        }

        override suspend fun recordUpdateCheck(
            checkedAt: Long,
            pendingUpdate: ReleaseInfo?,
            clearPending: Boolean,
        ) {
            state.value =
                when {
                    pendingUpdate != null -> {
                        state.value.copy(
                            lastUpdateCheckAt = checkedAt,
                            pendingUpdateVersion = pendingUpdate.version,
                            pendingUpdateUrl = pendingUpdate.url,
                            pendingUpdateNotes = pendingUpdate.notes ?: "",
                            pendingUpdateApkUrl = pendingUpdate.apkUrl ?: "",
                            pendingUpdateApkSize = pendingUpdate.apkSize,
                            pendingUpdateApkSha256 = pendingUpdate.apkSha256 ?: "",
                            pendingUpdateApkChecksumUrl = pendingUpdate.apkChecksumUrl ?: "",
                        )
                    }

                    clearPending -> {
                        state.value.copy(
                            lastUpdateCheckAt = checkedAt,
                            pendingUpdateVersion = "",
                            pendingUpdateUrl = "",
                            pendingUpdateNotes = "",
                            pendingUpdateApkUrl = "",
                            pendingUpdateApkSize = 0L,
                            pendingUpdateApkSha256 = "",
                            pendingUpdateApkChecksumUrl = "",
                        )
                    }

                    else -> {
                        state.value.copy(lastUpdateCheckAt = checkedAt)
                    }
                }
        }

        override suspend fun saveUpdateCheckEtagCache(
            etag: String,
            cachedVersion: String,
        ) {
            state.value =
                state.value.copy(
                    updateCheckEtag = etag.trim(),
                    updateCheckCachedVersion = cachedVersion.trim(),
                )
        }

        override suspend fun clearUpdateCheckEtagCache() {
            state.value =
                state.value.copy(
                    updateCheckEtag = "",
                    updateCheckCachedVersion = "",
                )
        }
    }

    private class BlockingHttpURLConnection(
        url: URL,
        private val statusCode: Int = 200,
        private val responseHeaders: Map<String, String> = emptyMap(),
        private val onRequestProperty: ((String, String?) -> Unit)? = null,
        private val onResponseCode: (() -> Int)? = null,
        private val inputStreamProvider: (() -> InputStream)? = null,
        private val onDisconnect: () -> Unit = {},
    ) : HttpURLConnection(url) {
        override fun connect() = Unit

        override fun disconnect() {
            onDisconnect()
        }

        override fun usingProxy(): Boolean = false

        override fun setRequestProperty(
            key: String?,
            value: String?,
        ) {
            super.setRequestProperty(key, value)
            if (key != null) {
                onRequestProperty?.invoke(key, value)
            }
        }

        override fun getHeaderField(name: String?): String? {
            if (name == null) return null
            return responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        override fun getResponseCode(): Int = onResponseCode?.invoke() ?: statusCode

        override fun getInputStream(): InputStream = inputStreamProvider?.invoke() ?: ByteArrayInputStream(ByteArray(0))
    }
}
