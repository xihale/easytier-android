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
import java.io.File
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
}
