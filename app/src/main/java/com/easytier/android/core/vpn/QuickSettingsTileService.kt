package com.easytier.android.core.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * 下滑快捷设置磁贴：一键开关服务（引擎 + 勾选网络）。
 * - 点击切换：运行中则停止；未运行且有勾选网络则启动。
 * - 磁贴面板展开期间跟随服务状态与勾选情况实时刷新；
 *   没有勾选网络时保持可点击并展示明确副标题，点按提示前往应用勾选。
 */
class QuickSettingsTileService : TileService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var observeJob: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        val app = applicationContext as? EasyTierApp ?: return
        app.applicationScope.launch {
            app.container.settingsRepository.setQuickTileAdded(true)
        }
    }

    override fun onTileRemoved() {
        val app = applicationContext as? EasyTierApp
        app?.applicationScope?.launch {
            app.container.settingsRepository.setQuickTileAdded(false)
        }
        super.onTileRemoved()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onStartListening() {
        super.onStartListening()
        val app = applicationContext as? EasyTierApp ?: return
        observeJob?.cancel()
        // 面板展开期间实时跟随状态变化；不在主线程同步触发容器与服务构造，
        // 且服务未初始化时不为了渲染磁贴而提前构造 VpnController / EasyTierEngine
        observeJob =
            app.applicationScope.launch {
                val initiallyRunning =
                    if (app.isContainerInitialized && app.container.isVpnControllerInitialized) {
                        app.container.vpnController.serviceRunning.value
                    } else {
                        false
                    }
                update(initiallyRunning)
                val container = app.container
                // 已手动添加磁贴的老用户在升级后首次展开快捷设置时自动同步标记
                if (!container.settingsRepository.settings
                        .first()
                        .quickTileAdded
                ) {
                    container.settingsRepository.setQuickTileAdded(true)
                }
                val runningFlow =
                    if (container.isVpnControllerInitialized) {
                        container.vpnController.serviceRunning
                    } else {
                        container.vpnControllerInitialized.flatMapLatest { initialized ->
                            if (initialized || container.isVpnControllerInitialized) {
                                container.vpnController.serviceRunning
                            } else {
                                flowOf(false)
                            }
                        }
                    }
                combine(
                    runningFlow,
                    container.networksRepository.networks,
                ) { running, networks -> running to networks.any { it.enabled } }
                    .distinctUntilChanged()
                    .collect { (running, hasEnabled) -> update(running, hasEnabled) }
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
            val existingController =
                if (container.isVpnControllerInitialized) {
                    container.vpnController
                } else {
                    null
                }
            val isRunning = existingController?.serviceRunning?.value == true
            Log.d(TAG, "onClick: running=$isRunning")
            if (isRunning) {
                existingController.stopService()
                return@launch
            }
            val enabled =
                container.networksRepository.networks
                    .first()
                    .filter { it.enabled }
            if (enabled.isEmpty()) {
                Log.d(TAG, "启动取消：没有勾选的网络")
                mainHandler.post {
                    Toast.makeText(applicationContext, R.string.tile_no_network, Toast.LENGTH_SHORT).show()
                }
                update(false, hasEnabledNetworks = false)
                return@launch
            }
            val controller = existingController ?: container.vpnController
            val preconditionError = controller.checkStartPreconditions(enabled)
            if (preconditionError != null) {
                Log.d(TAG, "启动取消：$preconditionError")
                mainHandler.post {
                    Toast.makeText(applicationContext, preconditionError, Toast.LENGTH_LONG).show()
                }
                update(running = false, hasEnabledNetworks = true)
                return@launch
            }
            // VPN 被其他应用抢占或授权被回收后 establish 会静默失败，而磁贴弹不了系统授权框：
            // 转交内部跳板 VpnGrantTrampolineActivity 申请授权、通过后自动启动服务（仅引擎模式无需授权）
            val vpnEnabled =
                container.settingsRepository.settings
                    .first()
                    .enableVpn
            if (vpnEnabled && controller.needsPermission() != null) {
                requestPermissionInApp()
            } else {
                controller.startService(enabled).onFailure { err ->
                    mainHandler.post {
                        Toast
                            .makeText(
                                applicationContext,
                                err.message ?: getString(R.string.editor_err_start_failed),
                                Toast.LENGTH_LONG,
                            ).show()
                    }
                    update(running = false, hasEnabledNetworks = true)
                }
            }
        }
    }

    /** 拉起内部授权跳板申请系统 VPN 授权，通过后自动继续启动服务。 */
    private fun requestPermissionInApp() {
        runCatching {
            val intent = VpnGrantTrampolineActivity.createIntent(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent =
                    PendingIntent.getActivity(
                        this,
                        VPN_GRANT_REQUEST_CODE,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                startActivityAndCollapse(pendingIntent)
            } else {
                startActivityAndCollapseLegacy(intent)
            }
        }.onFailure { Log.e(TAG, "拉起应用申请 VPN 授权失败", it) }
        mainHandler.post {
            Toast.makeText(applicationContext, R.string.tile_need_vpn_permission, Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(intent: Intent) {
        startActivityAndCollapse(intent)
    }

    /** 刷新磁贴状态；勾选情况未知时按可用来处理。 */
    private fun update(
        running: Boolean,
        hasEnabledNetworks: Boolean = true,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            // qsTile 的读写与 updateTile() 必须在主线程：collect 在 applicationScope
            // （Dispatchers.Default）上跑，非主线程时转发回主线程再改磁贴。
            mainHandler.post { update(running, hasEnabledNetworks) }
            return
        }
        val tile = qsTile ?: return
        tile.state =
            if (running) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle =
                getString(
                    when {
                        running -> R.string.tile_subtitle_active
                        !hasEnabledNetworks -> R.string.tile_subtitle_no_network
                        else -> R.string.tile_subtitle_inactive
                    },
                )
        }
        tile.updateTile()
    }

    companion object {
        private const val TAG = "QuickSettingsTile"
        private const val VPN_GRANT_REQUEST_CODE = 1002
    }
}
