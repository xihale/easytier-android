package com.easytier.android.util

import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.result.ActivityResultLauncher

/**
 * 判断当前设备是否运行在 Android TV / Leanback 电视形态下。
 */
fun isTelevisionDevice(context: Context): Boolean {
    val uiModeManagerType =
        runCatching {
            context.getSystemService(UiModeManager::class.java)?.currentModeType
        }.getOrNull()
    val configUiModeType = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
    if (uiModeManagerType == Configuration.UI_MODE_TYPE_TELEVISION ||
        configUiModeType == Configuration.UI_MODE_TYPE_TELEVISION
    ) {
        return true
    }
    return runCatching {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }.getOrDefault(false)
}

/**
 * 检测设备是否具备可用相机硬件（电视盒子等无摄像头设备返回 false）。
 */
fun hasCameraHardware(context: Context): Boolean =
    runCatching {
        val pm = context.packageManager
        pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
            pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_EXTERNAL)
    }.getOrDefault(false)

/**
 * 构建与 [androidx.activity.result.contract.ActivityResultContracts.OpenDocument] 一致的文档选择 Intent。
 */
internal fun createOpenDocumentIntent(mimeTypes: Array<String>): Intent =
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
    }

/**
 * 检测系统是否存在可处理 [Intent.ACTION_OPEN_DOCUMENT] 的文档选择器（Android TV 常见缺失）。
 */
fun canHandleOpenDocument(
    context: Context,
    mimeTypes: Array<String>,
): Boolean =
    runCatching {
        createOpenDocumentIntent(mimeTypes).resolveActivity(context.packageManager) != null
    }.getOrDefault(false)

/**
 * 安全启动系统文档选择器：若无可用文件选择器或拉起失败（如 Android TV 缺少 SAF），
 * 不崩溃并回调 [onUnavailable] 提示用户改用 URL 导入或粘贴 TOML。
 */
fun launchOpenDocumentSafely(
    context: Context,
    launcher: ActivityResultLauncher<Array<String>>,
    mimeTypes: Array<String>,
    onUnavailable: () -> Unit,
): Boolean {
    if (!canHandleOpenDocument(context, mimeTypes)) {
        onUnavailable()
        return false
    }
    return try {
        launcher.launch(mimeTypes)
        true
    } catch (_: ActivityNotFoundException) {
        onUnavailable()
        false
    } catch (_: SecurityException) {
        onUnavailable()
        false
    } catch (_: IllegalStateException) {
        onUnavailable()
        false
    }
}
