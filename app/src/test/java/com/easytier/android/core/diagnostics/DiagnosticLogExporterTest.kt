package com.easytier.android.core.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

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
                androidSdk = 34,
            )

        assertTrue(exported.exists())
        assertTrue(exported.name.endsWith(".txt"))
        assertTrue(exported.parentFile?.name == DiagnosticLogExporter.DIAGNOSTICS_DIR_NAME)

        val text = exported.readText(StandardCharsets.UTF_8)
        assertTrue(text.contains("# EasyTier Android Diagnostic Logs"))
        assertTrue(text.contains("# App Version: 1.2.3-test"))
        assertTrue(text.contains("启动实例 corp-net"))
        assertFalse(text.contains("raw-secret-42"))
        assertFalse(text.contains("toml-secret-99"))
        assertTrue(text.contains(LogRedactor.REDACTED))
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
}
