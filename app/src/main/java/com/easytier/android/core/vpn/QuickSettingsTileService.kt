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
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.data.model.SavedNetwork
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
                val initialRuntime =
                    if (app.isContainerInitialized && app.container.isVpnControllerInitialized) {
                        app.container.vpnController.tileRuntimeContext.value
                    } else {
                        TileRuntimeContext()
                    }
                update(resolveQuickTileViewState(initialRuntime, emptyList(), networksLoaded = false))
                val container = app.container
                // 已手动添加磁贴的老用户在升级后首次展开快捷设置时自动同步标记
                if (!container.settingsRepository.settings
                        .first()
                        .quickTileAdded
                ) {
                    container.settingsRepository.setQuickTileAdded(true)
                }
                val runtimeFlow =
                    if (container.isVpnControllerInitialized) {
                        container.vpnController.tileRuntimeContext
                    } else {
                        container.vpnControllerInitialized.flatMapLatest { initialized ->
                            if (initialized || container.isVpnControllerInitialized) {
                                container.vpnController.tileRuntimeContext
                            } else {
                                flowOf(TileRuntimeContext())
                            }
                        }
                    }
                combine(
                    runtimeFlow,
                    container.networksRepository.networks,
                ) { runtime, networks ->
                    resolveQuickTileViewState(runtime, networks)
                }.distinctUntilChanged()
                    .collect { viewState -> update(viewState) }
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
            val settings = container.settingsRepository.settings.first()
            if (settings.appLockEnabled &&
                settings.lockQuickControls &&
                container.appLockManager.shouldBlockQuickControl(settings)
            ) {
                Log.d(TAG, "onClick: blocked by app lock quick-control guard")
                val unlockIntent =
                    Intent(this@QuickSettingsTileService, MainActivity::class.java).apply {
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
                val launchIntent =
                    Intent(this@QuickSettingsTileService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                startActivityAndCollapseCompat(
                    intent = launchIntent,
                    requestCode = OPEN_APP_REQUEST_CODE,
                    failureLogMessage = "拉起应用勾选网络失败",
                )
                mainHandler.post {
                    Toast.makeText(applicationContext, R.string.tile_no_network, Toast.LENGTH_SHORT).show()
                }
                update(resolveQuickTileViewState(TileRuntimeContext(), emptyList()))
                return@launch
            }
            val controller = existingController ?: container.vpnController
            val preconditionError = controller.checkStartPreconditions(enabled)
            if (preconditionError != null) {
                Log.d(TAG, "启动取消：$preconditionError")
                mainHandler.post {
                    Toast.makeText(applicationContext, preconditionError, Toast.LENGTH_LONG).show()
                }
                update(resolveQuickTileViewState(TileRuntimeContext(), enabled))
                return@launch
            }
            // VPN 被其他应用抢占或授权被回收后 establish 会静默失败，而磁贴弹不了系统授权框：
            // 转交内部跳板 VpnGrantTrampolineActivity 申请授权、通过后自动启动服务（仅引擎模式无需授权）
            val vpnEnabled = settings.enableVpn
            if (vpnEnabled && controller.needsPermission() != null) {
                requestPermissionInApp()
            } else {
                update(
                    resolveQuickTileViewState(
                        TileRuntimeContext(lifecycleState = ServiceLifecycleState.Starting),
                        enabled,
                    ),
                )
                controller.startService(enabled).onFailure { err ->
                    mainHandler.post {
                        Toast
                            .makeText(
                                applicationContext,
                                err.message ?: getString(R.string.editor_err_start_failed),
                                Toast.LENGTH_LONG,
                            ).show()
                    }
                    update(resolveQuickTileViewState(TileRuntimeContext(), enabled))
                }
            }
        }
    }

    /** 拉起内部授权跳板申请系统 VPN 授权，通过后自动继续启动服务。 */
    private fun requestPermissionInApp() {
        startActivityAndCollapseCompat(
            intent = VpnGrantTrampolineActivity.createIntent(this),
            requestCode = VPN_GRANT_REQUEST_CODE,
            failureLogMessage = "拉起应用申请 VPN 授权失败",
        )
        mainHandler.post {
            Toast.makeText(applicationContext, R.string.tile_need_vpn_permission, Toast.LENGTH_LONG).show()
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

    /** 根据纯视图模型刷新磁贴状态、标题、副标题与无障碍描述。 */
    private fun update(viewState: QuickTileViewState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            // qsTile 的读写与 updateTile() 必须在主线程：collect 在 applicationScope
            // （Dispatchers.Default）上跑，非主线程时转发回主线程再改磁贴。
            mainHandler.post { update(viewState) }
            return
        }
        val tile = qsTile ?: return
        val defaultLabel = getString(R.string.tile_label)
        val label =
            when {
                viewState.networkCount == 1 && !viewState.singleNetworkName.isNullOrBlank() -> {
                    viewState.singleNetworkName
                }

                viewState.networkCount > 1 -> {
                    resources.getQuantityString(
                        R.plurals.tile_label_multi_networks,
                        viewState.networkCount,
                        viewState.networkCount,
                    )
                }

                else -> {
                    defaultLabel
                }
            }
        val statusText =
            if (viewState.status == QuickTileStatus.RUNNING && viewState.exitNodeLabel != null) {
                getString(R.string.tile_subtitle_exit_node, viewState.exitNodeLabel)
            } else {
                getString(
                    when (viewState.status) {
                        QuickTileStatus.RUNNING -> R.string.tile_subtitle_active
                        QuickTileStatus.STARTING -> R.string.tile_subtitle_starting
                        QuickTileStatus.OFFLINE -> R.string.tile_subtitle_offline
                        QuickTileStatus.SLEEPING -> R.string.tile_subtitle_sleeping
                        QuickTileStatus.NO_NETWORK -> R.string.tile_subtitle_no_network
                        QuickTileStatus.OFF -> R.string.tile_subtitle_inactive
                    },
                )
            }

        tile.state =
            if (viewState.active) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
        tile.label = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = statusText
        }
        tile.contentDescription =
            if (label == defaultLabel) {
                getString(R.string.tile_cd_summary, label, statusText)
            } else {
                getString(R.string.tile_cd_network_summary, label, statusText)
            }
        tile.updateTile()
    }

    companion object {
        private const val TAG = "QuickSettingsTile"
        private const val VPN_GRANT_REQUEST_CODE = 1002
        private const val OPEN_APP_REQUEST_CODE = 1003
    }
}

internal enum class QuickTileStatus {
    NO_NETWORK,
    OFF,
    STARTING,
    RUNNING,
    OFFLINE,
    SLEEPING,
}

internal data class QuickTileViewState(
    val active: Boolean,
    val status: QuickTileStatus,
    val networkCount: Int,
    val singleNetworkName: String?,
    val exitNodeLabel: String?,
)

internal fun resolveQuickTileViewState(
    runtime: TileRuntimeContext,
    savedNetworks: List<SavedNetwork>,
    networksLoaded: Boolean = true,
): QuickTileViewState {
    val enabledNetworks = savedNetworks.filter { it.enabled }
    val active = runtime.lifecycleState == ServiceLifecycleState.Running && !runtime.isSleeping
    val status =
        when {
            runtime.lifecycleState == ServiceLifecycleState.Stopped -> {
                if (networksLoaded && enabledNetworks.isEmpty()) {
                    QuickTileStatus.NO_NETWORK
                } else {
                    QuickTileStatus.OFF
                }
            }

            runtime.isSleeping -> {
                QuickTileStatus.SLEEPING
            }

            runtime.lifecycleState == ServiceLifecycleState.Starting -> {
                QuickTileStatus.STARTING
            }

            runtime.lifecycleState == ServiceLifecycleState.Running -> {
                QuickTileStatus.RUNNING
            }

            else -> {
                QuickTileStatus.OFFLINE
            }
        }
    val runtimeNames = runtime.activeNetworkNames
    val (networkCount, singleNetworkName) =
        if (runtime.isServiceActive && runtimeNames.isNotEmpty()) {
            runtimeNames.size to
                runtimeNames
                    .singleOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
        } else {
            enabledNetworks.size to
                enabledNetworks
                    .singleOrNull()
                    ?.config
                    ?.networkName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
        }
    val exitNodeLabel =
        if (status == QuickTileStatus.RUNNING) {
            runtime.activeExitNodeLabel
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    return QuickTileViewState(
        active = active,
        status = status,
        networkCount = networkCount,
        singleNetworkName = singleNetworkName,
        exitNodeLabel = exitNodeLabel,
    )
}
