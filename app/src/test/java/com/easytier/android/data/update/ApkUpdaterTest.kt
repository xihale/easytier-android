package com.easytier.android.data.update

import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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
    fun `rapid main-thread polling across probe completion never triggers duplicate disk probe`() {
        val apkFile = createCachedApkFile("0.2.6", ByteArray(512) { 4 })

        repeat(50) { iteration ->
            val probeCount = AtomicInteger(0)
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
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (updater.cachedApk("0.2.6", apkFile.length()) != apkFile) {
                if (System.nanoTime() >= deadline) {
                    throw AssertionError("Probe did not populate cache on iteration $iteration")
                }
                Thread.yield()
            }
            assertEquals("Unexpected duplicate probe on iteration $iteration", 1, probeCount.get())
        }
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
    fun `startDownload enforces MAX_CHECKSUM_BYTES streaming cap on checksum download`() =
        runBlocking {
            val maxChecksumBytes = 16 * 1024
            val checksumUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/SHA256SUMS"
            val apkUrl =
                "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk"
            val apkPayload = "exact-checksum-limit-apk-payload".toByteArray()
            val expectedSha = sha256Hex(apkPayload)

            val checksumEntry = "$expectedSha  EasyTierAndroid-0.3.0-arm64-v8a.apk\n"
            val exactChecksumBytes =
                (checksumEntry + " ".repeat(maxChecksumBytes - checksumEntry.toByteArray().size))
                    .toByteArray(Charsets.UTF_8)
            assertEquals(maxChecksumBytes, exactChecksumBytes.size)

            val exactUpdater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        when (url.toString()) {
                            checksumUrl -> StubHttpURLConnection(url = url, statusCode = 200, body = exactChecksumBytes)
                            apkUrl -> StubHttpURLConnection(url = url, statusCode = 200, body = apkPayload)
                            else -> throw AssertionError("Unexpected URL: $url")
                        }
                    },
                    apkVerifier = { _, _ -> },
                )

            exactUpdater.startDownload(
                testReleaseInfo(
                    apkUrl = apkUrl,
                    apkSize = apkPayload.size.toLong(),
                    apkSha256 = null,
                    apkChecksumUrl = checksumUrl,
                ),
            )
            val ready =
                withTimeout(3_000L) {
                    exactUpdater.state.first { it is ApkDownloadState.Ready } as ApkDownloadState.Ready
                }
            assertTrue(ready.file.isFile)

            val apkRequested = AtomicBoolean(false)
            val oversizedChecksumBytes = ByteArray(maxChecksumBytes + 1) { 'a'.code.toByte() }
            val oversizedUpdater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        when (url.toString()) {
                            checksumUrl -> {
                                StubHttpURLConnection(url = url, statusCode = 200, body = oversizedChecksumBytes)
                            }

                            else -> {
                                apkRequested.set(true)
                                throw AssertionError("Should not download APK when checksum exceeds limit: $url")
                            }
                        }
                    },
                    apkVerifier = { _, _ -> },
                )

            oversizedUpdater.startDownload(
                testReleaseInfo(
                    version = "0.3.1",
                    apkUrl = apkUrl,
                    apkSize = apkPayload.size.toLong(),
                    apkSha256 = null,
                    apkChecksumUrl = checksumUrl,
                ),
            )

            val failed = awaitFailed(oversizedUpdater)
            assertEquals(ApkUpdateError.ChecksumMissing, failed.error)
            assertFalse(apkRequested.get())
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

    @Test
    fun `canInstallPackagesAsync runs permission check on ioDispatcher`() =
        runBlocking {
            val ioDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-io") }.asCoroutineDispatcher()
            try {
                val threadNames = Collections.synchronizedList(mutableListOf<String>())
                val allowed =
                    ApkUpdater.canInstallPackagesAsync(ioDispatcher = ioDispatcher) {
                        threadNames += Thread.currentThread().name.substringBefore(" @coroutine#")
                        true
                    }
                val denied =
                    ApkUpdater.canInstallPackagesAsync(ioDispatcher = ioDispatcher) {
                        threadNames += Thread.currentThread().name.substringBefore(" @coroutine#")
                        false
                    }
                assertTrue(allowed)
                assertFalse(denied)
                assertEquals(listOf("apk-install-io", "apk-install-io"), threadNames)
            } finally {
                ioDispatcher.close()
            }
        }

    @Test
    fun `installApkAsync runs verification and intent prep on ioDispatcher and starts activity on mainDispatcher`() =
        runBlocking {
            val ioDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-io") }.asCoroutineDispatcher()
            val mainDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-main") }.asCoroutineDispatcher()
            try {
                val apkFile = createCachedApkFile("0.3.1")
                val expectedIntent = Intent()
                val events = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
                val launchedIntent = AtomicReference<Intent?>(null)

                val result =
                    ApkUpdater.installApkAsync(
                        file = apkFile,
                        ioDispatcher = ioDispatcher,
                        mainDispatcher = mainDispatcher,
                        verifyApk = { target ->
                            assertEquals(apkFile, target)
                            events += "verify" to Thread.currentThread().name.substringBefore(" @coroutine#")
                        },
                        prepareIntent = { target ->
                            assertEquals(apkFile, target)
                            events += "prepare" to Thread.currentThread().name.substringBefore(" @coroutine#")
                            expectedIntent
                        },
                        startActivity = { intent ->
                            events += "startActivity" to Thread.currentThread().name.substringBefore(" @coroutine#")
                            launchedIntent.set(intent)
                        },
                    )

                assertTrue(result.isSuccess)
                assertSame(expectedIntent, launchedIntent.get())
                assertEquals(
                    listOf(
                        "verify" to "apk-install-io",
                        "prepare" to "apk-install-io",
                        "startActivity" to "apk-install-main",
                    ),
                    events,
                )
            } finally {
                ioDispatcher.close()
                mainDispatcher.close()
            }
        }

    @Test
    fun `installApkAsync returns failure without calling startActivity when verification fails`() =
        runBlocking {
            val ioDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-io") }.asCoroutineDispatcher()
            val mainDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-main") }.asCoroutineDispatcher()
            try {
                val apkFile = createCachedApkFile("0.3.1")
                val prepareCalled = AtomicBoolean(false)
                val startCalled = AtomicBoolean(false)

                val result =
                    ApkUpdater.installApkAsync(
                        file = apkFile,
                        ioDispatcher = ioDispatcher,
                        mainDispatcher = mainDispatcher,
                        verifyApk = { throw SecurityException("APK signing certificate mismatch") },
                        prepareIntent = {
                            prepareCalled.set(true)
                            Intent()
                        },
                        startActivity = { startCalled.set(true) },
                    )

                assertTrue(result.isFailure)
                assertTrue(result.exceptionOrNull() is SecurityException)
                assertFalse(prepareCalled.get())
                assertFalse(startCalled.get())
            } finally {
                ioDispatcher.close()
                mainDispatcher.close()
            }
        }

    @Test
    fun `installApkAsync propagates CancellationException without calling startActivity`() =
        runBlocking {
            val ioDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-io") }.asCoroutineDispatcher()
            val mainDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-main") }.asCoroutineDispatcher()
            try {
                val apkFile = createCachedApkFile("0.3.1")
                val verifyStarted = CountDownLatch(1)
                val allowVerifyFinish = CountDownLatch(1)
                val prepareCalled = AtomicBoolean(false)
                val startCalled = AtomicBoolean(false)
                val caughtCancellation = AtomicBoolean(false)
                val returnedResult = AtomicReference<Result<Unit>?>(null)

                val job =
                    launch(mainDispatcher) {
                        try {
                            returnedResult.set(
                                ApkUpdater.installApkAsync(
                                    file = apkFile,
                                    ioDispatcher = ioDispatcher,
                                    mainDispatcher = mainDispatcher,
                                    verifyApk = {
                                        verifyStarted.countDown()
                                        allowVerifyFinish.await(3, TimeUnit.SECONDS)
                                    },
                                    prepareIntent = {
                                        prepareCalled.set(true)
                                        Intent()
                                    },
                                    startActivity = { startCalled.set(true) },
                                ),
                            )
                        } catch (e: CancellationException) {
                            caughtCancellation.set(true)
                            throw e
                        }
                    }

                assertTrue(verifyStarted.await(3, TimeUnit.SECONDS))
                job.cancel()
                allowVerifyFinish.countDown()
                job.join()

                assertTrue(job.isCancelled)
                assertTrue(caughtCancellation.get())
                assertNull(returnedResult.get())
                assertFalse(prepareCalled.get())
                assertFalse(startCalled.get())
            } finally {
                ioDispatcher.close()
                mainDispatcher.close()
            }
        }

    @Test
    fun `installApkAsync keeps main thread non-blocking compared to synchronous verification`() =
        runBlocking {
            val ioDispatcher = Executors.newSingleThreadExecutor { Thread(it, "apk-install-io") }.asCoroutineDispatcher()
            val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "apk-install-main") }
            val mainDispatcher = mainExecutor.asCoroutineDispatcher()
            try {
                val apkFile = createCachedApkFile("0.3.1")
                val simulatedVerifyMs = 80L

                // Baseline: synchronous verification on the main thread blocks the main thread for >= simulatedVerifyMs.
                val syncBlockMs =
                    mainExecutor
                        .submit<Long> {
                            val start = System.nanoTime()
                            Thread.sleep(simulatedVerifyMs)
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                        }.get(3, TimeUnit.SECONDS)

                // Async: launching installApkAsync from the main thread yields immediately while verifyApk runs on IO.
                val verifyStarted = CountDownLatch(1)
                val allowVerifyFinish = CountDownLatch(1)
                val mainUiTickWhileVerifying = CountDownLatch(1)
                val launchScope = CoroutineScope(SupervisorJob() + mainDispatcher)
                try {
                    val asyncDispatchMs =
                        mainExecutor
                            .submit<Long> {
                                val start = System.nanoTime()
                                launchScope.launch {
                                    ApkUpdater.installApkAsync(
                                        file = apkFile,
                                        ioDispatcher = ioDispatcher,
                                        mainDispatcher = mainDispatcher,
                                        verifyApk = {
                                            verifyStarted.countDown()
                                            allowVerifyFinish.await(3, TimeUnit.SECONDS)
                                        },
                                        prepareIntent = { Intent() },
                                        startActivity = {},
                                    )
                                }
                                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                            }.get(3, TimeUnit.SECONDS)

                    assertTrue(verifyStarted.await(3, TimeUnit.SECONDS))
                    // Main thread remains responsive and processes another task while IO verification is blocked.
                    mainExecutor.execute { mainUiTickWhileVerifying.countDown() }
                    assertTrue(mainUiTickWhileVerifying.await(1, TimeUnit.SECONDS))
                    assertTrue(
                        "Expected async main-thread dispatch (${asyncDispatchMs}ms) to be faster than sync (${syncBlockMs}ms)",
                        asyncDispatchMs < syncBlockMs,
                    )
                    allowVerifyFinish.countDown()
                } finally {
                    launchScope.cancel()
                }
            } finally {
                ioDispatcher.close()
                mainDispatcher.close()
            }
        }

    @Test
    fun `cancel during blocked responseCode disconnects connection promptly without emitting Failed`() =
        runBlocking {
            val responseCodeEntered = CountDownLatch(1)
            val responseCodeExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val disconnectCalls = AtomicInteger(0)
            val observedStates = Collections.synchronizedList(mutableListOf<ApkDownloadState>())

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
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
                    apkVerifier = { _, _ -> },
                )

            val collectorJob =
                launch(Dispatchers.Default) {
                    updater.state.collect { observedStates += it }
                }
            try {
                updater.startDownload(testReleaseInfo())
                assertTrue(responseCodeEntered.await(3, TimeUnit.SECONDS))

                updater.cancel()

                assertTrue(disconnected.await(2, TimeUnit.SECONDS))
                assertTrue(responseCodeExited.await(2, TimeUnit.SECONDS))
                waitForCondition { updater.state.value == ApkDownloadState.Idle }
                // Give any stray state emissions a moment to settle.
                Thread.sleep(50)
                assertEquals(ApkDownloadState.Idle, updater.state.value)
                assertTrue(
                    "Expected no Failed state on cancellation, observed=$observedStates",
                    observedStates.none { it is ApkDownloadState.Failed },
                )
            } finally {
                collectorJob.cancel()
            }
        }

    @Test
    fun `cancel during blocked body read disconnects connection promptly and cleans part file`() =
        runBlocking {
            val readBlocked = CountDownLatch(1)
            val readExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val observedStates = Collections.synchronizedList(mutableListOf<ApkDownloadState>())

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            contentLengthValue = 1024L,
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
                                            val chunk = "partial-apk".toByteArray()
                                            chunk.copyInto(destination = b, destinationOffset = off)
                                            return chunk.size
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
                    apkVerifier = { _, _ -> },
                )

            val collectorJob =
                launch(Dispatchers.Default) {
                    updater.state.collect { observedStates += it }
                }
            try {
                updater.startDownload(testReleaseInfo(version = "0.4.0"))
                assertTrue(readBlocked.await(3, TimeUnit.SECONDS))

                val partFile = File(File(tempDir.root, "updates"), "easytier-v0.4.0.apk.part")
                assertTrue("Expected .part file to exist while downloading", partFile.isFile)

                updater.cancel()

                assertTrue(disconnected.await(2, TimeUnit.SECONDS))
                assertTrue(readExited.await(2, TimeUnit.SECONDS))
                waitForCondition { !partFile.exists() }
                assertEquals(ApkDownloadState.Idle, updater.state.value)
                assertTrue(
                    "Expected no Failed state on cancellation, observed=$observedStates",
                    observedStates.none { it is ApkDownloadState.Failed },
                )
            } finally {
                collectorJob.cancel()
            }
        }

    @Test
    fun `cancel during blocked checksum download disconnects connection promptly without emitting Failed`() =
        runBlocking {
            val readBlocked = CountDownLatch(1)
            val readExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val checksumUrl = "https://github.com/xihale/easytier-android/releases/download/v0.4.1/SHA256SUMS"

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            inputStreamProvider = {
                                object : InputStream() {
                                    override fun read(): Int = throw UnsupportedOperationException()

                                    override fun read(
                                        b: ByteArray,
                                        off: Int,
                                        len: Int,
                                    ): Int {
                                        readBlocked.countDown()
                                        try {
                                            if (!disconnected.await(5, TimeUnit.SECONDS)) {
                                                throw AssertionError("disconnect() was not called on cancellation")
                                            }
                                            throw IOException("Checksum stream closed")
                                        } finally {
                                            readExited.countDown()
                                        }
                                    }
                                }
                            },
                            onDisconnect = { disconnected.countDown() },
                        )
                    },
                    apkVerifier = { _, _ -> },
                )

            updater.startDownload(
                testReleaseInfo(
                    version = "0.4.1",
                    apkSha256 = null,
                    apkChecksumUrl = checksumUrl,
                ),
            )
            assertTrue(readBlocked.await(3, TimeUnit.SECONDS))

            updater.cancel()

            assertTrue(disconnected.await(2, TimeUnit.SECONDS))
            assertTrue(readExited.await(2, TimeUnit.SECONDS))
            Thread.sleep(50)
            assertEquals(ApkDownloadState.Idle, updater.state.value)
        }

    @Test
    fun `cancel followed immediately by startDownload serializes cleanup and preserves retry part file`() =
        runBlocking {
            val payload = "retry-valid-apk-payload".toByteArray()
            val payloadSha256 = sha256Hex(payload)
            val attempt = AtomicInteger(0)
            val firstReadBlocked = CountDownLatch(1)
            val firstDisconnected = CountDownLatch(1)
            val retryPartExistedDuringDownload = AtomicBoolean(false)

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        val currentAttempt = attempt.incrementAndGet()
                        if (currentAttempt == 1) {
                            BlockingHttpURLConnection(
                                url = url,
                                statusCode = 200,
                                contentLengthValue = payload.size.toLong(),
                                inputStreamProvider = {
                                    object : InputStream() {
                                        private var sentFirst = false

                                        override fun read(): Int = throw UnsupportedOperationException()

                                        override fun read(
                                            b: ByteArray,
                                            off: Int,
                                            len: Int,
                                        ): Int {
                                            if (!sentFirst) {
                                                sentFirst = true
                                                b[off] = 1
                                                return 1
                                            }
                                            firstReadBlocked.countDown()
                                            if (!firstDisconnected.await(5, TimeUnit.SECONDS)) {
                                                throw AssertionError("First download was not disconnected")
                                            }
                                            // Simulate slow unwind before throwing so an unserialized cleanup would race.
                                            Thread.sleep(50)
                                            throw IOException("First download disconnected")
                                        }
                                    }
                                },
                                onDisconnect = { firstDisconnected.countDown() },
                            )
                        } else {
                            BlockingHttpURLConnection(
                                url = url,
                                statusCode = 200,
                                contentLengthValue = payload.size.toLong(),
                                inputStreamProvider = {
                                    object : InputStream() {
                                        private var offset = 0

                                        override fun read(): Int = throw UnsupportedOperationException()

                                        override fun read(
                                            b: ByteArray,
                                            off: Int,
                                            len: Int,
                                        ): Int {
                                            if (offset >= payload.size) {
                                                val partFile =
                                                    File(File(tempDir.root, "updates"), "easytier-v0.4.2.apk.part")
                                                retryPartExistedDuringDownload.set(partFile.isFile)
                                                return -1
                                            }
                                            val chunk = minOf(8, payload.size - offset, len)
                                            payload.copyInto(
                                                destination = b,
                                                destinationOffset = off,
                                                startIndex = offset,
                                                endIndex = offset + chunk,
                                            )
                                            offset += chunk
                                            Thread.sleep(20)
                                            return chunk
                                        }
                                    }
                                },
                            )
                        }
                    },
                    apkVerifier = { _, _ -> },
                )

            val info =
                testReleaseInfo(
                    version = "0.4.2",
                    apkSize = payload.size.toLong(),
                    apkSha256 = payloadSha256,
                )

            updater.startDownload(info)
            assertTrue(firstReadBlocked.await(3, TimeUnit.SECONDS))

            // Immediately cancel and retry the same version.
            updater.cancel()
            updater.startDownload(info)

            val ready =
                withTimeout(5_000L) {
                    updater.state.first { it is ApkDownloadState.Ready } as ApkDownloadState.Ready
                }
            assertTrue(firstDisconnected.await(2, TimeUnit.SECONDS))
            assertTrue("Expected retry .part file to remain intact", retryPartExistedDuringDownload.get())
            assertEquals("0.4.2", ready.version)
            assertTrue(ready.file.isFile)
            assertEquals(payload.decodeToString(), ready.file.readBytes().decodeToString())
        }

    @Test
    fun `downloadWithRedirects with 1-4 KiB chunks writes byte-identical output and gates clock checks`() =
        runBlocking {
            val payload = ByteArray(200 * 1024 + 777) { (it * 31 + 7).toByte() }
            val expectedSha = sha256Hex(payload)
            val chunkSizes = intArrayOf(1024, 2048, 3072, 4096)
            val readCalls = AtomicInteger(0)
            val writeCalls = AtomicInteger(0)
            val clockCalls = AtomicInteger(0)
            // Start from a negative monotonic timestamp to verify System.nanoTime() sign safety.
            val fakeClockMs = AtomicLong(-5_000L)
            val progressEvents = mutableListOf<Pair<Long, Long>>()

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { targetUrl ->
                        BlockingHttpURLConnection(
                            url = targetUrl,
                            statusCode = 200,
                            contentLengthValue = payload.size.toLong(),
                            inputStreamProvider = {
                                ChunkedInputStream(payload, chunkSizes, readCalls)
                            },
                        )
                    },
                    apkVerifier = { _, _ -> },
                    outputStreamFactory = { file ->
                        CountingOutputStream(FileOutputStream(file), writeCalls)
                    },
                    monotonicMillisProvider = {
                        clockCalls.incrementAndGet()
                        fakeClockMs.addAndGet(50L)
                    },
                )

            val dest = File(tempDir.root, "chunked.apk.part")
            val actualSha =
                updater.downloadWithRedirects(
                    urlString = "https://github.com/xihale/easytier-android/releases/download/v0.5.0/app.apk",
                    dest = dest,
                    fallbackTotal = payload.size.toLong(),
                ) { downloaded, total ->
                    progressEvents += downloaded to total
                }

            assertEquals(expectedSha, actualSha)
            assertArrayEquals(payload, dest.readBytes())
            assertTrue("Expected many small reads, got ${readCalls.get()}", readCalls.get() >= 80)
            assertTrue(
                "Expected buffered writes to coalesce into ~64 KiB chunks, writes=${writeCalls.get()} reads=${readCalls.get()}",
                writeCalls.get() <= 5,
            )
            assertTrue(
                "Expected 16 KiB gating to skip redundant clock lookups, clockCalls=${clockCalls.get()} reads=${readCalls.get()}",
                clockCalls.get() <= (payload.size / (16 * 1024)) + 2,
            )
            assertTrue("Expected intermediate + final progress callbacks, got $progressEvents", progressEvents.size >= 2)
            assertEquals(payload.size.toLong() to payload.size.toLong(), progressEvents.last())
            for (i in 1 until progressEvents.size) {
                assertTrue(
                    "Progress must be monotonic: $progressEvents",
                    progressEvents[i].first >= progressEvents[i - 1].first,
                )
            }
        }

    @Test
    fun `cancel during 1-4 KiB chunked download closes buffered stream and cleans part file`() =
        runBlocking {
            val readBlocked = CountDownLatch(1)
            val readExited = CountDownLatch(1)
            val disconnected = CountDownLatch(1)
            val streamClosed = AtomicBoolean(false)
            val writeCalls = AtomicInteger(0)
            val observedStates = Collections.synchronizedList(mutableListOf<ApkDownloadState>())

            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { url ->
                        BlockingHttpURLConnection(
                            url = url,
                            statusCode = 200,
                            contentLengthValue = 128 * 1024L,
                            inputStreamProvider = {
                                object : InputStream() {
                                    private var chunksSent = 0
                                    private val chunkSizes = intArrayOf(1024, 2048, 3072, 4096)

                                    override fun read(): Int = throw UnsupportedOperationException()

                                    override fun read(
                                        b: ByteArray,
                                        off: Int,
                                        len: Int,
                                    ): Int {
                                        if (chunksSent < 6) {
                                            val size = minOf(chunkSizes[chunksSent % chunkSizes.size], len)
                                            for (i in 0 until size) {
                                                b[off + i] = (chunksSent + i).toByte()
                                            }
                                            chunksSent++
                                            return size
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
                    apkVerifier = { _, _ -> },
                    outputStreamFactory = { file ->
                        CountingOutputStream(FileOutputStream(file), writeCalls, streamClosed)
                    },
                )

            val collectorJob =
                launch(Dispatchers.Default) {
                    updater.state.collect { observedStates += it }
                }
            try {
                updater.startDownload(testReleaseInfo(version = "0.5.1", apkSize = 128 * 1024L))
                assertTrue(readBlocked.await(3, TimeUnit.SECONDS))

                val partFile = File(File(tempDir.root, "updates"), "easytier-v0.5.1.apk.part")
                assertTrue("Expected .part file to exist while downloading", partFile.isFile)
                // Less than 64 KiB written so far; bytes should still be buffered in memory.
                assertEquals(0, writeCalls.get())

                updater.cancel()

                assertTrue(disconnected.await(2, TimeUnit.SECONDS))
                assertTrue(readExited.await(2, TimeUnit.SECONDS))
                waitForCondition { streamClosed.get() && !partFile.exists() }
                assertEquals(ApkDownloadState.Idle, updater.state.value)
                assertTrue(
                    "Expected no Failed state on cancellation, observed=$observedStates",
                    observedStates.none { it is ApkDownloadState.Failed },
                )
            } finally {
                collectorJob.cancel()
            }
        }

    @Test
    fun `benchmark multi-megabyte chunked download coalesces writes and reduces clock checks`() =
        runBlocking {
            val payloadSize = 8 * 1024 * 1024 // 8 MiB
            val chunkSize = 2 * 1024 // 2 KiB
            val payload = ByteArray(payloadSize) { (it * 31).toByte() }
            val expectedSha = sha256Hex(payload)
            val url = "https://github.com/xihale/easytier-android/releases/download/v0.5.2/app.apk"
            val readCount = AtomicInteger(0)
            val writeCount = AtomicInteger(0)
            val clockCount = AtomicInteger(0)
            val updater =
                ApkUpdater(
                    cacheDirProvider = { tempDir.root },
                    scope = testScope,
                    connectionFactory = { targetUrl ->
                        BlockingHttpURLConnection(
                            url = targetUrl,
                            statusCode = 200,
                            contentLengthValue = payloadSize.toLong(),
                            inputStreamProvider = {
                                ChunkedInputStream(payload, intArrayOf(chunkSize), readCount)
                            },
                        )
                    },
                    apkVerifier = { _, _ -> },
                    outputStreamFactory = { file ->
                        CountingOutputStream(FileOutputStream(file), writeCount)
                    },
                    monotonicMillisProvider = {
                        clockCount.incrementAndGet()
                        System.nanoTime() / 1_000_000L
                    },
                )

            val dest = File(tempDir.root, "bench.apk.part")
            val warmSha = updater.downloadWithRedirects(url, dest, payloadSize.toLong()) { _, _ -> }
            assertEquals(expectedSha, warmSha)

            readCount.set(0)
            writeCount.set(0)
            clockCount.set(0)
            val runs = 5
            val startNs = System.nanoTime()
            repeat(runs) {
                val sha = updater.downloadWithRedirects(url, dest, payloadSize.toLong()) { _, _ -> }
                assertEquals(expectedSha, sha)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            val readsPerRun = readCount.get() / runs
            val writesPerRun = writeCount.get() / runs
            val clocksPerRun = clockCount.get() / runs

            assertEquals(payloadSize.toLong(), dest.length())
            assertEquals(4096, readsPerRun)
            assertEquals(128, writesPerRun)
            assertEquals(513, clocksPerRun)
            println(
                "BENCHMARK_RESULT: payload=${payloadSize / (1024 * 1024)}MiB chunk=${chunkSize / 1024}KiB " +
                    "runs=$runs readsPerRun=$readsPerRun writesPerRun=$writesPerRun clocksPerRun=$clocksPerRun " +
                    "totalMs=%.2f avgMs=%.2f".format(elapsedMs, elapsedMs / runs),
            )
        }

    private class ChunkedInputStream(
        private val data: ByteArray,
        private val chunkSizes: IntArray,
        private val readCalls: AtomicInteger,
    ) : InputStream() {
        private var offset = 0
        private var chunkIndex = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (offset >= data.size) return -1
            val targetChunk = chunkSizes[chunkIndex++ % chunkSizes.size]
            val n = minOf(targetChunk, data.size - offset, len)
            data.copyInto(destination = b, destinationOffset = off, startIndex = offset, endIndex = offset + n)
            offset += n
            readCalls.incrementAndGet()
            return n
        }
    }

    private class CountingOutputStream(
        delegate: OutputStream,
        private val writeCalls: AtomicInteger,
        private val closed: AtomicBoolean? = null,
    ) : FilterOutputStream(delegate) {
        override fun write(b: Int) {
            writeCalls.incrementAndGet()
            out.write(b)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            writeCalls.incrementAndGet()
            out.write(b, off, len)
        }

        override fun close() {
            try {
                super.close()
            } finally {
                closed?.set(true)
            }
        }
    }

    private class BlockingHttpURLConnection(
        url: URL,
        private val statusCode: Int = 200,
        private val contentLengthValue: Long = -1L,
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

        override fun getContentLength(): Int = contentLengthValue.toInt()

        override fun getContentLengthLong(): Long = contentLengthValue

        override fun getInputStream(): InputStream = inputStreamProvider?.invoke() ?: ByteArrayInputStream(ByteArray(0))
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
