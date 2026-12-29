package com.easytier.android.core

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.WorkerThread
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 为已导出的缓存文件构造 `Intent.ACTION_SEND`（带 `FileProvider` URI 与临时读权限）。
 * 涉及 `FileProvider.getUriForFile` 路径规范化，应在后台线程调用。
 */
@WorkerThread
internal fun createFileShareIntent(
    context: Context,
    file: File,
    mimeType: String,
    subject: String,
    includeClipData: Boolean = false,
    uriProvider: (Context, String, File) -> Uri = FileProvider::getUriForFile,
): Intent {
    val uri =
        uriProvider(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
    return Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        if (includeClipData) {
            clipData = ClipData.newRawUri(file.name, uri)
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/**
 * 在后台调度器上执行文件导出并构造 `Intent.ACTION_SEND`，
 * 透传 [CancellationException] 并将其他异常包装为 [Result.failure]。
 */
internal suspend fun prepareFileShareIntent(
    context: Context,
    mimeType: String,
    subject: String,
    includeClipData: Boolean = false,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    uriProvider: (Context, String, File) -> Uri = FileProvider::getUriForFile,
    writeFile: suspend () -> File,
): Result<Intent> =
    withContext(dispatcher) {
        try {
            val file = writeFile()
            Result.success(
                createFileShareIntent(
                    context = context,
                    file = file,
                    mimeType = mimeType,
                    subject = subject,
                    includeClipData = includeClipData,
                    uriProvider = uriProvider,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
