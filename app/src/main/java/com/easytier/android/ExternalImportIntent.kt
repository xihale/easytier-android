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

internal sealed interface ExternalImportPayload {
    data class UriPayload(
        val uri: Uri,
    ) : ExternalImportPayload

    data class TextPayload(
        val text: String,
    ) : ExternalImportPayload
}

/**
 * 从外部 `ACTION_VIEW` / `ACTION_SEND` Intent 中提取可导入载荷（`content://` / `file://` URI 或纯文本）。
 *
 * - 忽略从最近任务历史恢复的 Intent（[Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]），避免重复导入。
 * - `ACTION_SEND` 优先读取 [Intent.EXTRA_STREAM] 与 [Intent.getClipData] 中受支持的 URI，
 *   均缺失时回退到非空白的 [Intent.EXTRA_TEXT] 或 [Intent.getClipData] 文本项。
 */
internal fun extractExternalImportPayload(intent: Intent?): ExternalImportPayload? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    return when (intent.action) {
        Intent.ACTION_VIEW -> {
            intent.data
                ?.takeIf(::isSupportedExternalImportScheme)
                ?.let(ExternalImportPayload::UriPayload)
        }

        Intent.ACTION_SEND -> {
            val streamUri =
                IntentCompat
                    .getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.takeIf(::isSupportedExternalImportScheme)
            if (streamUri != null) {
                return ExternalImportPayload.UriPayload(streamUri)
            }
            val clipData = intent.clipData
            val clipUri =
                clipData?.let { data ->
                    (0 until data.itemCount)
                        .asSequence()
                        .mapNotNull { index -> data.getItemAt(index)?.uri }
                        .firstOrNull(::isSupportedExternalImportScheme)
                }
            if (clipUri != null) {
                return ExternalImportPayload.UriPayload(clipUri)
            }
            val extraText =
                intent
                    .getCharSequenceExtra(Intent.EXTRA_TEXT)
                    ?.toString()
                    ?.takeIf { it.isNotBlank() }
            if (extraText != null) {
                return ExternalImportPayload.TextPayload(extraText)
            }
            val clipText =
                clipData?.let { data ->
                    (0 until data.itemCount)
                        .asSequence()
                        .mapNotNull { index -> data.getItemAt(index)?.text?.toString() }
                        .firstOrNull { it.isNotBlank() }
                }
            clipText?.let(ExternalImportPayload::TextPayload)
        }

        else -> {
            null
        }
    }
}

/**
 * 从外部 `ACTION_VIEW` / `ACTION_SEND` Intent 中提取可导入的 `content://` 或 `file://` URI。
 *
 * - 忽略从最近任务历史恢复的 Intent（[Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY]），避免重复导入。
 * - `ACTION_SEND` 优先读取 [Intent.EXTRA_STREAM]，缺失时回退到 [Intent.getClipData] 中首个受支持的 URI。
 */
internal fun extractExternalImportUri(intent: Intent?): Uri? =
    (extractExternalImportPayload(intent) as? ExternalImportPayload.UriPayload)?.uri

/**
 * 清除已消费的外部导入 Intent 载荷，防止同一 Intent 实例被重复解析。
 */
internal fun clearConsumedExternalImportIntent(intent: Intent?) {
    if (intent == null) return
    intent.action = null
    intent.data = null
    intent.clipData = null
    intent.removeExtra(Intent.EXTRA_STREAM)
    intent.removeExtra(Intent.EXTRA_TEXT)
}
