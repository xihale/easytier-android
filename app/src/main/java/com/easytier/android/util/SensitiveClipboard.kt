package com.easytier.android.util

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.ui.platform.ClipEntry

/**
 * 敏感剪贴板辅助工具：为复制的 TOML 配置或诊断日志附加 `EXTRA_IS_SENSITIVE`，
 * 使 Android 13+ 系统剪贴板浮层隐藏明文预览。
 */
object SensitiveClipboard {
    internal const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

    fun createSensitiveClipData(
        label: CharSequence,
        text: CharSequence,
    ): ClipData =
        ClipData.newPlainText(label, text).apply {
            description.extras =
                PersistableBundle().apply {
                    val key =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            ClipDescription.EXTRA_IS_SENSITIVE
                        } else {
                            EXTRA_IS_SENSITIVE_COMPAT
                        }
                    putBoolean(key, true)
                }
        }

    fun createSensitiveClipEntry(
        label: CharSequence,
        text: CharSequence,
    ): ClipEntry = ClipEntry(createSensitiveClipData(label, text))
}
