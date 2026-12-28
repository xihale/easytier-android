package com.easytier.android.core.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.annotation.WorkerThread
import androidx.core.content.FileProvider
import com.easytier.android.BuildConfig
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 诊断日志导出范围元数据（不记录原始搜索关键字，避免泄露敏感词或主机名）。 */
data class DiagnosticExportScope(
    val sourceTab: LogSourceTab = LogSourceTab.APP_EVENTS,
    val severityFilter: LogSeverityFilter = LogSeverityFilter.ALL,
    val searchActive: Boolean = false,
) {
    val sourceHeaderValue: String
        get() =
            when (sourceTab) {
                LogSourceTab.APP_EVENTS -> "App events"
                LogSourceTab.SYSTEM_LOGCAT -> "System logcat"
            }

    val severityHeaderValue: String
        get() =
            when (severityFilter) {
                LogSeverityFilter.ALL -> "All"
                LogSeverityFilter.WARNING -> "Warning+"
                LogSeverityFilter.ERROR -> "Error"
            }
}

/**
 * 诊断日志导出器：将脱敏后的 UTF-8 文本日志写入应用私有 `cacheDir/diagnostics/` 目录，
 * 清理超过 24 小时的历史临时导出文件，并通过 [FileProvider] 与 `Intent.ACTION_SEND` 调起系统分享，
 * 或通过 Android Storage Access Framework (SAF) [OutputStream] 直接保存到用户选择的本地文件。
 *
 * 无需申请任何外部存储权限（`READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`）。
 */
object DiagnosticLogExporter {
    const val DIAGNOSTICS_DIR_NAME = "diagnostics"
    const val MAX_EXPORT_FILE_AGE_MS = 24L * 60L * 60L * 1000L

    /** 生成带时间戳的默认诊断日志文件名（如 `easytier-logs-20261226-142208.txt`）。 */
    fun buildExportFileName(nowMs: Long = System.currentTimeMillis()): String {
        val fileTimestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        return "easytier-logs-$fileTimestamp.txt"
    }

    /**
     * 清理 `diagnostics/` 目录中超过 24 小时的临时导出文件，并写出新的 UTF-8 `.txt` 日志文件。
     */
    fun exportToCacheFile(
        cacheDir: File,
        entries: List<DiagnosticLogEntry>,
        knownSecrets: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        appVersion: String = BuildConfig.VERSION_NAME,
        coreVersion: String = BuildConfig.EASYTIER_CORE_VERSION,
        androidSdk: Int = Build.VERSION.SDK_INT,
        exportScope: DiagnosticExportScope = DiagnosticExportScope(),
    ): File {
        val dir = File(cacheDir, DIAGNOSTICS_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        cleanupExpiredFiles(dir, nowMs)

        val targetFile = File(dir, buildExportFileName(nowMs))
        val content =
            buildExportContent(
                entries = entries,
                knownSecrets = knownSecrets,
                nowMs = nowMs,
                appVersion = appVersion,
                coreVersion = coreVersion,
                androidSdk = androidSdk,
                exportScope = exportScope,
            )
        targetFile.writeText(content, StandardCharsets.UTF_8)
        return targetFile
    }

    /**
     * 在后台调度器上将脱敏后的 UTF-8 诊断日志文本写入 SAF [OutputStream]。
     *
     * 协程取消时会向上传播 [CancellationException]，其他 I/O 错误封装为 [Result.failure]。
     */
    suspend fun exportToOutputStream(
        entries: List<DiagnosticLogEntry>,
        knownSecrets: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        appVersion: String = BuildConfig.VERSION_NAME,
        androidSdk: Int = Build.VERSION.SDK_INT,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        nullStreamErrorMessage: String = "Unable to open output stream",
        exportScope: DiagnosticExportScope = DiagnosticExportScope(),
        openOutputStream: () -> OutputStream?,
    ): Result<Unit> =
        withContext(dispatcher) {
            try {
                val content =
                    buildExportContent(
                        entries = entries,
                        knownSecrets = knownSecrets,
                        nowMs = nowMs,
                        appVersion = appVersion,
                        androidSdk = androidSdk,
                        exportScope = exportScope,
                    )
                val output = openOutputStream() ?: throw IOException(nullStreamErrorMessage)
                output.use { stream ->
                    stream.write(content.toByteArray(StandardCharsets.UTF_8))
                    stream.flush()
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** 删除 [dir] 中最后修改时间早于 `nowMs - MAX_EXPORT_FILE_AGE_MS` 的文件。 */
    internal fun cleanupExpiredFiles(
        dir: File,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val files = dir.listFiles() ?: return
        val cutoffMs = nowMs - MAX_EXPORT_FILE_AGE_MS
        for (file in files) {
            if (file.isFile && file.lastModified() < cutoffMs) {
                runIgnoringExceptions { file.delete() }
            }
        }
    }

    internal fun buildExportContent(
        entries: List<DiagnosticLogEntry>,
        knownSecrets: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        appVersion: String = BuildConfig.VERSION_NAME,
        coreVersion: String = BuildConfig.EASYTIER_CORE_VERSION,
        androidSdk: Int = Build.VERSION.SDK_INT,
        exportScope: DiagnosticExportScope = DiagnosticExportScope(),
    ): String {
        val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date(nowMs))
        val body = DiagnosticLogStore.formatEntries(entries, additionalSecrets = knownSecrets)
        return buildString(body.length + 256) {
            appendLine("# EasyTier Android Diagnostic Logs")
            appendLine("# App Version: $appVersion")
            appendLine("# Core Version: $coreVersion")
            appendLine("# Android SDK: $androidSdk")
            appendLine("# Exported At: $exportedAt")
            appendLine("# Source: ${exportScope.sourceHeaderValue}")
            appendLine("# Severity Filter: ${exportScope.severityHeaderValue}")
            appendLine("# Search Active: ${if (exportScope.searchActive) "Yes" else "No"}")
            appendLine("# Entries: ${entries.size}")
            appendLine()
            if (body.isNotEmpty()) {
                appendLine(body)
            }
        }
    }

    /**
     * 为导出的日志文件构造 `Intent.ACTION_SEND`（带 `FileProvider` URI 与临时读权限）。
     * 涉及 `FileProvider.getUriForFile` 路径规范化，应在后台线程调用。
     */
    @WorkerThread
    fun createShareIntent(
        context: Context,
        file: File,
        subject: String,
    ): Intent =
        createShareIntent(
            context = context,
            file = file,
            subject = subject,
            uriProvider = FileProvider::getUriForFile,
        )

    @WorkerThread
    internal fun createShareIntent(
        context: Context,
        file: File,
        subject: String,
        uriProvider: (Context, String, File) -> Uri,
    ): Intent {
        val uri =
            uriProvider(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 在后台调度器上导出日志文件并构造 `Intent.ACTION_SEND`，避免阻塞主线程。 */
    suspend fun exportAndCreateShareIntent(
        context: Context,
        entries: List<DiagnosticLogEntry>,
        subject: String,
        knownSecrets: Collection<String> = emptyList(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        uriProvider: (Context, String, File) -> Uri = FileProvider::getUriForFile,
        exportScope: DiagnosticExportScope = DiagnosticExportScope(),
    ): Result<Intent> =
        withContext(dispatcher) {
            try {
                val file =
                    exportToCacheFile(
                        cacheDir = context.cacheDir,
                        entries = entries,
                        knownSecrets = knownSecrets,
                        exportScope = exportScope,
                    )
                Result.success(
                    createShareIntent(
                        context = context,
                        file = file,
                        subject = subject,
                        uriProvider = uriProvider,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
