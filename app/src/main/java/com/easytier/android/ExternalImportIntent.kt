package com.easytier.android

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import java.util.Locale

private val SUPPORTED_EXTERNAL_IMPORT_SCHEMES =
    setOf(
        ContentResolver.SCHEME_CONTENT,
        ContentResolver.SCHEME_FILE,
    )

internal fun isSupportedExternalImportScheme(uri: Uri): Boolean = uri.scheme?.lowercase(Locale.ROOT) in SUPPORTED_EXTERNAL_IMPORT_SCHEMES

/**
 * 从外部 `ACTION_VIEW` / `ACTION_SEND` Intent 中提取可导入的 `content://` 或 `file://` URI。
 *
 * - 忽略从最近任务历史恢复的 Intent（[Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]），避免重复导入。
 * - `ACTION_SEND` 优先读取 [Intent.EXTRA_STREAM]，缺失时回退到 [Intent.getClipData] 中首个受支持的 URI。
 */
internal fun extractExternalImportUri(intent: Intent?): Uri? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    return when (intent.action) {
        Intent.ACTION_VIEW -> {
            intent.data?.takeIf(::isSupportedExternalImportScheme)
        }

        Intent.ACTION_SEND -> {
            val streamUri =
                IntentCompat
                    .getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.takeIf(::isSupportedExternalImportScheme)
            if (streamUri != null) {
                streamUri
            } else {
                val clipData = intent.clipData
                if (clipData == null) {
                    null
                } else {
                    (0 until clipData.itemCount)
                        .asSequence()
                        .mapNotNull { index -> clipData.getItemAt(index)?.uri }
                        .firstOrNull(::isSupportedExternalImportScheme)
                }
            }
        }

        else -> {
            null
        }
    }
}

/**
 * 清除已消费的外部导入 Intent 载荷，防止同一 Intent 实例被重复解析。
 */
internal fun clearConsumedExternalImportIntent(intent: Intent?) {
    if (intent == null) return
    intent.action = null
    intent.data = null
    intent.clipData = null
    intent.removeExtra(Intent.EXTRA_STREAM)
}
