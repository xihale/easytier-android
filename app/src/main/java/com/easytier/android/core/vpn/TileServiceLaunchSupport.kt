package com.easytier.android.core.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import com.easytier.android.AppContainer
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.data.store.AppSettings

internal fun TileService.createMainActivityLaunchIntent(): Intent =
    Intent(this, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

internal fun TileService.startActivityAndCollapseCompat(
    intent: Intent,
    requestCode: Int,
    logTag: String,
    failureLogMessage: String,
) {
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent =
                PendingIntent.getActivity(
                    this,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            startActivityAndCollapse(pendingIntent)
        } else {
            startActivityAndCollapseLegacy(intent)
        }
    }.onFailure { Log.e(logTag, failureLogMessage, it) }
}

@Suppress("DEPRECATION")
@SuppressLint("StartActivityAndCollapseDeprecated")
private fun TileService.startActivityAndCollapseLegacy(intent: Intent) {
    startActivityAndCollapse(intent)
}

internal fun TileService.launchActivityAndShowToast(
    intent: Intent,
    requestCode: Int,
    logTag: String,
    failureLogMessage: String,
    mainHandler: Handler,
    @StringRes toastResId: Int,
    toastDuration: Int = Toast.LENGTH_SHORT,
) {
    startActivityAndCollapseCompat(
        intent = intent,
        requestCode = requestCode,
        logTag = logTag,
        failureLogMessage = failureLogMessage,
    )
    mainHandler.post {
        Toast.makeText(applicationContext, toastResId, toastDuration).show()
    }
}

internal fun TileService.blockQuickControlIfAppLocked(
    container: AppContainer,
    settings: AppSettings,
    requestCode: Int,
    logTag: String,
    mainHandler: Handler,
): Boolean {
    if (!container.appLockManager.shouldBlockQuickControl(settings)) {
        return false
    }
    Log.d(logTag, "onClick: blocked by app lock quick-control guard")
    launchActivityAndShowToast(
        intent = createMainActivityLaunchIntent(),
        requestCode = requestCode,
        logTag = logTag,
        failureLogMessage = "拉起应用解锁失败",
        mainHandler = mainHandler,
        toastResId = R.string.security_quick_control_locked_toast,
    )
    return true
}
