package com.easytier.android.core.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.StrictMode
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
                @Suppress("DEPRECATION")
                val streamUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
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
}
