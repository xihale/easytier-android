package com.easytier.android.core.vpn

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
                val repo = app.container.settingsRepository
                if (!repo.settings.first().autoTunnelTileAdded) {
                    repo.setAutoTunnelTileAdded(true)
                }
                repo.settings
                    .map { it.autoTunnelEnabled }
                    .distinctUntilChanged()
                    .collect { enabled ->
                        update(enabled)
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
            val repo = app.container.settingsRepository
            val current = repo.settings.first()
            val nextEnabled = !current.autoTunnelEnabled
            Log.d(TAG, "onClick: autoTunnelEnabled=$nextEnabled")
            repo.setAutoTunnelEnabled(nextEnabled)
            BootCompletedReceiver.syncEnabled(
                context = applicationContext,
                autoStartOnBoot = current.autoStartOnBoot,
                autoTunnelEnabled = nextEnabled,
            )
            AutoTunnelService.syncServiceState(applicationContext, nextEnabled)
            update(nextEnabled)
        }
    }

    private fun update(enabled: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { update(enabled) }
            return
        }
        val tile = qsTile ?: return
        val label = getString(R.string.auto_tunnel_tile_label)
        val statusText =
            getString(
                if (enabled) {
                    R.string.auto_tunnel_tile_subtitle_active
                } else {
                    R.string.auto_tunnel_tile_subtitle_inactive
                },
            )
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = statusText
        }
        tile.contentDescription = getString(R.string.tile_cd_summary, label, statusText)
        tile.updateTile()
    }

    companion object {
        private const val TAG = "AutoTunnelTileService"
    }
}
