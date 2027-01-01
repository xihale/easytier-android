package com.easytier.android.util

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 在指定 [dispatcher] 上查询 [uri] 的 [OpenableColumns.DISPLAY_NAME]，失败时回退至 [Uri.getLastPathSegment]。
 */
internal suspend fun ContentResolver.queryOpenableDisplayName(
    uri: Uri,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ignoreBlank: Boolean = false,
): String? =
    withContext(dispatcher) {
        val queriedName =
            try {
                query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) cursor.getString(idx) else null
                        } else {
                            null
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        if (ignoreBlank) {
            queriedName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
        } else {
            queriedName ?: uri.lastPathSegment
        }
    }
