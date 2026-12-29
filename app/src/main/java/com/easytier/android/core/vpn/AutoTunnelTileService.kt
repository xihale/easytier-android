package com.easytier.android.core.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 自动隧道快捷设置磁贴：一键暂停或恢复后台网络规则监听。
 */
class AutoTunnelTileService : TileService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var observeJob: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        val app = applicationContext as? EasyTierApp ?: return
        app.applicationScope.launch {
            app.container.settingsRepository.setAutoTunnelTileAdded(true)
        }
    }

    override fun onTileRemoved() {
        val app = applicationContext as? EasyTierApp
        app?.applicationScope?.launch {
            app.container.settingsRepository.setAutoTunnelTileAdded(false)
        }
        super.onTileRemoved()
    }

    override fun onStartListening() {
        super.onStartListening()
        val app = applicationContext as? EasyTierApp ?: return
        observeJob?.cancel()
        observeJob =
            app.applicationScope.launch {
                val container = app.container
                val repo = container.settingsRepository
                if (!repo.settings.first().autoTunnelTileAdded) {
                    repo.setAutoTunnelTileAdded(true)
                }
                combine(
                    repo.settings,
                    container.networksRepository.networks,
                ) { settings, networks ->
                    resolveAutoTunnelReadiness(
                        settings = settings,
                        enabledNetworkCount = networks.count { it.enabled },
                        permissionState = WifiSsidHelper.permissionState(applicationContext),
                        reportBlockersWhenOff = true,
                    )
                }.distinctUntilChanged()
                    .collect { readiness ->
                        update(readiness)
                    }
            }
    }

    override fun onStopListening() {
        observeJob?.cancel()
        observeJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun { handleToggleClick() }
    }

    private fun handleToggleClick() {
        val app = applicationContext as? EasyTierApp ?: return
        app.applicationScope.launch {
            val container = app.container
            val repo = container.settingsRepository
            val current = repo.settings.first()
            if (current.appLockEnabled &&
                current.lockQuickControls &&
                container.appLockManager.shouldBlockQuickControl(current)
            ) {
                Log.d(TAG, "onClick: blocked by app lock quick-control guard")
                val unlockIntent =
                    Intent(this@AutoTunnelTileService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                startActivityAndCollapseCompat(
                    intent = unlockIntent,
                    requestCode = OPEN_APP_REQUEST_CODE,
                    failureLogMessage = "拉起应用解锁失败",
                )
                mainHandler.post {
                    Toast
                        .makeText(
                            applicationContext,
                            R.string.security_quick_control_locked_toast,
                            Toast.LENGTH_SHORT,
                        ).show()
                }
                return@launch
            }
            val enabledNetworkCount =
                container.networksRepository.networks
                    .first()
                    .count { it.enabled }
            val permissionState = WifiSsidHelper.permissionState(applicationContext)
            val nextEnabled = !current.autoTunnelEnabled

            if (nextEnabled) {
                if (enabledNetworkCount <= 0) {
                    Log.d(TAG, "onClick: blocked enabling auto-tunnel (no enabled network)")
                    val launchIntent =
                        Intent(this@AutoTunnelTileService, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                    startActivityAndCollapseCompat(
                        intent = launchIntent,
                        requestCode = OPEN_APP_REQUEST_CODE,
                        failureLogMessage = "拉起应用勾选网络失败",
                    )
                    mainHandler.post {
                        Toast
                            .makeText(
                                applicationContext,
                                R.string.auto_tunnel_tile_toast_no_network,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                    update(AutoTunnelReadiness.NO_ENABLED_NETWORK)
                    return@launch
                }
                if (!hasAnyAutoTunnelTrigger(current)) {
                    Log.d(TAG, "onClick: blocked enabling auto-tunnel (no triggers enabled)")
                    val settingsIntent =
                        Intent(this@AutoTunnelTileService, MainActivity::class.java).apply {
                            action = TileService.ACTION_QS_TILE_PREFERENCES
                            putExtra(
                                Intent.EXTRA_COMPONENT_NAME,
                                ComponentName(this@AutoTunnelTileService, AutoTunnelTileService::class.java),
                            )
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                    startActivityAndCollapseCompat(
                        intent = settingsIntent,
                        requestCode = OPEN_AUTO_TUNNEL_SETTINGS_REQUEST_CODE,
                        failureLogMessage = "拉起自动隧道设置页失败",
                    )
                    mainHandler.post {
                        Toast
                            .makeText(
                                applicationContext,
                                R.string.auto_tunnel_tile_toast_no_triggers,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                    update(AutoTunnelReadiness.NO_TRIGGERS_ENABLED)
                    return@launch
                }
            }

            Log.d(TAG, "onClick: autoTunnelEnabled=$nextEnabled")
            repo.setAutoTunnelEnabled(nextEnabled)
            BootCompletedReceiver.syncEnabled(
                context = applicationContext,
                autoStartOnBoot = current.autoStartOnBoot,
                autoTunnelEnabled = nextEnabled,
            )
            AutoTunnelService.syncServiceState(applicationContext, nextEnabled)
            update(
                resolveAutoTunnelReadiness(
                    settings = current.copy(autoTunnelEnabled = nextEnabled),
                    enabledNetworkCount = enabledNetworkCount,
                    permissionState = permissionState,
                    reportBlockersWhenOff = true,
                ),
            )
        }
    }

    private fun startActivityAndCollapseCompat(
        intent: Intent,
        requestCode: Int,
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
        }.onFailure { Log.e(TAG, failureLogMessage, it) }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(intent: Intent) {
        startActivityAndCollapse(intent)
    }

    private fun update(readiness: AutoTunnelReadiness) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { update(readiness) }
            return
        }
        val tile = qsTile ?: return
        val label = getString(R.string.auto_tunnel_tile_label)
        val statusText = getString(autoTunnelTileSubtitleRes(readiness))
        tile.state = if (readiness.isTileActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = statusText
        }
        tile.contentDescription = getString(R.string.tile_cd_summary, label, statusText)
        tile.updateTile()
    }

    companion object {
        private const val TAG = "AutoTunnelTileService"
        private const val OPEN_APP_REQUEST_CODE = 1005
        private const val OPEN_AUTO_TUNNEL_SETTINGS_REQUEST_CODE = 1006
    }
}

@StringRes
internal fun autoTunnelTileSubtitleRes(readiness: AutoTunnelReadiness): Int =
    when (readiness) {
        AutoTunnelReadiness.OFF -> R.string.auto_tunnel_tile_subtitle_inactive
        AutoTunnelReadiness.NO_ENABLED_NETWORK -> R.string.auto_tunnel_tile_subtitle_no_network
        AutoTunnelReadiness.NO_TRIGGERS_ENABLED -> R.string.auto_tunnel_tile_subtitle_no_triggers
        AutoTunnelReadiness.LOCATION_SERVICES_OFF -> R.string.auto_tunnel_tile_subtitle_location_off
        AutoTunnelReadiness.FOREGROUND_ONLY -> R.string.auto_tunnel_tile_subtitle_foreground_only
        AutoTunnelReadiness.DENIED -> R.string.auto_tunnel_tile_subtitle_transport_only
        AutoTunnelReadiness.WATCHING -> R.string.auto_tunnel_tile_subtitle_active
    }
