package com.easytier.android.core.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.StrictMode
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiagnosticLogExporterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `export creates UTF-8 txt file in diagnostics cache dir with redacted secrets`() {
        val cacheDir = tempFolder.newFolder("cache")
        val nowMs = 1_700_000_000_000L
        val entries =
            listOf(
                DiagnosticLogEntry(
                    id = 1L,
                    timestampMs = nowMs - 2_000L,
                    level = DiagnosticLogLevel.INFO,
                    tag = "EasyTierEngine",
                    message = "启动实例 corp-net",
                ),
                DiagnosticLogEntry(
                    id = 2L,
                    timestampMs = nowMs - 1_000L,
                    level = DiagnosticLogLevel.ERROR,
                    tag = "VpnController",
                    message = """failed with raw-secret-42 and network_secret = "toml-secret-99"""",
                ),
            )

        val exported =
            DiagnosticLogExporter.exportToCacheFile(
                cacheDir = cacheDir,
                entries = entries,
                knownSecrets = listOf("raw-secret-42"),
                nowMs = nowMs,
                appVersion = "1.2.3-test",
                coreVersion = "20261226-164e2db",
                androidSdk = 34,
            )

        assertTrue(exported.exists())
        assertTrue(exported.name.endsWith(".txt"))
        assertTrue(exported.parentFile?.name == DiagnosticLogExporter.DIAGNOSTICS_DIR_NAME)

        val text = exported.readText(StandardCharsets.UTF_8)
        assertTrue(text.contains("# EasyTier Android Diagnostic Logs"))
        assertTrue(text.contains("# App Version: 1.2.3-test"))
        assertTrue(text.contains("# Core Version: 20261226-164e2db"))
        assertTrue(text.contains("# Android SDK: 34"))
        assertTrue(text.contains("启动实例 corp-net"))
        assertFalse(text.contains("raw-secret-42"))
        assertFalse(text.contains("toml-secret-99"))
        assertTrue(text.contains(LogRedactor.REDACTED))
    }

    @Test
    fun `buildExportContent defaults coreVersion to BuildConfig EASYTIER_CORE_VERSION`() {
        val text = DiagnosticLogExporter.buildExportContent(entries = emptyList(), nowMs = 1_700_000_000_000L)
        assertTrue(text.contains("# Core Version: ${com.easytier.android.BuildConfig.EASYTIER_CORE_VERSION}"))
        assertFalse(
            com.easytier.android.BuildConfig.EASYTIER_CORE_VERSION
                .startsWith("jni-"),
        )
        assertTrue(
            com.easytier.android.BuildConfig.EASYTIER_CORE_VERSION
                .isNotBlank(),
        )
    }

    @Test
    fun `export deletes temporary files older than 24 hours and keeps recent files`() {
        val cacheDir = tempFolder.newFolder("cache")
        val diagnosticsDir = File(cacheDir, DiagnosticLogExporter.DIAGNOSTICS_DIR_NAME).apply { mkdirs() }
        val nowMs = 1_700_000_000_000L

        val staleFile =
            File(diagnosticsDir, "easytier-logs-old.txt").apply {
                writeText("stale", StandardCharsets.UTF_8)
                setLastModified(nowMs - DiagnosticLogExporter.MAX_EXPORT_FILE_AGE_MS - 60_000L)
            }
        val freshFile =
            File(diagnosticsDir, "easytier-logs-recent.txt").apply {
                writeText("fresh", StandardCharsets.UTF_8)
                setLastModified(nowMs - 60_000L)
            }

        val exported =
            DiagnosticLogExporter.exportToCacheFile(
                cacheDir = cacheDir,
                entries = emptyList(),
                nowMs = nowMs,
                appVersion = "1.0.0",
                androidSdk = 34,
            )

        assertFalse("Files older than 24h must be deleted", staleFile.exists())
        assertTrue("Recent files must be kept", freshFile.exists())
        assertTrue("New export file must exist", exported.exists())
    }

    @Test
    fun `exportAndCreateShareIntent runs FileProvider lookup on injected dispatcher without StrictMode violations`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val callerThread = Thread.currentThread().name
            val uriLookupThread = AtomicReference<String>()
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-share-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            val previousPolicy = StrictMode.getThreadPolicy()
            try {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectAll()
                        .penaltyDeath()
                        .build(),
                )
                val entries =
                    listOf(
                        DiagnosticLogEntry(
                            id = 1L,
                            timestampMs = 1_700_000_000_000L,
                            level = DiagnosticLogLevel.INFO,
                            tag = "EasyTierEngine",
                            message = "diagnostic share test",
                        ),
                    )
                val result =
                    DiagnosticLogExporter.exportAndCreateShareIntent(
                        context = context,
                        entries = entries,
                        subject = "EasyTier Diagnostic Logs",
                        dispatcher = dispatcher,
                        uriProvider = { ctx, authority, file ->
                            uriLookupThread.set(Thread.currentThread().name)
                            assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                            assertEquals("${ctx.packageName}.fileprovider", authority)
                            assertTrue(file.exists())
                            assertEquals(DiagnosticLogExporter.DIAGNOSTICS_DIR_NAME, file.parentFile?.name)
                            assertTrue(file.canonicalPath.startsWith(ctx.cacheDir.canonicalPath))
                            Uri.parse("content://$authority/${DiagnosticLogExporter.DIAGNOSTICS_DIR_NAME}/${file.name}")
                        },
                    )

                assertTrue(result.isSuccess)
                val intent = result.getOrThrow()
                assertTrue(
                    "Expected worker thread prefix 'diag-share-worker', got '${uriLookupThread.get()}'",
                    uriLookupThread.get()?.startsWith("diag-share-worker") == true,
                )
                assertNotEquals(callerThread, uriLookupThread.get())
                assertEquals(Intent.ACTION_SEND, intent.action)
                assertEquals("text/plain", intent.type)
                assertEquals("EasyTier Diagnostic Logs", intent.getStringExtra(Intent.EXTRA_SUBJECT))
                val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                assertNotNull(streamUri)
                assertEquals("content", streamUri?.scheme)
                assertNotNull(intent.clipData)
                assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            } finally {
                StrictMode.setThreadPolicy(previousPolicy)
                dispatcher.close()
            }
        }

    @Test
    fun `exportAndCreateShareIntent propagates CancellationException and wraps IllegalArgumentException`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-share-err-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val failureResult =
                    DiagnosticLogExporter.exportAndCreateShareIntent(
                        context = context,
                        entries = emptyList(),
                        subject = "Logs",
                        dispatcher = dispatcher,
                        uriProvider = { _, _, _ -> throw IllegalArgumentException("Unconfigured path") },
                    )
                assertTrue(failureResult.isFailure)
                assertTrue(failureResult.exceptionOrNull() is IllegalArgumentException)

                try {
                    DiagnosticLogExporter.exportAndCreateShareIntent(
                        context = context,
                        entries = emptyList(),
                        subject = "Logs",
                        dispatcher = dispatcher,
                        uriProvider = { _, _, _ -> throw CancellationException("share cancelled") },
                    )
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("share cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `buildExportFileName follows easytier-logs-YYYYMMDD-HHmmss txt pattern`() {
        val fileName = DiagnosticLogExporter.buildExportFileName(nowMs = 1_700_000_000_000L)
        assertTrue(
            "Expected easytier-logs-YYYYMMDD-HHmmss.txt, got $fileName",
            Regex("""^easytier-logs-\d{8}-\d{6}\.txt$""").matches(fileName),
        )
    }

    @Test
    fun `exportToOutputStream writes redacted UTF-8 export content off the main thread`() =
        runBlocking {
            val writeThread = AtomicReference<String>()
            val output = ByteArrayOutputStream()
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-saf-export-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val entries =
                    listOf(
                        DiagnosticLogEntry(
                            id = 1L,
                            timestampMs = 1_700_000_000_000L,
                            level = DiagnosticLogLevel.ERROR,
                            tag = "easytier_core",
                            message = "handshake failed secret=saf-secret-42",
                        ),
                    )
                val result =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = entries,
                        knownSecrets = listOf("saf-secret-42"),
                        nowMs = 1_700_000_000_000L,
                        appVersion = "2.0.0-test",
                        androidSdk = 34,
                        dispatcher = dispatcher,
                    ) {
                        writeThread.set(Thread.currentThread().name)
                        output
                    }

                assertTrue(result.isSuccess)
                assertTrue(writeThread.get()?.startsWith("diag-saf-export-worker") == true)
                val text = output.toString(StandardCharsets.UTF_8.name())
                assertTrue(text.contains("# EasyTier Android Diagnostic Logs"))
                assertTrue(text.contains("# App Version: 2.0.0-test"))
                assertTrue(text.contains("easytier_core"))
                assertFalse(text.contains("saf-secret-42"))
                assertTrue(text.contains(LogRedactor.REDACTED))
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `exportToOutputStream reports null stream and write IOException and propagates CancellationException`() =
        runBlocking {
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-saf-err-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val nullStreamResult =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = emptyList(),
                        dispatcher = dispatcher,
                        nullStreamErrorMessage = "Cannot open SAF URI",
                    ) { null }
                assertTrue(nullStreamResult.isFailure)
                assertTrue(nullStreamResult.exceptionOrNull() is IOException)
                assertEquals("Cannot open SAF URI", nullStreamResult.exceptionOrNull()?.message)

                val ioErrorResult =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = emptyList(),
                        dispatcher = dispatcher,
                    ) {
                        object : OutputStream() {
                            override fun write(b: Int): Unit = throw IOException("disk full")
                        }
                    }
                assertTrue(ioErrorResult.isFailure)
                assertTrue(ioErrorResult.exceptionOrNull() is IOException)
                assertEquals("disk full", ioErrorResult.exceptionOrNull()?.message)

                try {
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = emptyList(),
                        dispatcher = dispatcher,
                    ) {
                        throw CancellationException("save cancelled")
                    }
                    fail("Expected CancellationException to be propagated")
                } catch (e: CancellationException) {
                    assertEquals("save cancelled", e.message)
                }
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `buildExportContent writes default and custom DiagnosticExportScope headers`() {
        val defaultText = DiagnosticLogExporter.buildExportContent(entries = emptyList(), nowMs = 1_700_000_000_000L)
        assertTrue(defaultText.contains("# Source: App events"))
        assertTrue(defaultText.contains("# Severity Filter: All"))
        assertTrue(defaultText.contains("# Search Active: No"))

        val customScope =
            DiagnosticExportScope(
                sourceTab = LogSourceTab.SYSTEM_LOGCAT,
                severityFilter = LogSeverityFilter.ERROR,
                searchActive = true,
            )
        val customText =
            DiagnosticLogExporter.buildExportContent(
                entries = emptyList(),
                nowMs = 1_700_000_000_000L,
                exportScope = customScope,
            )
        assertTrue(customText.contains("# Source: System logcat"))
        assertTrue(customText.contains("# Severity Filter: Error"))
        assertTrue(customText.contains("# Search Active: Yes"))
    }

    @Test
    fun `exportToCacheFile and exportToOutputStream record DiagnosticExportScope headers`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("scope-cache")
            val scope =
                DiagnosticExportScope(
                    sourceTab = LogSourceTab.SYSTEM_LOGCAT,
                    severityFilter = LogSeverityFilter.WARNING,
                    searchActive = true,
                )
            val cacheFile =
                DiagnosticLogExporter.exportToCacheFile(
                    cacheDir = cacheDir,
                    entries = emptyList(),
                    nowMs = 1_700_000_000_000L,
                    exportScope = scope,
                )
            val cacheText = cacheFile.readText(StandardCharsets.UTF_8)
            assertTrue(cacheText.contains("# Source: System logcat"))
            assertTrue(cacheText.contains("# Severity Filter: Warning+"))
            assertTrue(cacheText.contains("# Search Active: Yes"))

            val output = ByteArrayOutputStream()
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-scope-saf-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val result =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = emptyList(),
                        nowMs = 1_700_000_000_000L,
                        dispatcher = dispatcher,
                        exportScope = scope,
                    ) { output }
                assertTrue(result.isSuccess)
                val safText = output.toString(StandardCharsets.UTF_8.name())
                assertTrue(safText.contains("# Source: System logcat"))
                assertTrue(safText.contains("# Severity Filter: Warning+"))
                assertTrue(safText.contains("# Search Active: Yes"))
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `exportToCacheFile and exportToOutputStream match buildExportContent byte-for-byte`() =
        runBlocking {
            val cacheDir = tempFolder.newFolder("equiv-cache")
            val nowMs = 1_700_000_000_000L
            val scope =
                DiagnosticExportScope(
                    sourceTab = LogSourceTab.SYSTEM_LOGCAT,
                    severityFilter = LogSeverityFilter.WARNING,
                    searchActive = true,
                )
            val store = DiagnosticLogStore()
            store.updateKnownSecrets(listOf("stored-secret-1"))
            val storedEntry =
                store.append(
                    level = DiagnosticLogLevel.INFO,
                    tag = "EasyTierEngine",
                    message = "启动节点 stored-secret-1 extra-secret-2",
                    timestampMs = nowMs - 2_000L,
                )
            val rawEntry =
                DiagnosticLogEntry(
                    id = 2L,
                    timestampMs = nowMs - 1_000L,
                    level = DiagnosticLogLevel.ERROR,
                    tag = "VpnController",
                    message = """network_secret = "toml-secret" utf8=日志🚀""",
                )
            val populatedEntries = listOf(storedEntry, rawEntry)
            val secrets = listOf("stored-secret-1", "extra-secret-2")
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-equiv-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                // Populated entries: exact byte-for-byte match and LF-only line endings
                val expectedPopulated =
                    DiagnosticLogExporter
                        .buildExportContent(
                            entries = populatedEntries,
                            knownSecrets = secrets,
                            nowMs = nowMs,
                            appVersion = "2.1.0",
                            androidSdk = 34,
                            exportScope = scope,
                        ).toByteArray(StandardCharsets.UTF_8)
                assertFalse(expectedPopulated.contains('\r'.code.toByte()))

                val cacheFile =
                    DiagnosticLogExporter.exportToCacheFile(
                        cacheDir = cacheDir,
                        entries = populatedEntries,
                        knownSecrets = secrets,
                        nowMs = nowMs,
                        appVersion = "2.1.0",
                        androidSdk = 34,
                        exportScope = scope,
                    )
                assertTrue(expectedPopulated.contentEquals(cacheFile.readBytes()))

                val populatedStream = ByteArrayOutputStream()
                val populatedResult =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = populatedEntries,
                        knownSecrets = secrets,
                        nowMs = nowMs,
                        appVersion = "2.1.0",
                        androidSdk = 34,
                        dispatcher = dispatcher,
                        exportScope = scope,
                    ) { populatedStream }
                assertTrue(populatedResult.isSuccess)
                assertTrue(expectedPopulated.contentEquals(populatedStream.toByteArray()))

                // Empty entries: exact byte-for-byte match and no trailing body newline
                val expectedEmptyText =
                    DiagnosticLogExporter.buildExportContent(
                        entries = emptyList(),
                        nowMs = nowMs + 1_000L,
                        appVersion = "2.1.0",
                        androidSdk = 34,
                        exportScope = scope,
                    )
                assertTrue(expectedEmptyText.endsWith("# Entries: 0\n\n"))
                assertFalse(expectedEmptyText.endsWith("# Entries: 0\n\n\n"))
                val expectedEmpty = expectedEmptyText.toByteArray(StandardCharsets.UTF_8)

                val emptyCacheFile =
                    DiagnosticLogExporter.exportToCacheFile(
                        cacheDir = cacheDir,
                        entries = emptyList(),
                        nowMs = nowMs + 1_000L,
                        appVersion = "2.1.0",
                        androidSdk = 34,
                        exportScope = scope,
                    )
                assertTrue(expectedEmpty.contentEquals(emptyCacheFile.readBytes()))

                val emptyStream = ByteArrayOutputStream()
                val emptyResult =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = emptyList(),
                        nowMs = nowMs + 1_000L,
                        appVersion = "2.1.0",
                        androidSdk = 34,
                        dispatcher = dispatcher,
                        exportScope = scope,
                    ) { emptyStream }
                assertTrue(emptyResult.isSuccess)
                assertTrue(expectedEmpty.contentEquals(emptyStream.toByteArray()))
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `exportToOutputStream streams 4000 entries in bounded chunks`() =
        runBlocking {
            val nowMs = 1_700_000_000_000L
            val payload = "A".repeat(600)
            val entries =
                List(4_000) { index ->
                    DiagnosticLogEntry.createSanitized(
                        id = index.toLong() + 1L,
                        timestampMs = nowMs + index,
                        level = DiagnosticLogLevel.INFO,
                        tag = "SystemLogcat",
                        message = "line-$index-$payload",
                        sanitizedSecrets = emptySet(),
                    )
                }
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-stream-chunk-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val captured = ByteArrayOutputStream()
                var writeCallCount = 0
                var maxChunkSize = 0
                val trackingStream =
                    object : OutputStream() {
                        override fun write(b: Int) {
                            writeCallCount++
                            if (maxChunkSize < 1) maxChunkSize = 1
                            captured.write(b)
                        }

                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) {
                            writeCallCount++
                            if (len > maxChunkSize) maxChunkSize = len
                            captured.write(b, off, len)
                        }
                    }

                val result =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = entries,
                        nowMs = nowMs,
                        appVersion = "2.1.0",
                        androidSdk = 34,
                        dispatcher = dispatcher,
                    ) { trackingStream }

                assertTrue(result.isSuccess)
                val streamedBytes = captured.toByteArray()
                assertTrue("Expected multi-megabyte export, got ${streamedBytes.size} bytes", streamedBytes.size > 2_000_000)
                assertTrue("Expected multiple streamed write calls, got $writeCallCount", writeCallCount > 50)
                assertTrue(
                    "Expected bounded write chunk size <= 64 KiB, got $maxChunkSize",
                    maxChunkSize in 1..65_536,
                )

                val expectedBytes =
                    DiagnosticLogExporter
                        .buildExportContent(
                            entries = entries,
                            nowMs = nowMs,
                            appVersion = "2.1.0",
                            androidSdk = 34,
                        ).toByteArray(StandardCharsets.UTF_8)
                assertTrue(expectedBytes.contentEquals(streamedBytes))
            } finally {
                dispatcher.close()
            }
        }

    @Test
    fun `exportToOutputStream handles mid-stream IOException and closes stream`() =
        runBlocking {
            val nowMs = 1_700_000_000_000L
            val entries =
                List(500) { index ->
                    DiagnosticLogEntry.createSanitized(
                        id = index.toLong() + 1L,
                        timestampMs = nowMs + index,
                        level = DiagnosticLogLevel.INFO,
                        tag = "StreamFail",
                        message = "payload-$index-" + "X".repeat(256),
                        sanitizedSecrets = emptySet(),
                    )
                }
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "diag-midstream-err-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                var bytesWritten = 0
                var closed = false
                val failingStream =
                    object : OutputStream() {
                        override fun write(b: Int) {
                            bytesWritten++
                            if (bytesWritten > 16_384) {
                                throw IOException("broken pipe")
                            }
                        }

                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) {
                            bytesWritten += len
                            if (bytesWritten > 16_384) {
                                throw IOException("broken pipe")
                            }
                        }

                        override fun close() {
                            closed = true
                        }
                    }

                val result =
                    DiagnosticLogExporter.exportToOutputStream(
                        entries = entries,
                        nowMs = nowMs,
                        dispatcher = dispatcher,
                    ) { failingStream }

                assertTrue(result.isFailure)
                assertTrue(result.exceptionOrNull() is IOException)
                assertEquals("broken pipe", result.exceptionOrNull()?.message)
                assertTrue("OutputStream must be closed after mid-stream failure", closed)
                assertTrue("Expected some bytes written before failure", bytesWritten > 16_384)
            } finally {
                dispatcher.close()
            }
        }
}
