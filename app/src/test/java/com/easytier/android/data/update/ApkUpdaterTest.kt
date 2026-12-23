package com.easytier.android.data.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ApkUpdaterTest {
    @Rule
    @JvmField
    val tempDir = TemporaryFolder()

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private fun createCachedApkFile(
        version: String,
        content: ByteArray = "fake-apk-bytes".toByteArray(),
    ): File {
        val updatesDir = File(tempDir.root, "updates").apply { mkdirs() }
        return File(updatesDir, "easytier-v$version.apk").apply {
            writeBytes(content)
        }
    }

    private fun waitForCondition(
        timeoutMs: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate()) {
            if (System.nanoTime() >= deadline) {
                throw AssertionError("Condition not met within ${timeoutMs}ms")
            }
            Thread.sleep(10)
        }
    }

    @Test
    fun `repeated cachedApk calls during active download run zero disk probes across 100 ticks`() {
        val probeCount = AtomicInteger(0)
        val isMainThread = AtomicBoolean(true)
        val updater =
            ApkUpdater(
                cacheDirProvider = { tempDir.root },
                scope = testScope,
                apkVerifier = { _, _ -> },
                isMainThreadCheck = { isMainThread.get() },
                ioDispatcher = Dispatchers.IO,
                onDiskProbe = { probeCount.incrementAndGet() },
            )

        val version = "0.2.6"
        val totalBytes = 20_000_000L
        for (tick in 1..100) {
            updater.setStateForTest(
                ApkDownloadState.Downloading(
                    version = version,
                    downloadedBytes = tick * 200_000L,
                    totalBytes = totalBytes,
                ),
            )
            // Alternate main-thread and IO-thread checks to verify both skip disk probes.
            isMainThread.set(tick % 2 == 0)
            assertNull(updater.cachedApk(version, totalBytes))
        }

        // Give any unexpectedly spawned coroutines time to execute.
        Thread.sleep(100)
        assertEquals(0, probeCount.get())
    }

    @Test
    fun `concurrent idle main-thread misses deduplicate to at most one disk probe`() {
        val probeCount = AtomicInteger(0)
        val probeStarted = CountDownLatch(1)
        val allowProbeFinish = CountDownLatch(1)

        val updater =
            ApkUpdater(
                cacheDirProvider = { tempDir.root },
                scope = testScope,
                apkVerifier = { _, _ -> },
                isMainThreadCheck = { true },
                ioDispatcher = Dispatchers.IO,
                onDiskProbe = {
                    probeCount.incrementAndGet()
                    probeStarted.countDown()
                    allowProbeFinish.await(3, TimeUnit.SECONDS)
                },
            )

        // First call launches the single in-flight probe.
        assertNull(updater.cachedApk("0.2.6", 1024L))
        assertTrue(probeStarted.await(3, TimeUnit.SECONDS))

        // 25 more concurrent misses for the same key must be deduplicated.
        repeat(25) {
            assertNull(updater.cachedApk("0.2.6", 1024L))
        }

        allowProbeFinish.countDown()
        Thread.sleep(100)
        assertEquals(1, probeCount.get())
    }

    @Test
    fun `switching release version clears stale probe and probes new version`() {
        val probeCount = AtomicInteger(0)
        val firstProbeStarted = CountDownLatch(1)
        val releaseFirstProbe = CountDownLatch(1)
        val apkV2 = createCachedApkFile("0.3.0", ByteArray(2048) { 7 })

        val updater =
            ApkUpdater(
                cacheDirProvider = { tempDir.root },
                scope = testScope,
                apkVerifier = { _, _ -> },
                isMainThreadCheck = { true },
                ioDispatcher = Dispatchers.IO,
                onDiskProbe = {
                    if (probeCount.incrementAndGet() == 1) {
                        firstProbeStarted.countDown()
                        releaseFirstProbe.await(3, TimeUnit.SECONDS)
                    }
                },
            )

        assertNull(updater.cachedApk("0.2.6", 1024L))
        assertTrue(firstProbeStarted.await(3, TimeUnit.SECONDS))

        // Switch to a different release version while first probe is still running.
        assertNull(updater.cachedApk("0.3.0", apkV2.length()))
        releaseFirstProbe.countDown()

        waitForCondition { updater.cachedApk("0.3.0", apkV2.length()) == apkV2 }
        assertEquals(2, probeCount.get())
    }

    @Test
    fun `cancel clears probe tracking and allows fresh lookup`() {
        val probeCount = AtomicInteger(0)
        val firstProbeStarted = CountDownLatch(1)
        val releaseFirstProbe = CountDownLatch(1)
        val apkFile = createCachedApkFile("0.2.6", ByteArray(1024) { 3 })

        val updater =
            ApkUpdater(
                cacheDirProvider = { tempDir.root },
                scope = testScope,
                apkVerifier = { _, _ -> },
                isMainThreadCheck = { true },
                ioDispatcher = Dispatchers.IO,
                onDiskProbe = {
                    if (probeCount.incrementAndGet() == 1) {
                        firstProbeStarted.countDown()
                        releaseFirstProbe.await(3, TimeUnit.SECONDS)
                    }
                },
            )

        assertNull(updater.cachedApk("0.2.6", apkFile.length()))
        assertTrue(firstProbeStarted.await(3, TimeUnit.SECONDS))

        updater.cancel()
        assertEquals(ApkDownloadState.Idle, updater.state.value)

        // Fresh lookup after cancel should not be blocked by stale probe tracking.
        assertNull(updater.cachedApk("0.2.6", apkFile.length()))
        releaseFirstProbe.countDown()

        waitForCondition { updater.cachedApk("0.2.6", apkFile.length()) == apkFile }
        assertTrue(probeCount.get() >= 2)
    }

    @Test
    fun `cold start cachedApk resolves saved file and reuses in-memory reference`() {
        val probeCount = AtomicInteger(0)
        val apkFile = createCachedApkFile("0.2.6", ByteArray(4096) { 1 })

        val updater =
            ApkUpdater(
                cacheDirProvider = { tempDir.root },
                scope = testScope,
                apkVerifier = { _, _ -> },
                isMainThreadCheck = { false },
                ioDispatcher = Dispatchers.IO,
                onDiskProbe = { probeCount.incrementAndGet() },
            )

        val resolved = updater.cachedApk("0.2.6", apkFile.length())
        assertEquals(apkFile, resolved)
        assertEquals(1, probeCount.get())

        // Subsequent calls hit cachedApkRef without probing disk again.
        assertEquals(apkFile, updater.cachedApk("0.2.6", apkFile.length()))
        assertEquals(1, probeCount.get())

        // Mismatched expectedSize returns null.
        assertNull(updater.cachedApk("0.2.6", apkFile.length() + 1L))
    }

    @Test
    fun `main-thread cold start probe populates cache asynchronously`() {
        val probeCount = AtomicInteger(0)
        val apkFile = createCachedApkFile("0.2.6", ByteArray(512) { 2 })

        val updater =
            ApkUpdater(
                cacheDirProvider = { tempDir.root },
                scope = testScope,
                apkVerifier = { _, _ -> },
                isMainThreadCheck = { true },
                ioDispatcher = Dispatchers.IO,
                onDiskProbe = { probeCount.incrementAndGet() },
            )

        assertNull(updater.cachedApk("0.2.6", apkFile.length()))
        waitForCondition { updater.cachedApk("0.2.6", apkFile.length()) == apkFile }
        assertEquals(1, probeCount.get())
    }

    @Test
    fun `startDownload reuses cached apk on disk and transitions to Ready`() =
        runBlocking {
            val probeCount = AtomicInteger(0)
            val apkBytes = ByteArray(2048) { 9 }
            val apkFile = createCachedApkFile("0.2.6", apkBytes)
            val apkSha256 =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(apkBytes)
                    .joinToString("") { "%02x".format(it) }

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    apkVerifier = { _, _ -> },
                    isMainThreadCheck = { false },
                    ioDispatcher = Dispatchers.IO,
                    onDiskProbe = { probeCount.incrementAndGet() },
                )

            updater.startDownload(
                ReleaseInfo(
                    version = "0.2.6",
                    url = "https://github.com/xihale/easytier-android/releases/tag/v0.2.6",
                    notes = "Test release",
                    apkUrl = "https://github.com/xihale/easytier-android/releases/download/v0.2.6/app.apk",
                    apkSize = apkFile.length(),
                    apkSha256 = apkSha256,
                ),
            )

            val ready =
                withTimeout(3_000L) {
                    updater.state.first { it is ApkDownloadState.Ready } as ApkDownloadState.Ready
                }
            assertEquals("0.2.6", ready.version)
            assertEquals(apkFile, ready.file)

            val probesAfterReady = probeCount.get()
            assertEquals(1, probesAfterReady)

            // Post-completion cachedApk hits in-memory cache with zero additional disk probes.
            val cached = updater.cachedApk("0.2.6", apkFile.length())
            assertNotNull(cached)
            assertEquals(apkFile, cached)
            assertEquals(probesAfterReady, probeCount.get())
        }

    private fun testReleaseInfo(
        version: String = "0.3.0",
        apkUrl: String = "https://github.com/xihale/easytier-android/releases/download/v$version/EasyTierAndroid-$version-arm64-v8a.apk",
        apkSize: Long = 1024L,
        apkSha256: String? = "a".repeat(64),
        apkChecksumUrl: String? = null,
    ) = ReleaseInfo(
        version = version,
        url = "https://github.com/xihale/easytier-android/releases/tag/v$version",
        notes = null,
        apkUrl = apkUrl,
        apkSize = apkSize,
        apkSha256 = apkSha256,
        apkChecksumUrl = apkChecksumUrl,
    )

    private suspend fun awaitFailed(updater: ApkUpdater): ApkDownloadState.Failed =
        withTimeout(3_000L) {
            updater.state.first { it is ApkDownloadState.Failed } as ApkDownloadState.Failed
        }

    @Test
    fun `startDownload emits HttpError on non-2xx response`() =
        runBlocking {
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url -> StubHttpURLConnection(url = url, statusCode = 404) },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo())

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.HttpError(404), failed.error)
        }

    @Test
    fun `startDownload emits NetworkError on IO failure`() =
        runBlocking {
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { _ -> throw IOException("Connection reset by peer") },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo())

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.NetworkError, failed.error)
        }

    @Test
    fun `startDownload emits TooManyRedirects when redirect limit exceeded`() =
        runBlocking {
            val target = "https://objects.githubusercontent.com/github-production-release-asset/1/app.apk"
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        StubHttpURLConnection(
                            url = url,
                            statusCode = 302,
                            headers = mapOf("Location" to target),
                        )
                    },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo())

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.TooManyRedirects, failed.error)
        }

    @Test
    fun `startDownload emits UntrustedUrl on disallowed download host`() =
        runBlocking {
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { _ -> throw AssertionError("Should not open connection") },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo(apkUrl = "http://evil.example.com/app.apk"))

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.UntrustedUrl, failed.error)
        }

    @Test
    fun `startDownload emits ChecksumMissing when neither digest nor checksum URL is provided`() =
        runBlocking {
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { _ -> throw AssertionError("Should not open connection") },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo(apkSha256 = null, apkChecksumUrl = null))

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.ChecksumMissing, failed.error)
        }

    @Test
    fun `startDownload emits ChecksumMissing when checksum file is invalid`() =
        runBlocking {
            val checksumUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/SHA256SUMS"
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        StubHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            body = "not-a-valid-sha256-file".toByteArray(),
                        )
                    },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo(apkSha256 = null, apkChecksumUrl = checksumUrl))

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.ChecksumMissing, failed.error)
        }

    @Test
    fun `startDownload emits ChecksumMismatch when SHA-256 does not match`() =
        runBlocking {
            val payload = "apk-bytes".toByteArray()
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url -> StubHttpURLConnection(url = url, statusCode = 200, body = payload) },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo(apkSize = payload.size.toLong(), apkSha256 = "0".repeat(64)))

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.ChecksumMismatch, failed.error)
        }

    @Test
    fun `startDownload emits EmptyFile when response body is empty`() =
        runBlocking {
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url -> StubHttpURLConnection(url = url, statusCode = 200, body = ByteArray(0)) },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(testReleaseInfo(apkSize = 0L))

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.EmptyFile, failed.error)
        }

    @Test
    fun `startDownload emits SignatureMismatch when apkVerifier throws SecurityException`() =
        runBlocking {
            val payload = "verified-sha-bad-sig".toByteArray()
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url -> StubHttpURLConnection(url = url, statusCode = 200, body = payload) },
                    apkVerifier = { _, _ -> throw SecurityException("APK signing certificate mismatch") },
                )

            updater.startDownload(testReleaseInfo(apkSize = payload.size.toLong(), apkSha256 = sha256Hex(payload)))

            val failed = awaitFailed(updater)
            assertEquals(ApkUpdateError.SignatureMismatch, failed.error)
        }

    @Test
    fun `mapUpdateError falls back to Unknown for unexpected exceptions`() {
        assertEquals(ApkUpdateError.Unknown, mapUpdateError(IllegalStateException("boom")))
    }

    private class StubHttpURLConnection(
        url: URL,
        private val statusCode: Int,
        private val headers: Map<String, String> = emptyMap(),
        private val body: ByteArray = ByteArray(0),
    ) : HttpURLConnection(url) {
        override fun connect() = Unit

        override fun disconnect() = Unit

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int = statusCode

        override fun getHeaderField(name: String?): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        override fun getContentLength(): Int = body.size

        override fun getContentLengthLong(): Long = body.size.toLong()

        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
    }
}
