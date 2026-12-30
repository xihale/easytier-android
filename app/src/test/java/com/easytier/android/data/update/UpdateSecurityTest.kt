package com.easytier.android.data.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

class UpdateSecurityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- URL Allowlist Tests ---

    @Test
    fun `isValidReleasePageUrl accepts only https github repo release pages`() {
        assertTrue(
            UpdateUrlValidator.isValidReleasePageUrl(
                "https://github.com/xihale/easytier-android/releases/tag/v0.2.6",
            ),
        )
        assertTrue(
            UpdateUrlValidator.isValidReleasePageUrl(
                "https://GITHUB.COM/xihale/easytier-android/releases/latest",
            ),
        )

        // Reject cleartext, non-standard schemes, userinfo, wrong host/repo, traversal, non-443 port
        val rejected =
            listOf(
                "",
                "   ",
                "http://github.com/xihale/easytier-android/releases/tag/v0.2.6",
                "http://127.0.0.1:8080/release-page",
                "file:///etc/passwd",
                "javascript:alert(1)",
                "intent://github.com/xihale/easytier-android/releases",
                "https://user:pass@github.com/xihale/easytier-android/releases/tag/v0.2.6",
                "https://github.com@evil.com/xihale/easytier-android/releases/tag/v0.2.6",
                "https://evil.com/xihale/easytier-android/releases/tag/v0.2.6",
                "https://objects.githubusercontent.com/xihale/easytier-android/releases/tag/v0.2.6",
                "https://github.com/other/repo/releases/tag/v0.2.6",
                "https://github.com/xihale/easytier-android-evil/releases/tag/v0.2.6",
                "https://github.com/xihale/easytier-android/../../other/repo",
                "https://github.com/xihale/easytier-android/%2e%2e/other",
                "https://github.com:8443/xihale/easytier-android/releases/tag/v0.2.6",
                "https://github.com./xihale/easytier-android/releases/tag/v0.2.6",
                "https://github.com\\@evil.com/xihale/easytier-android/releases",
            )
        for (url in rejected) {
            assertFalse("Expected release URL to be rejected: $url", UpdateUrlValidator.isValidReleasePageUrl(url))
        }
    }

    @Test
    fun `isValidDownloadUrl accepts allowlisted GitHub HTTPS hosts and rejects others`() {
        val allowed =
            listOf(
                "https://github.com/xihale/easytier-android/releases/download/v0.2.6/EasyTierAndroid-0.2.6-arm64-v8a.apk",
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/12345/abc",
                "https://release-assets.githubusercontent.com/github-production-release-asset/12345/abc",
                "https://github-releases.githubusercontent.com/12345/abc?sig=xyz",
            )
        for (url in allowed) {
            assertTrue("Expected download URL to be allowed: $url", UpdateUrlValidator.isValidDownloadUrl(url))
        }

        val rejected =
            listOf(
                "http://127.0.0.1:8080/start/EasyTierAndroid-9.9.9-arm64-v8a.apk",
                "http://github.com/xihale/easytier-android/releases/download/v0.2.6/app.apk",
                "http://objects.githubusercontent.com/12345/app.apk",
                "https://example.com/app.apk",
                "https://objects.githubusercontent.com.evil.com/app.apk",
                "https://user@objects.githubusercontent.com/app.apk",
                "https://github.com/evil/repo/releases/download/v1.0.0/app.apk",
                "https://objects.githubusercontent.com:8443/app.apk",
                "file:///sdcard/app.apk",
            )
        for (url in rejected) {
            assertFalse("Expected download URL to be rejected: $url", UpdateUrlValidator.isValidDownloadUrl(url))
        }
    }

    // --- UpdateChecker Asset Selection & Release Parsing Tests ---

    @Test
    fun `selectApkAsset rejects cleartext and non-GitHub URLs`() {
        val cleartext =
            GithubAsset(
                "EasyTierAndroid-9.9.9-arm64-v8a.apk",
                "http://127.0.0.1:12345/start/EasyTierAndroid-9.9.9-arm64-v8a.apk",
                0L,
            )
        assertNull(selectApkAsset(listOf(cleartext)))

        val untrustedHost =
            GithubAsset(
                "EasyTierAndroid-9.9.9-arm64-v8a.apk",
                "https://evil.example.com/EasyTierAndroid-9.9.9-arm64-v8a.apk",
                100L,
            )
        assertNull(selectApkAsset(listOf(untrustedHost)))
    }

    @Test
    fun `parseReleaseResponse rejects non-HTTPS or non-GitHub html_url`() {
        val badHttpJson =
            """
            {
              "tag_name": "v9.9.9",
              "html_url": "http://127.0.0.1:8080/release-page",
              "body": "notes",
              "assets": []
            }
            """.trimIndent()
        assertEquals(UpdateCheckResult.Error, parseReleaseResponseWithVersion(badHttpJson, "0.2.0").result)

        val badHostJson =
            """
            {
              "tag_name": "v9.9.9",
              "html_url": "https://evil.com/xihale/easytier-android/releases/tag/v9.9.9",
              "body": "notes",
              "assets": []
            }
            """.trimIndent()
        assertEquals(UpdateCheckResult.Error, parseReleaseResponseWithVersion(badHostJson, "0.2.0").result)
    }

    @Test
    fun `parseReleaseResponse extracts digest and checksum asset URL for valid release`() {
        val expectedHash = "a".repeat(64)
        val json =
            """
            {
              "tag_name": "v0.3.0",
              "html_url": "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
              "body": "release notes",
              "assets": [
                {
                  "name": "EasyTierAndroid-0.3.0-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk",
                  "size": 123456,
                  "digest": "sha256:$expectedHash"
                },
                {
                  "name": "EasyTierAndroid-0.3.0-arm64-v8a.apk.sha256",
                  "browser_download_url": "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk.sha256",
                  "size": 100
                }
              ]
            }
            """.trimIndent()
        val result = parseReleaseResponseWithVersion(json, "0.2.0").result as UpdateCheckResult.Newer
        assertEquals("0.3.0", result.info.version)
        assertEquals(expectedHash, result.info.apkSha256)
        assertEquals(
            "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk.sha256",
            result.info.apkChecksumUrl,
        )
    }

    // --- SHA-256 Parsing Tests ---

    @Test
    fun `parseSha256Digest and parseSha256ChecksumFile handle standard formats`() {
        val h1 = "0123456789abcdef".repeat(4)
        val h2 = "fedcba9876543210".repeat(4)
        assertEquals(h1, parseSha256Digest("sha256:${h1.uppercase()}"))
        assertEquals(h1, parseSha256Digest(h1))
        assertNull(parseSha256Digest("sha256:not-a-hash"))

        val singleLine = "$h1  EasyTierAndroid-0.3.0-arm64-v8a.apk\n"
        assertEquals(h1, parseSha256ChecksumFile(singleLine, "EasyTierAndroid-0.3.0-arm64-v8a.apk"))
        assertNull(parseSha256ChecksumFile(singleLine, "other.apk"))

        val multiLine =
            """
            $h1  EasyTierAndroid-0.3.0-universal.apk
            $h2 *EasyTierAndroid-0.3.0-arm64-v8a.apk
            """.trimIndent()
        assertEquals(h2, parseSha256ChecksumFile(multiLine, "EasyTierAndroid-0.3.0-arm64-v8a.apk"))
    }

    // --- ApkUpdater Download, Redirect, SHA-256, Signer, and Cache Tests ---

    @Test
    fun `startDownload rejects cleartext initial URL without opening connection or writing files`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("cache-cleartext")
            val openedConnections = AtomicInteger(0)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val updater =
                    ApkUpdater(
                        appContext = null,
                        scope = scope,
                        connectionFactory = { url ->
                            openedConnections.incrementAndGet()
                            throw AssertionError("Should not open connection for $url")
                        },
                        apkVerifier = { _, _ -> },
                        cacheDirProvider = { cacheDir },
                    )
                val info =
                    ReleaseInfo(
                        version = "9.9.9",
                        url = "http://127.0.0.1:8080/release-page",
                        notes = null,
                        apkUrl = "http://127.0.0.1:8080/start/EasyTierAndroid-9.9.9-arm64-v8a.apk",
                        apkSize = 0L,
                    )
                updater.startDownload(info)
                val finalState =
                    withTimeout(5_000) {
                        updater.state.first { it is ApkDownloadState.Failed || it is ApkDownloadState.Ready }
                    }
                assertTrue("Expected Failed state, got $finalState", finalState is ApkDownloadState.Failed)
                assertEquals(0, openedConnections.get())
                assertTrue(File(cacheDir, "updates").listFiles().isNullOrEmpty())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `downloadWithRedirects rejects redirect downgrade to http or untrusted host`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("cache-redirect")
            val initialUrl = "https://github.com/xihale/easytier-android/releases/download/v9.9.9/EasyTierAndroid-9.9.9-arm64-v8a.apk"
            val badTargets =
                listOf(
                    302 to "http://127.0.0.1:8080/payload.apk",
                    301 to "http://objects.githubusercontent.com/payload.apk",
                    307 to "https://evil.example.com/payload.apk",
                    308 to "https://github.com/evil/repo/releases/download/v1/payload.apk",
                )

            for ((statusCode, location) in badTargets) {
                val openedUrls = mutableListOf<String>()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val updater =
                        ApkUpdater(
                            appContext = null,
                            scope = scope,
                            connectionFactory = { url ->
                                openedUrls.add(url.toString())
                                FakeHttpURLConnection(
                                    url = url,
                                    statusCode = statusCode,
                                    headers = mapOf("Location" to location),
                                )
                            },
                            apkVerifier = { _, _ -> },
                            cacheDirProvider = { cacheDir },
                        )
                    val dest = File(cacheDir, "test-$statusCode.apk.part")
                    var threwIo = false
                    try {
                        updater.downloadWithRedirects(initialUrl, dest, 0L) { _, _ -> }
                    } catch (_: IOException) {
                        threwIo = true
                    }
                    assertTrue("Expected IOException for $statusCode -> $location", threwIo)
                    assertEquals(listOf(initialUrl), openedUrls)
                    assertFalse(dest.exists())
                } finally {
                    scope.cancel()
                }
            }
        }

    @Test
    fun `startDownload fails and deletes part file on SHA-256 mismatch`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("cache-sha-mismatch")
            val apkBytes = "fake-apk-payload".toByteArray()
            val wrongSha256 = "0".repeat(64)
            val initialUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk"
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val updater =
                    ApkUpdater(
                        appContext = null,
                        scope = scope,
                        connectionFactory = { url ->
                            FakeHttpURLConnection(url = url, statusCode = 200, body = apkBytes)
                        },
                        apkVerifier = { _, _ -> },
                        cacheDirProvider = { cacheDir },
                    )
                updater.startDownload(
                    ReleaseInfo(
                        version = "0.3.0",
                        url = "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                        notes = null,
                        apkUrl = initialUrl,
                        apkSize = apkBytes.size.toLong(),
                        apkSha256 = wrongSha256,
                    ),
                )
                val finalState =
                    withTimeout(5_000) {
                        updater.state.first { it is ApkDownloadState.Failed || it is ApkDownloadState.Ready }
                    }
                assertTrue("Expected Failed state, got $finalState", finalState is ApkDownloadState.Failed)
                val updatesDir = File(cacheDir, "updates")
                assertTrue("No .part or .apk should remain", updatesDir.listFiles().isNullOrEmpty())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `startDownload fails and deletes part file when APK signer verification fails`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("cache-signer-fail")
            val apkBytes = "valid-sha-but-wrong-signer".toByteArray()
            val expectedSha256 = sha256Hex(apkBytes)
            val initialUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk"
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val updater =
                    ApkUpdater(
                        appContext = null,
                        scope = scope,
                        connectionFactory = { url ->
                            FakeHttpURLConnection(url = url, statusCode = 200, body = apkBytes)
                        },
                        apkVerifier = { _, _ -> throw SecurityException("APK signing certificate mismatch") },
                        cacheDirProvider = { cacheDir },
                    )
                updater.startDownload(
                    ReleaseInfo(
                        version = "0.3.0",
                        url = "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                        notes = null,
                        apkUrl = initialUrl,
                        apkSize = apkBytes.size.toLong(),
                        apkSha256 = expectedSha256,
                    ),
                )
                val finalState =
                    withTimeout(5_000) {
                        updater.state.first { it is ApkDownloadState.Failed || it is ApkDownloadState.Ready }
                    }
                assertTrue("Expected Failed state, got $finalState", finalState is ApkDownloadState.Failed)
                assertTrue(File(cacheDir, "updates").listFiles().isNullOrEmpty())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `startDownload fetches checksum file, follows allowlisted HTTPS redirect, verifies and becomes Ready`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("cache-happy")
            val apkBytes = "verified-apk-content".toByteArray()
            val expectedSha256 = sha256Hex(apkBytes)
            val apkUrl = "https://github.com/xihale/easytier-android/releases/download/v0.3.0/EasyTierAndroid-0.3.0-arm64-v8a.apk"
            val redirectTarget = "https://objects.githubusercontent.com/github-production-release-asset/12345/apk"
            val checksumUrl = "$apkUrl.sha256"
            val checksumBody = "$expectedSha256  EasyTierAndroid-0.3.0-arm64-v8a.apk\n".toByteArray()

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val updater =
                    ApkUpdater(
                        appContext = null,
                        scope = scope,
                        connectionFactory = { url ->
                            when (url.toString()) {
                                checksumUrl -> {
                                    FakeHttpURLConnection(url = url, statusCode = 200, body = checksumBody)
                                }

                                apkUrl -> {
                                    FakeHttpURLConnection(
                                        url = url,
                                        statusCode = 302,
                                        headers = mapOf("Location" to redirectTarget),
                                    )
                                }

                                redirectTarget -> {
                                    FakeHttpURLConnection(url = url, statusCode = 200, body = apkBytes)
                                }

                                else -> {
                                    throw AssertionError("Unexpected URL: $url")
                                }
                            }
                        },
                        apkVerifier = { _, _ -> },
                        cacheDirProvider = { cacheDir },
                    )
                updater.startDownload(
                    ReleaseInfo(
                        version = "0.3.0",
                        url = "https://github.com/xihale/easytier-android/releases/tag/v0.3.0",
                        notes = null,
                        apkUrl = apkUrl,
                        apkSize = apkBytes.size.toLong(),
                        apkChecksumUrl = checksumUrl,
                    ),
                )
                val finalState =
                    withTimeout(5_000) {
                        updater.state.first { it is ApkDownloadState.Failed || it is ApkDownloadState.Ready }
                    }
                assertTrue("Expected Ready state, got $finalState", finalState is ApkDownloadState.Ready)
                val ready = finalState as ApkDownloadState.Ready
                assertTrue(ready.file.isFile)
                assertEquals(expectedSha256, sha256Hex(ready.file))
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `cachedApkOnDisk deletes unverified or tampered cached APK`() {
        val cacheDir = tempFolder.newFolder("cache-reverify")
        val updatesDir = File(cacheDir, "updates").apply { mkdirs() }
        val cachedFile = File(updatesDir, "easytier-v0.3.0.apk")
        cachedFile.writeBytes("tampered-apk".toByteArray())

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val updater =
                ApkUpdater(
                    appContext = null,
                    scope = scope,
                    apkVerifier = { _, _ -> throw SecurityException("Invalid signer") },
                    cacheDirProvider = { cacheDir },
                )
            val result =
                updater.cachedApkOnDisk(
                    version = "0.3.0",
                    expectedSize = cachedFile.length(),
                    expectedSha256 = sha256Hex("tampered-apk".toByteArray()),
                )
            assertNull(result)
            assertFalse("Stale/unverified cache file should be deleted", cachedFile.exists())
        } finally {
            scope.cancel()
        }
    }

    // --- ApkVerifier Pure-Logic Tests ---

    @Test
    fun `verifyPackageAndSignerDigests enforces exact package name and certificate match`() {
        val certA = "a".repeat(64)
        val certB = "b".repeat(64)

        // Matching release and debug packages pass
        ApkVerifier.verifyPackageAndSignerDigests(
            expectedPackageName = "com.easytier.android.native",
            archivePackageName = "com.easytier.android.native",
            installedCertDigests = setOf(certA),
            archiveCertDigests = setOf(certA),
        )
        ApkVerifier.verifyPackageAndSignerDigests(
            expectedPackageName = "com.easytier.android.native.debug",
            archivePackageName = "com.easytier.android.native.debug",
            installedCertDigests = setOf(certB),
            archiveCertDigests = setOf(certB),
        )

        // Mismatched package name fails
        assertThrowsSecurityException {
            ApkVerifier.verifyPackageAndSignerDigests(
                expectedPackageName = "com.easytier.android.native",
                archivePackageName = "com.evil.otherapp",
                installedCertDigests = setOf(certA),
                archiveCertDigests = setOf(certA),
            )
        }

        // Mismatched certificate fails
        assertThrowsSecurityException {
            ApkVerifier.verifyPackageAndSignerDigests(
                expectedPackageName = "com.easytier.android.native",
                archivePackageName = "com.easytier.android.native",
                installedCertDigests = setOf(certA),
                archiveCertDigests = setOf(certB),
            )
        }

        // Extra rogue certificate in archive fails
        assertThrowsSecurityException {
            ApkVerifier.verifyPackageAndSignerDigests(
                expectedPackageName = "com.easytier.android.native",
                archivePackageName = "com.easytier.android.native",
                installedCertDigests = setOf(certA),
                archiveCertDigests = setOf(certA, certB),
            )
        }

        // Missing certificates fail
        assertThrowsSecurityException {
            ApkVerifier.verifyPackageAndSignerDigests(
                expectedPackageName = "com.easytier.android.native",
                archivePackageName = "com.easytier.android.native",
                installedCertDigests = emptySet(),
                archiveCertDigests = setOf(certA),
            )
        }
    }

    private fun assertThrowsSecurityException(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException", threw)
    }

    private class FakeHttpURLConnection(
        url: URL,
        private val statusCode: Int,
        private val headers: Map<String, String> = emptyMap(),
        private val body: ByteArray = ByteArray(0),
    ) : HttpURLConnection(url) {
        override fun getResponseCode(): Int = statusCode

        override fun getHeaderField(name: String?): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        override fun getContentLength(): Int = body.size

        override fun getContentLengthLong(): Long = body.size.toLong()

        override fun getInputStream(): InputStream = ByteArrayInputStream(body)

        override fun disconnect() {}

        override fun usingProxy(): Boolean = false

        override fun connect() {}
    }
}
