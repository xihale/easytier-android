package com.easytier.android.core.vpn

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.annotation.StringRes
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.clash.ParsedCidr
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.util.runIgnoringExceptions
import com.easytier.jni.EasyTierJNI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/**
 * Android 系统「始终开启 VPN」与「阻止无 VPN 连接（锁死）」的实时状态快照。
 *
 * 注意：Android 仅在 API 29+ 且 [EasyTierVpnService] 处于活跃实例状态时提供
 * `VpnService.isAlwaysOn()` 与 `VpnService.isLockdownEnabled()`，因此 API < 29
 * 或服务未运行时必须区分回退状态，绝不能误报为「已关闭」。
 */
sealed interface AlwaysOnVpnStatus {
    data object UnsupportedApi : AlwaysOnVpnStatus

    data object ServiceInactive : AlwaysOnVpnStatus

    data class Live(
        val isAlwaysOn: Boolean,
        val isLockdownEnabled: Boolean,
    ) : AlwaysOnVpnStatus
}

/**
 * EasyTier VPN 前台服务。
 *
 * 职责：
 * 1. 按 [VpnController] 规划的 [TunSpec] 建立或热更新系统 TUN 接口
 * 2. 将新 TUN fd 原子切换至 Rust 核心（setTunFd）后再回收旧 fd，消除切网/加路由断流空窗
 *
 * 注：
 * - 已移除独立 3s JNI 轮询协程，统一由 [EasyTierEngine] 自适应轮询 + [VpnController] 差量下发驱动，
 *   消除后台双重唤醒与重复 pbjson 反序列化。
 * - Wi-Fi MulticastLock 已统一由 [NetworkConnectivityMonitor] 按需脉冲调度，不再常驻持锁。
 */
class EasyTierVpnService : VpnService() {
    private var vpnInterface: ParcelFileDescriptor? = null
    private var appliedSpec: TunSpec? = null
    private var appliedActiveNetworkNames: List<String> = emptyList()
    private var appliedExitNodeLabel: String? = null
    private var appliedSessionStartMs: Long? = null
    private var appliedTrafficSummary: String? = null
    private var notificationMetadataVersion: Long = 0L
    private val fdLock = Any()
    private val networkCallbackLock = Any()
    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var activePhysicalNetwork: Network? = null
    private var appliedUnderlyingState: AppliedUnderlyingState = AppliedUnderlyingState.Unset
    private var underlyingStateEpoch: Long = 0L
    private val tunMutex = Mutex()

    @Volatile
    private var applyJob: Job? = null
    private var recoveryJob: Job? = null
    private var reconnectJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var teardownExecutor: Executor = defaultTeardownExecutor

    @Volatile
    private var stopped = false

    @Volatile
    private var inForeground = false

    @Volatile
    private var reconnectingNotificationVisible = false

    internal var vpnControllerProvider: () -> VpnController? = {
        runCatching { EasyTierApp.get().container.vpnController }.getOrNull()
    }

    internal var reconnectRunner: (suspend (VpnController?) -> ReconnectOutcome)? = null

    private val notificationPendingIntents by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OngoingNotificationPendingIntents.create(
            context = this,
            stopActionIntent = Intent(this, EasyTierVpnService::class.java).setAction(ACTION_STOP),
            reconnectActionIntent = Intent(this, EasyTierVpnService::class.java).setAction(ACTION_RECONNECT),
        )
    }

    override fun onCreate() {
        super.onCreate()
        activeServiceRef.set(WeakReference(this))
        createNotificationChannel(
            channelId = CHANNEL_ID,
            nameRes = R.string.vpn_channel_name,
            descriptionRes = R.string.vpn_channel_desc,
        )
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // 通知栏停止：停 TUN + 停全部网络实例（服务与网络一起关）
                reconnectJob?.cancel()
                reconnectJob = null
                enterForeground(getString(R.string.vpn_state_stopping))
                startGate.clearPendingStart()
                stopVpn()
                stopAllExternally(TAG)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_TUN -> {
                // 仅关 TUN 与前台服务，不动核心实例（服务/网络解耦）
                reconnectJob?.cancel()
                reconnectJob = null
                enterForeground(getString(R.string.vpn_state_stopping))
                startGate.clearPendingStart()
                stopVpn()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RECONNECT -> {
                Log.i(TAG, "收到通知栏重连指令")
                if (reconnectJob?.isActive == true) {
                    enterForeground(
                        text = getString(R.string.vpn_state_reconnecting),
                        isReconnecting = true,
                    )
                    return START_STICKY
                }
                var previousSessionStartMs: Long? = null
                var previousTrafficSummary: String? = null
                synchronized(fdLock) {
                    previousSessionStartMs = appliedSessionStartMs
                    previousTrafficSummary = appliedTrafficSummary
                    appliedSessionStartMs = null
                    appliedTrafficSummary = null
                }
                enterForeground(
                    text = getString(R.string.vpn_state_reconnecting),
                    isReconnecting = true,
                )
                reconnectJob =
                    scope.launch {
                        val controller = vpnControllerProvider()
                        val result = runCatching { executeReconnect(controller) }
                        if (stopped || !isActive) return@launch
                        result
                            .onSuccess { outcome ->
                                handleReconnectOutcome(
                                    outcome = outcome,
                                    controller = controller,
                                    previousSessionStartMs = previousSessionStartMs,
                                    previousTrafficSummary = previousTrafficSummary,
                                )
                            }.onFailure { err ->
                                if (err is CancellationException) throw err
                                Log.w(TAG, "通知栏重连失败: ${err.message}", err)
                                handleReconnectFailure(controller)
                            }
                    }
                return START_STICKY
            }
        }
        if (startGate.consumePendingStop()) {
            enterForeground(getString(R.string.vpn_state_stopping))
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_UPDATE_NOTIFICATION) {
            val activeNetworkNamesRaw = intent.getStringArrayListExtra(EXTRA_ACTIVE_NETWORK_NAMES).orEmpty()
            val exitNodeLabel = normalizeExitNodeLabel(intent.getStringExtra(EXTRA_EXIT_NODE_LABEL))
            val sessionStartMs = extractSessionStartMs(intent)
            val hasTrafficExtra = intent.hasExtra(EXTRA_TRAFFIC_SUMMARY)
            val trafficSummary = normalizeTrafficSummary(intent.getStringExtra(EXTRA_TRAFFIC_SUMMARY))
            val rawDisplayName = intent.getStringExtra(EXTRA_DISPLAY_NAME)?.takeIf { it.isNotBlank() }
            var resolvedDisplayName = rawDisplayName.orEmpty()
            var targetActiveNetworkNames = emptyList<String>()
            var resolvedSessionStartMs: Long? = null
            var resolvedTrafficSummary: String? = null
            val hasActiveTunOrApply =
                synchronized(fdLock) {
                    if (resolvedDisplayName.isEmpty()) {
                        resolvedDisplayName = appliedSpec?.displayName.orEmpty()
                    }
                    targetActiveNetworkNames =
                        normalizeActiveNetworkNames(
                            activeNetworkNames = activeNetworkNamesRaw,
                            fallbackInstanceName = resolvedDisplayName,
                        )
                    val active = !stopped && (vpnInterface != null || applyJob?.isActive == true)
                    if (active) {
                        appliedActiveNetworkNames = targetActiveNetworkNames
                        appliedExitNodeLabel = exitNodeLabel
                        if (sessionStartMs != null) {
                            appliedSessionStartMs = sessionStartMs
                        }
                        if (hasTrafficExtra) {
                            appliedTrafficSummary = trafficSummary
                        }
                        resolvedSessionStartMs = appliedSessionStartMs
                        resolvedTrafficSummary = appliedTrafficSummary
                        notificationMetadataVersion++
                    }
                    active
                }
            if (!hasActiveTunOrApply) {
                enterForeground(getString(R.string.vpn_state_stopping))
                stopSelf()
                return START_NOT_STICKY
            }
            enterForeground(
                text =
                    formatRunningNotificationText(
                        activeNetworkNames = targetActiveNetworkNames,
                        fallbackInstanceName = resolvedDisplayName,
                        exitNodeLabel = exitNodeLabel,
                        trafficSummary = resolvedTrafficSummary,
                    ),
                sessionStartWallClockMs = resolvedSessionStartMs,
                includeReconnectAction = true,
            )
            return START_STICKY
        }

        val name = intent?.getStringExtra(EXTRA_INSTANCE_NAME)
        val displayName =
            intent?.getStringExtra(EXTRA_DISPLAY_NAME)?.takeIf { it.isNotBlank() }
                ?: name
        val activeNetworkNamesRaw = intent?.getStringArrayListExtra(EXTRA_ACTIVE_NETWORK_NAMES).orEmpty()
        val exitNodeLabel = normalizeExitNodeLabel(intent?.getStringExtra(EXTRA_EXIT_NODE_LABEL))
        val sessionStartMs = extractSessionStartMs(intent)
        val hasTrafficExtra = intent?.hasExtra(EXTRA_TRAFFIC_SUMMARY) == true
        val trafficSummary = normalizeTrafficSummary(intent?.getStringExtra(EXTRA_TRAFFIC_SUMMARY))
        val ipv4 = intent?.getStringExtra(EXTRA_IPV4)
        val routes =
            extractRoutesFromIntent(intent) { invalidCidr ->
                val msg = "跳过无效路由: $invalidCidr"
                Log.w(TAG, msg)
                logDiagnosticW(msg)
            }
        val magicDns = intent?.getBooleanExtra(EXTRA_MAGIC_DNS, false) ?: false
        val dnsZone = intent?.getStringExtra(EXTRA_DNS_ZONE)
        val mtu =
            intent?.getIntExtra(EXTRA_MTU, TunRoutePlanner.DEFAULT_MTU)
                ?: TunRoutePlanner.DEFAULT_MTU
        val splitModeRaw = intent?.getStringExtra(EXTRA_SPLIT_TUNNEL_MODE)
        val splitAppsRaw = intent?.getStringArrayListExtra(EXTRA_SPLIT_TUNNEL_APPS).orEmpty()
        val (splitMode, splitApps) =
            TunRoutePlanner.normalizeSplitTunnel(
                mode = SplitTunnelMode.fromWireValue(splitModeRaw),
                apps = splitAppsRaw,
                selfPackageName = packageName,
            )

        if (name == null || ipv4 == null) {
            val action = intent?.action
            val isAlwaysOnIntent = action == SERVICE_INTERFACE
            val isSystemOrRecover = intent == null || isAlwaysOnIntent || action == ACTION_RECOVER
            if (!isSystemOrRecover) {
                Log.w(TAG, "缺少必要参数，停止 VPN 服务 (action=$action)")
                enterForeground(getString(R.string.vpn_state_starting))
                stopSelf()
                return START_NOT_STICKY
            }
            var activeSpec: TunSpec? = null
            var activeNames: List<String> = emptyList()
            var activeExitNodeLabel: String? = null
            var activeSessionStartMs: Long? = null
            var activeTrafficSummary: String? = null
            synchronized(fdLock) {
                if (vpnInterface != null) {
                    activeSpec = appliedSpec
                    activeNames = appliedActiveNetworkNames
                    activeExitNodeLabel = appliedExitNodeLabel
                    activeSessionStartMs = appliedSessionStartMs
                    activeTrafficSummary = appliedTrafficSummary
                }
            }
            val controller = runCatching { EasyTierApp.get().container.vpnController }.getOrNull()
            val alreadyRunning = controller?.serviceRunning?.value ?: false
            if (alreadyRunning && activeSpec != null) {
                enterForeground(
                    text =
                        formatRunningNotificationText(
                            activeNetworkNames = activeNames,
                            fallbackInstanceName = activeSpec!!.displayName,
                            exitNodeLabel = activeExitNodeLabel,
                            trafficSummary = activeTrafficSummary,
                        ),
                    sessionStartWallClockMs = activeSessionStartMs ?: controller?.currentSessionStartWallClockMs(),
                    includeReconnectAction = true,
                )
                return START_STICKY
            }
            stopped = false
            enterForeground(getString(R.string.vpn_state_starting))
            recoveryJob?.cancel()
            recoveryJob =
                scope.launch {
                    val recovered =
                        runCatching {
                            EasyTierApp.get().container.vpnController.recoverFromSystemRestart(
                                isAlwaysOnVpn = isAlwaysOnIntent,
                            )
                        }.getOrDefault(false)
                    if (!recovered && !stopped) {
                        Log.i(TAG, "无需恢复 VPN 服务，退场停止")
                        stopVpn()
                        stopSelf()
                    }
                }
            return START_STICKY
        }

        recoveryJob?.cancel()
        recoveryJob = null

        val targetSpec =
            TunSpec(
                instanceName = name,
                ipv4Cidr = ipv4,
                routes = routes,
                magicDns = magicDns,
                dnsZone = dnsZone,
                mtu = mtu.coerceIn(TunRoutePlanner.MIN_MTU, TunRoutePlanner.MAX_MTU),
                splitTunnelMode = splitMode,
                splitTunnelApps = splitApps,
                displayName = displayName ?: name,
            )
        val targetActiveNetworkNames =
            normalizeActiveNetworkNames(
                activeNetworkNames = activeNetworkNamesRaw,
                fallbackInstanceName = targetSpec.displayName,
            )
        // 服务已建立相同规格 TUN 且处于前台运行时，仅在活跃网络名称、出口节点、计时起点或流量摘要变更时刷新通知，避免重建 TUN
        var notificationChanged = false
        var resolvedSessionStartMs: Long? = null
        var resolvedTrafficSummary: String? = null
        val alreadyApplied =
            synchronized(fdLock) {
                if (!stopped && vpnInterface != null && appliedSpec == targetSpec) {
                    if (appliedActiveNetworkNames != targetActiveNetworkNames) {
                        appliedActiveNetworkNames = targetActiveNetworkNames
                        notificationChanged = true
                    }
                    if (appliedExitNodeLabel != exitNodeLabel) {
                        appliedExitNodeLabel = exitNodeLabel
                        notificationChanged = true
                    }
                    if (sessionStartMs != null && appliedSessionStartMs != sessionStartMs) {
                        appliedSessionStartMs = sessionStartMs
                        notificationChanged = true
                    }
                    if (hasTrafficExtra && appliedTrafficSummary != trafficSummary) {
                        appliedTrafficSummary = trafficSummary
                        notificationChanged = true
                    }
                    resolvedSessionStartMs = appliedSessionStartMs
                    resolvedTrafficSummary = appliedTrafficSummary
                    true
                } else {
                    if (sessionStartMs != null) {
                        appliedSessionStartMs = sessionStartMs
                    }
                    if (hasTrafficExtra) {
                        appliedTrafficSummary = trafficSummary
                    }
                    resolvedSessionStartMs = appliedSessionStartMs
                    resolvedTrafficSummary = appliedTrafficSummary
                    false
                }
            }
        if (alreadyApplied) {
            if (notificationChanged) {
                enterForeground(
                    text =
                        formatRunningNotificationText(
                            activeNetworkNames = targetActiveNetworkNames,
                            fallbackInstanceName = targetSpec.displayName,
                            exitNodeLabel = exitNodeLabel,
                            trafficSummary = resolvedTrafficSummary,
                        ),
                    sessionStartWallClockMs = resolvedSessionStartMs,
                    includeReconnectAction = true,
                )
            }
            return START_STICKY
        }

        stopped = false
        enterForeground(
            text =
                formatRunningNotificationText(
                    activeNetworkNames = targetActiveNetworkNames,
                    fallbackInstanceName = targetSpec.displayName,
                    exitNodeLabel = exitNodeLabel,
                    trafficSummary = resolvedTrafficSummary,
                ),
            sessionStartWallClockMs = resolvedSessionStartMs,
            includeReconnectAction = true,
        )

        val metadataVersionAtLaunch =
            synchronized(fdLock) {
                notificationMetadataVersion++
                notificationMetadataVersion
            }
        applyJob?.cancel()
        applyJob =
            scope.launch {
                tunMutex.withLock {
                    if (stopped || !isActive) return@withLock
                    val alreadyApplied =
                        synchronized(fdLock) {
                            if (vpnInterface != null && appliedSpec == targetSpec) {
                                if (notificationMetadataVersion == metadataVersionAtLaunch) {
                                    appliedActiveNetworkNames = targetActiveNetworkNames
                                    appliedExitNodeLabel = exitNodeLabel
                                }
                                true
                            } else {
                                false
                            }
                        }
                    if (alreadyApplied) {
                        return@withLock
                    }
                    runCatching {
                        establish(
                            spec = targetSpec,
                            activeNetworkNames = targetActiveNetworkNames,
                            exitNodeLabel = exitNodeLabel,
                            metadataVersionAtLaunch = metadataVersionAtLaunch,
                        )
                    }.onFailure { err ->
                        if (err is CancellationException || stopped || !isActive) return@onFailure
                        handleEstablishFailure(err)
                    }
                }
            }
        return START_STICKY
    }

    private suspend fun executeReconnect(controller: VpnController?): ReconnectOutcome {
        val override = reconnectRunner
        if (override != null) {
            return override(controller)
        }
        return (controller ?: EasyTierApp.get().container.vpnController).reconnectRunningNetworks()
    }

    private suspend fun handleReconnectOutcome(
        outcome: ReconnectOutcome,
        controller: VpnController?,
        previousSessionStartMs: Long?,
        previousTrafficSummary: String?,
    ) {
        when (outcome) {
            ReconnectOutcome.Reconnected -> {
                if (reconnectingNotificationVisible) {
                    restoreNotificationAfterReconnect(
                        controller = controller,
                        previousSessionStartMs = null,
                        previousTrafficSummary = null,
                    )
                }
            }

            ReconnectOutcome.AlreadyInFlight -> {
                if (reconnectingNotificationVisible) {
                    restoreNotificationAfterReconnect(
                        controller = controller,
                        previousSessionStartMs = previousSessionStartMs,
                        previousTrafficSummary = previousTrafficSummary,
                    )
                }
            }

            ReconnectOutcome.SkippedInactiveOrSleeping -> {
                if (controller != null && !controller.serviceRunning.value) {
                    stopVpn()
                    stopSelf()
                } else if (controller != null && controller.isSleeping.value) {
                    enterForeground(getString(controller.currentSleepNotificationTextRes()))
                } else {
                    restoreNotificationAfterReconnect(
                        controller = controller,
                        previousSessionStartMs = previousSessionStartMs,
                        previousTrafficSummary = previousTrafficSummary,
                    )
                }
            }

            ReconnectOutcome.NoRunningNetworks -> {
                if (controller != null && !controller.serviceRunning.value) {
                    stopVpn()
                    stopSelf()
                } else if (controller != null && controller.isSleeping.value) {
                    enterForeground(getString(controller.currentSleepNotificationTextRes()))
                } else {
                    restoreNotificationAfterReconnect(
                        controller = controller,
                        previousSessionStartMs = previousSessionStartMs,
                        previousTrafficSummary = previousTrafficSummary,
                    )
                }
            }

            ReconnectOutcome.Failed -> {
                handleReconnectFailure(controller)
            }
        }
    }

    private fun handleReconnectFailure(controller: VpnController?) {
        if (controller != null && !controller.serviceRunning.value) {
            stopVpn()
            stopSelf()
            return
        }
        enterForeground(
            text = getString(R.string.vpn_state_reconnect_failed),
            includeReconnectAction = true,
        )
    }

    private suspend fun restoreNotificationAfterReconnect(
        controller: VpnController?,
        previousSessionStartMs: Long?,
        previousTrafficSummary: String?,
    ) {
        if (controller != null) {
            if (!controller.serviceRunning.value) {
                stopVpn()
                stopSelf()
                return
            }
            if (controller.isSleeping.value) {
                enterForeground(getString(controller.currentSleepNotificationTextRes()))
                return
            }
            if (controller.restoreActiveVpnNotification()) {
                return
            }
        }
        var activeSpec: TunSpec? = null
        var activeNames: List<String> = emptyList()
        var activeExitNodeLabel: String? = null
        var resolvedSessionStartMs: Long? = null
        var resolvedTrafficSummary: String? = null
        synchronized(fdLock) {
            if (appliedSessionStartMs == null) {
                appliedSessionStartMs = previousSessionStartMs ?: controller?.currentSessionStartWallClockMs()
            }
            if (appliedTrafficSummary == null && previousTrafficSummary != null) {
                appliedTrafficSummary = previousTrafficSummary
            }
            if (!stopped && vpnInterface != null) {
                activeSpec = appliedSpec
                activeNames = appliedActiveNetworkNames
                activeExitNodeLabel = appliedExitNodeLabel
                resolvedSessionStartMs = appliedSessionStartMs
                resolvedTrafficSummary = appliedTrafficSummary
            }
        }
        val spec = activeSpec
        if (spec != null) {
            enterForeground(
                text =
                    formatRunningNotificationText(
                        activeNetworkNames = activeNames,
                        fallbackInstanceName = spec.displayName,
                        exitNodeLabel = activeExitNodeLabel,
                        trafficSummary = resolvedTrafficSummary,
                    ),
                sessionStartWallClockMs = resolvedSessionStartMs,
                includeReconnectAction = true,
            )
        } else {
            enterForeground(
                text = getString(R.string.vpn_state_starting),
                includeReconnectAction = true,
            )
        }
    }

    private fun enterForeground(
        text: String,
        sessionStartWallClockMs: Long? = null,
        includeReconnectAction: Boolean = false,
        isReconnecting: Boolean = false,
    ) {
        val entered =
            safeStartForeground(
                gate = startGate,
                notificationId = NOTIFICATION_ID,
                notification =
                    buildOngoingNotification(
                        channelId = CHANNEL_ID,
                        text = text,
                        pendingIntents = notificationPendingIntents,
                        sessionStartWallClockMs = sessionStartWallClockMs,
                        includeReconnectAction = includeReconnectAction,
                    ),
                logTag = TAG,
            )
        reconnectingNotificationVisible = isReconnecting
        if (entered && !stopped) {
            inForeground = true
        }
    }

    private fun tryUpdateNotificationInPlace(
        displayName: String,
        activeNetworkNames: List<String>,
        exitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        hasTrafficSummary: Boolean,
        trafficSummary: String?,
    ): Boolean {
        if (!inForeground || stopped || startGate.hasPendingStart()) return false
        val rawDisplayName = displayName.takeIf { it.isNotBlank() }
        var resolvedDisplayName = rawDisplayName.orEmpty()
        var targetActiveNetworkNames = emptyList<String>()
        var resolvedSessionStartMs: Long? = null
        var resolvedTrafficSummary: String? = null
        val updated =
            synchronized(fdLock) {
                if (!inForeground || stopped || startGate.hasPendingStart()) return@synchronized false
                val active = vpnInterface != null || applyJob?.isActive == true
                if (!active) return@synchronized false
                if (resolvedDisplayName.isEmpty()) {
                    resolvedDisplayName = appliedSpec?.displayName.orEmpty()
                }
                targetActiveNetworkNames =
                    normalizeActiveNetworkNames(
                        activeNetworkNames = activeNetworkNames,
                        fallbackInstanceName = resolvedDisplayName,
                    )
                appliedActiveNetworkNames = targetActiveNetworkNames
                appliedExitNodeLabel = exitNodeLabel
                if (sessionStartWallClockMs != null) {
                    appliedSessionStartMs = sessionStartWallClockMs
                }
                if (hasTrafficSummary) {
                    appliedTrafficSummary = trafficSummary
                }
                resolvedSessionStartMs = appliedSessionStartMs
                resolvedTrafficSummary = appliedTrafficSummary
                notificationMetadataVersion++
                true
            }
        if (!updated) return false
        val notification =
            buildOngoingNotification(
                channelId = CHANNEL_ID,
                text =
                    formatRunningNotificationText(
                        activeNetworkNames = targetActiveNetworkNames,
                        fallbackInstanceName = resolvedDisplayName,
                        exitNodeLabel = exitNodeLabel,
                        trafficSummary = resolvedTrafficSummary,
                    ),
                pendingIntents = notificationPendingIntents,
                sessionStartWallClockMs = resolvedSessionStartMs,
                includeReconnectAction = true,
            )
        return postNotificationInPlace(
            notificationId = NOTIFICATION_ID,
            notification = notification,
            logTag = TAG,
        ).also { posted ->
            if (posted) {
                reconnectingNotificationVisible = false
            }
        }
    }

    internal fun formatRunningNotificationText(
        activeNetworkNames: Collection<String>,
        fallbackInstanceName: String,
        exitNodeLabel: String? = null,
        trafficSummary: String? = null,
    ): String {
        val names = normalizeActiveNetworkNames(activeNetworkNames, fallbackInstanceName).joinToString(", ")
        val normalizedExitNode = normalizeExitNodeLabel(exitNodeLabel)
        val base =
            if (normalizedExitNode != null) {
                getString(R.string.vpn_state_running_exit_node, names, normalizedExitNode)
            } else {
                getString(R.string.vpn_state_running, names)
            }
        val normalizedTraffic = normalizeTrafficSummary(trafficSummary)
        return if (normalizedTraffic != null) "$base\n$normalizedTraffic" else base
    }

    private suspend fun establish(
        spec: TunSpec,
        activeNetworkNames: List<String>,
        exitNodeLabel: String?,
        metadataVersionAtLaunch: Long,
    ) {
        if (stopped || !currentCoroutineContext().isActive) return
        val (ip, prefix) = splitCidr(spec.ipv4Cidr, 24)
        val builder =
            Builder()
                .setSession("EasyTier")
                .setConfigureIntent(createConfigureIntent(this))
                .setBlocking(false)
                .setMtu(spec.mtu)
                .addAddress(ip, prefix)

        if (spec.magicDns) {
            // Magic DNS：核心在 TUN 数据面应答发往 fake IP 的查询（不监听 53 端口），
            // 路由 + 系统 DNS 都指向它；普通域名由核心转发配置的上游（DoT/DoH/UDP）
            builder.addRoute(MAGIC_DNS_FAKE_IP, 32)
            builder.addDnsServer(MAGIC_DNS_FAKE_IP)
            spec.dnsZone?.let { zone ->
                runCatching { builder.addSearchDomain(zone) }
                    .onFailure {
                        val msg = "添加 DNS 搜索域失败: ${it.message}"
                        Log.w(TAG, msg)
                        logDiagnosticW(msg)
                    }
            }
        }
        // 关闭 Magic DNS 时不调用 addDnsServer：Android 分流模式下会自动沿用底层物理网络
        // 原生 DNS（及系统私人 DNS），避免劫持局域网/公司内网域名、Wi-Fi 认证页或跨区 CDN。

        // 与官方 TauriVpnService 对齐：给 TUN 一个 ULA IPv6 地址，避免核心 IPv6 路径无接口。
        runCatching { builder.addAddress("fd00::1", 128) }
            .onFailure {
                val msg = "添加 IPv6 地址失败: ${it.message}"
                Log.w(TAG, msg)
                logDiagnosticW(msg)
            }

        val defaultNetworkCallbackActive = registerDefaultNetworkCallbackIfNeeded()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(resolveMeteredForBuilder(defaultNetworkCallbackActive))
        }

        // 分应用代理规则：Android VpnService.Builder 禁止混用 addAllowedApplication 与
        // addDisallowedApplication；且必须保证自身包名始终在隧道之外，否则 STUN / 打洞 UDP 会回环。
        applySplitTunnelRules(
            mode = spec.splitTunnelMode,
            apps = spec.splitTunnelApps,
            selfPackageName = packageName,
            addAllowed = { pkg -> builder.addAllowedApplication(pkg) },
            addDisallowed = { pkg -> builder.addDisallowedApplication(pkg) },
            onPackageNotFound = { pkg, err ->
                Log.w(TAG, "跳过已卸载或不存在的应用 $pkg: ${err.message}")
            },
            onSelfRuleError = { err ->
                Log.e(TAG, "无法排除自身应用出 VPN，打洞会走隧道", err)
                logDiagnosticE("无法排除自身应用出 VPN，打洞会走隧道", err)
            },
            onRuleError = { pkg, err ->
                Log.w(TAG, "应用分流规则失败 $pkg: ${err.message}")
            },
        )

        spec.routes.forEach { route ->
            if (TunRoutePlanner.isReservedNonRoutableCidr(route)) {
                val msg = "跳过保留或不可路由网段: ${route.format()}"
                Log.w(TAG, msg)
                logDiagnosticW(msg)
                return@forEach
            }
            runCatching {
                builder.addRoute(route.formatNetworkAddress(), route.prefixLen)
            }.onFailure {
                val msg = "无效路由 ${route.format()}: ${it.message}"
                Log.w(TAG, msg)
                logDiagnosticW(msg)
            }
        }

        val newTun =
            builder.establish()
                ?: throw VpnSetupException(
                    reason = VpnSetupFailureReason.PERMISSION_OR_CONFLICT,
                    technicalMessage = "VpnService.Builder.establish() returned null",
                )

        if (stopped || !currentCoroutineContext().isActive) {
            runIgnoringExceptions { newTun.close() }
            return
        }

        val rc = EasyTierJNI.setTunFd(spec.instanceName, newTun.fd)
        if (stopped || !currentCoroutineContext().isActive) {
            runIgnoringExceptions { newTun.close() }
            return
        }
        if (rc != 0) {
            val nativeError = EasyTierJNI.getLastError()
            runIgnoringExceptions { newTun.close() }
            throw VpnSetupException(
                reason = VpnSetupFailureReason.ENGINE_ATTACH_FAILED,
                technicalMessage = "EasyTierJNI.setTunFd failed (rc=$rc): ${nativeError ?: "unknown"}",
            )
        }

        // 先切新 fd 再关旧 fd：消除热更新期间的数据包黑洞与泄漏窗口
        var aborted = false
        val oldTun =
            synchronized(fdLock) {
                if (stopped) {
                    aborted = true
                    null
                } else {
                    val prev = vpnInterface
                    vpnInterface = newTun
                    appliedSpec = spec
                    if (notificationMetadataVersion == metadataVersionAtLaunch) {
                        appliedActiveNetworkNames = activeNetworkNames
                        appliedExitNodeLabel = exitNodeLabel
                    }
                    prev
                }
            }
        if (aborted) {
            runIgnoringExceptions { newTun.close() }
            return
        }
        runIgnoringExceptions { oldTun?.close() }
        syncUnderlyingNetworks()

        val readyMsg =
            "TUN 已就绪: $ip/$prefix, MTU=${spec.mtu}, 路由 ${spec.routes.size} 条" +
                if (spec.magicDns) ", Magic DNS(${spec.dnsZone})" else ""
        Log.i(TAG, readyMsg)
        logDiagnosticI(readyMsg)
    }

    internal fun stopVpn() {
        val old =
            synchronized(fdLock) {
                stopped = true
                inForeground = false
                reconnectingNotificationVisible = false
                appliedSpec = null
                appliedActiveNetworkNames = emptyList()
                appliedExitNodeLabel = null
                appliedSessionStartMs = null
                appliedTrafficSummary = null
                vpnInterface.also { vpnInterface = null }
            }
        val callback = detachDefaultNetworkCallback()
        applyJob?.cancel()
        applyJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        scheduleTeardownCleanup(callback = callback, tunInterface = old)
    }

    private fun connectivityManager(): ConnectivityManager? = runCatching { getSystemService(ConnectivityManager::class.java) }.getOrNull()

    private fun queryActiveNetworkCapabilities(): Triple<ConnectivityManager?, Network?, PhysicalNetworkCapabilities?> {
        val cm = connectivityManager()
        val activeNetwork = runCatching { cm?.activeNetwork }.getOrNull()
        val activeCaps =
            activeNetwork?.let { network ->
                runCatching {
                    inspectNetworkCapabilities(cm?.getNetworkCapabilities(network))
                }.getOrNull()
            }
        return Triple(cm, activeNetwork, activeCaps)
    }

    internal fun resolveMeteredForBuilder(defaultNetworkCallbackActive: Boolean): Boolean {
        if (defaultNetworkCallbackActive) {
            return false
        }
        val (cm, _, activeCaps) = queryActiveNetworkCapabilities()
        val fallbackMetered =
            if (activeCaps == null) {
                runCatching { cm?.isActiveNetworkMetered }.getOrNull()
            } else {
                null
            }
        return resolveBuilderMetered(
            defaultNetworkCallbackActive = false,
            activeCapabilities = activeCaps,
            fallbackActiveNetworkMetered = fallbackMetered,
        )
    }

    private fun hasActiveTun(): Boolean =
        synchronized(fdLock) {
            !stopped && vpnInterface != null
        }

    internal fun registerDefaultNetworkCallbackIfNeeded(): Boolean {
        if (stopped) return false
        val cm = connectivityManager() ?: return false
        val callback =
            synchronized(networkCallbackLock) {
                if (stopped) return false
                if (defaultNetworkCallback != null) return true
                createDefaultNetworkCallback().also { defaultNetworkCallback = it }
            }
        val registered =
            runCatching {
                cm.registerDefaultNetworkCallback(callback)
                true
            }.onFailure { err ->
                val msg = "注册默认网络回调失败，回退静态计费状态: ${err.message}"
                Log.w(TAG, msg)
                logDiagnosticW(msg)
            }.getOrDefault(false)
        if (!registered) {
            synchronized(networkCallbackLock) {
                if (defaultNetworkCallback === callback) {
                    defaultNetworkCallback = null
                }
            }
            return false
        }
        if (stopped) {
            synchronized(networkCallbackLock) {
                if (defaultNetworkCallback === callback) {
                    defaultNetworkCallback = null
                }
            }
            runIgnoringExceptions { cm.unregisterNetworkCallback(callback) }
            return false
        }
        return true
    }

    private fun detachDefaultNetworkCallback(): ConnectivityManager.NetworkCallback? =
        synchronized(networkCallbackLock) {
            activePhysicalNetwork = null
            appliedUnderlyingState = AppliedUnderlyingState.Unset
            underlyingStateEpoch++
            defaultNetworkCallback.also { defaultNetworkCallback = null }
        }

    private fun scheduleTeardownCleanup(
        callback: ConnectivityManager.NetworkCallback?,
        tunInterface: ParcelFileDescriptor?,
    ) {
        if (callback == null && tunInterface == null) return
        val cm = if (callback != null) connectivityManager() else null
        val executor = teardownExecutor
        runCatching {
            executor.execute {
                if (callback != null) {
                    runCatching {
                        cm?.unregisterNetworkCallback(callback)
                    }.onFailure { err ->
                        Log.w(TAG, "注销默认网络回调失败: ${err.message}")
                    }
                }
                if (tunInterface != null) {
                    runCatching {
                        tunInterface.close()
                    }.onFailure { err ->
                        Log.w(TAG, "关闭 TUN 接口失败: ${err.message}")
                    }
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "调度 VPN 资源回收失败: ${err.message}")
        }
    }

    private fun createDefaultNetworkCallback(): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // 等待 onCapabilitiesChanged 携带 NetworkCapabilities 回调再更新底层网络，
                // 避免在 ConnectivityThread 上发起冗余的 getNetworkCapabilities 同步 Binder IPC。
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                handlePhysicalNetworkUpdate(
                    network = network,
                    capabilities = inspectNetworkCapabilities(networkCapabilities),
                    callback = this,
                )
            }

            override fun onLost(network: Network) {
                val epoch =
                    synchronized(networkCallbackLock) {
                        if (stopped || defaultNetworkCallback !== this) return
                        val action = resolveUnderlyingNetworkLoss(activePhysicalNetwork, network)
                        if (action != UnderlyingNetworkAction.SET_EMPTY) return
                        activePhysicalNetwork = null
                        if (!shouldApplyUnderlyingNetwork(appliedUnderlyingState, null)) return
                        underlyingStateEpoch
                    }
                if (hasActiveTun()) {
                    applyUnderlyingNetworks(
                        targetNetwork = null,
                        expectedEpoch = epoch,
                        expectedCallback = this,
                    )
                }
            }
        }

    private fun handlePhysicalNetworkUpdate(
        network: Network,
        capabilities: PhysicalNetworkCapabilities?,
        callback: ConnectivityManager.NetworkCallback,
    ) {
        if (resolveUnderlyingNetworkUpdate(capabilities) != UnderlyingNetworkAction.SET_NETWORK) return
        val epoch =
            synchronized(networkCallbackLock) {
                if (stopped || defaultNetworkCallback !== callback) return
                activePhysicalNetwork = network
                if (!shouldApplyUnderlyingNetwork(appliedUnderlyingState, network)) return
                underlyingStateEpoch
            }
        if (hasActiveTun()) {
            applyUnderlyingNetworks(
                targetNetwork = network,
                expectedEpoch = epoch,
                expectedCallback = callback,
            )
        }
    }

    internal fun syncUnderlyingNetworks() {
        if (!hasActiveTun()) return
        val alreadySynced =
            synchronized(networkCallbackLock) {
                if (stopped) return
                val trackedNetwork = activePhysicalNetwork
                defaultNetworkCallback != null &&
                    trackedNetwork != null &&
                    !shouldApplyUnderlyingNetwork(appliedUnderlyingState, trackedNetwork)
            }
        if (alreadySynced) return
        val (_, activeNetwork, activeCaps) = queryActiveNetworkCapabilities()
        val physicalNetwork =
            if (activeNetwork != null && isPhysicalNetwork(activeCaps)) {
                activeNetwork
            } else {
                null
            }
        val epoch =
            synchronized(networkCallbackLock) {
                if (stopped) return
                activePhysicalNetwork = physicalNetwork
                if (!shouldApplyUnderlyingNetwork(appliedUnderlyingState, physicalNetwork)) return
                underlyingStateEpoch
            }
        if (hasActiveTun()) {
            applyUnderlyingNetworks(
                targetNetwork = physicalNetwork,
                expectedEpoch = epoch,
            )
        }
    }

    private fun applyUnderlyingNetworks(
        targetNetwork: Network?,
        expectedEpoch: Long,
        expectedCallback: ConnectivityManager.NetworkCallback? = null,
    ) {
        val networks = if (targetNetwork != null) arrayOf(targetNetwork) else emptyArray()
        val applied =
            runCatching { setUnderlyingNetworks(networks) }
                .onFailure { err ->
                    Log.w(TAG, "更新 VPN 底层物理网络失败: ${err.message}")
                }.getOrDefault(false)
        if (!applied) return
        synchronized(networkCallbackLock) {
            if (stopped || underlyingStateEpoch != expectedEpoch) return
            if (expectedCallback != null && defaultNetworkCallback !== expectedCallback) return
            if (activePhysicalNetwork == targetNetwork) {
                appliedUnderlyingState = targetUnderlyingState(targetNetwork)
            }
        }
    }

    override fun onRevoke() {
        val msg = "VPN 权限被系统撤销，停止 TUN 与核心实例"
        Log.w(TAG, msg)
        logDiagnosticW(msg)
        stopVpn()
        // VPN 被挤掉即整体收摊：核心实例一起停，进程不留在后台空转、不再阻碍系统休眠
        stopAllExternally(TAG)
        postRevokedNotification()
        stopSelf()
    }

    private fun diagnosticLogStore(): DiagnosticLogStore? = runCatching { EasyTierApp.get().container.diagnosticLogStore }.getOrNull()

    private fun logDiagnosticI(message: String) {
        diagnosticLogStore()?.i(TAG, message)
    }

    private fun logDiagnosticW(message: String) {
        diagnosticLogStore()?.w(TAG, message)
    }

    private fun logDiagnosticE(
        message: String,
        throwable: Throwable? = null,
    ) {
        diagnosticLogStore()?.e(TAG, message, throwable)
    }

    internal fun handleEstablishFailure(err: Throwable) {
        Log.e(TAG, "VPN 建立失败", err)
        logDiagnosticE("VPN 建立失败", err)
        onEstablishFailed(err)
    }

    /**
     * TUN 建立失败（VPN 授权被收回 / 被其他 VPN 占用等）。重置服务状态（磁贴/首页回到
     * 未运行），停掉全部核心实例让进程尽快退场，并发一条可点击授权重试的通知。
     */
    private fun onEstablishFailed(cause: Throwable) {
        stopVpn()
        stopAllExternally(TAG)
        postFailureNotification(cause)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        scheduleTaskRecovery(
            serviceClass = EasyTierVpnService::class.java,
            recoverAction = ACTION_RECOVER,
            requestCode = RECOVER_ALARM_REQUEST_CODE,
            logTag = TAG,
        )
    }

    override fun onDestroy() {
        val current = activeServiceRef.get()
        if (current?.get() === this) {
            activeServiceRef.compareAndSet(current, null)
        }
        startGate.clearPendingStart()
        stopped = true
        inForeground = false
        scope.cancel()
        stopVpn()
        runIgnoringExceptions {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
        super.onDestroy()
    }

    internal fun readLiveAlwaysOnStatus(
        sdkInt: Int = Build.VERSION.SDK_INT,
        readFlags: () -> Pair<Boolean, Boolean> = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                isAlwaysOn to isLockdownEnabled
            } else {
                false to false
            }
        },
    ): AlwaysOnVpnStatus =
        resolveAlwaysOnVpnStatus(
            sdkInt = sdkInt,
            isServiceActive = !stopped,
            readFlags = readFlags,
        )

    // --- 通知 ---

    /** VPN 权限被系统或其他 VPN 撤销时的告警通知：点按重新授权并重连。无通知权限时降级记录告警日志。 */
    internal fun postRevokedNotification() {
        VpnAlertNotifications.postPermissionAlert(
            context = this,
            title = getString(R.string.vpn_revoked_alert_title),
            message = getString(R.string.vpn_revoked_alert_text),
            onLogWarn = { warnMsg ->
                Log.w(TAG, warnMsg)
                logDiagnosticW(warnMsg)
            },
        )
    }

    /** 失败通知：点按按当前模式重试，或通过操作按钮直接查看诊断日志。无通知权限时静默放弃。 */
    internal fun postFailureNotification(cause: Throwable) {
        val reasonMessage = getString(failureMessageRes(classifySetupFailure(cause)))
        VpnAlertNotifications.postFailureAlert(
            context = this,
            title = getString(R.string.vpn_alert_title),
            message = reasonMessage,
            onLogWarn = { msg ->
                Log.w(TAG, msg)
                logDiagnosticW(msg)
            },
        )
    }

    companion object {
        private const val TAG = "EasyTierVpnService"
        private const val CHANNEL_ID = "easytier_vpn"
        internal const val NOTIFICATION_ID = 1

        const val EXTRA_INSTANCE_NAME = "instance_name"
        const val EXTRA_ACTIVE_NETWORK_NAMES = "active_network_names"
        const val EXTRA_EXIT_NODE_LABEL = "exit_node_label"
        const val EXTRA_IPV4 = "ipv4_address"
        const val EXTRA_PROXY_CIDRS = "proxy_cidrs"
        const val EXTRA_PACKED_ROUTES = "packed_routes"
        const val EXTRA_MAGIC_DNS = "magic_dns"
        const val EXTRA_DNS_ZONE = "dns_zone"
        const val EXTRA_MTU = "mtu"
        const val EXTRA_SPLIT_TUNNEL_MODE = "split_tunnel_mode"
        const val EXTRA_SPLIT_TUNNEL_APPS = "split_tunnel_apps"
        const val EXTRA_DISPLAY_NAME = "display_name"
        const val EXTRA_SESSION_START_MS = "session_start_ms"
        const val EXTRA_TRAFFIC_SUMMARY = "traffic_summary"

        /** 核心 Magic DNS 的固定 fake IP（MAGIC_DNS_FAKE_IP），查询由 TUN 数据面拦截应答 */
        private const val MAGIC_DNS_FAKE_IP = "100.100.100.101"
        const val ACTION_STOP = "com.easytier.android.STOP_VPN"
        const val ACTION_STOP_TUN = "com.easytier.android.STOP_VPN_TUN"
        const val ACTION_RECOVER = "com.easytier.android.RECOVER_VPN"
        const val ACTION_RECONNECT = "com.easytier.android.RECONNECT_VPN"
        const val ACTION_UPDATE_NOTIFICATION = "com.easytier.android.UPDATE_VPN_NOTIFICATION"
        private const val RECOVER_ALARM_REQUEST_CODE = 1001
        private const val CONFIGURE_INTENT_REQUEST_CODE = 0

        private val startGate = ForegroundStartGate()
        private val defaultTeardownExecutor: Executor = Dispatchers.IO.limitedParallelism(1).asExecutor()
        private val activeServiceRef = AtomicReference<WeakReference<EasyTierVpnService>?>(null)

        internal fun createConfigureIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context,
                CONFIGURE_INTENT_REQUEST_CODE,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        internal fun resolveAlwaysOnVpnStatus(
            sdkInt: Int,
            isServiceActive: Boolean,
            readFlags: () -> Pair<Boolean, Boolean>,
        ): AlwaysOnVpnStatus {
            if (sdkInt < Build.VERSION_CODES.Q) return AlwaysOnVpnStatus.UnsupportedApi
            if (!isServiceActive) return AlwaysOnVpnStatus.ServiceInactive
            return runCatching {
                val (alwaysOn, lockdown) = readFlags()
                AlwaysOnVpnStatus.Live(
                    isAlwaysOn = alwaysOn,
                    isLockdownEnabled = lockdown,
                )
            }.getOrElse {
                AlwaysOnVpnStatus.ServiceInactive
            }
        }

        fun queryAlwaysOnStatus(sdkInt: Int = Build.VERSION.SDK_INT): AlwaysOnVpnStatus {
            if (sdkInt < Build.VERSION_CODES.Q) return AlwaysOnVpnStatus.UnsupportedApi
            val service = activeServiceRef.get()?.get() ?: return AlwaysOnVpnStatus.ServiceInactive
            return service.readLiveAlwaysOnStatus(sdkInt = sdkInt)
        }

        internal enum class VpnSetupFailureReason {
            PERMISSION_OR_CONFLICT,
            ENGINE_ATTACH_FAILED,
            UNKNOWN,
        }

        internal class VpnSetupException(
            val reason: VpnSetupFailureReason,
            technicalMessage: String,
            cause: Throwable? = null,
        ) : IllegalStateException(technicalMessage, cause)

        internal fun classifySetupFailure(cause: Throwable): VpnSetupFailureReason =
            when (cause) {
                is VpnSetupException -> cause.reason
                is SecurityException -> VpnSetupFailureReason.PERMISSION_OR_CONFLICT
                else -> VpnSetupFailureReason.UNKNOWN
            }

        @StringRes
        internal fun failureMessageRes(reason: VpnSetupFailureReason): Int =
            when (reason) {
                VpnSetupFailureReason.PERMISSION_OR_CONFLICT -> R.string.vpn_alert_reason_permission_or_conflict
                VpnSetupFailureReason.ENGINE_ATTACH_FAILED -> R.string.vpn_alert_reason_engine_attach_failed
                VpnSetupFailureReason.UNKNOWN -> R.string.vpn_alert_reason_unknown
            }

        internal fun normalizeActiveNetworkNames(
            activeNetworkNames: Collection<String>,
            fallbackInstanceName: String,
        ): List<String> {
            val normalized =
                activeNetworkNames
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .toList()
            return normalized.ifEmpty { listOf(fallbackInstanceName) }
        }

        internal fun normalizeExitNodeLabel(exitNodeLabel: String?): String? = exitNodeLabel?.trim()?.takeIf { it.isNotEmpty() }

        internal fun normalizeTrafficSummary(trafficSummary: String?): String? = trafficSummary?.trim()?.takeIf { it.isNotEmpty() }

        internal fun extractSessionStartMs(intent: Intent?): Long? = intent?.getLongExtra(EXTRA_SESSION_START_MS, 0L)?.takeIf { it > 0L }

        /** 按 [TunSpec] 启动或平滑热更新系统 TUN（通过压缩原始数组透传 [ParsedCidr]）。 */
        internal fun start(
            context: Context,
            spec: TunSpec,
            activeNetworkNames: List<String> = listOf(spec.displayName),
            exitNodeLabel: String? = null,
            sessionStartWallClockMs: Long? = null,
            trafficSummary: String? = null,
        ) {
            val normalizedExitNodeLabel = normalizeExitNodeLabel(exitNodeLabel)
            val normalizedTrafficSummary = normalizeTrafficSummary(trafficSummary)
            val intent =
                Intent(context, EasyTierVpnService::class.java)
                    .putExtra(EXTRA_INSTANCE_NAME, spec.instanceName)
                    .putExtra(EXTRA_DISPLAY_NAME, spec.displayName)
                    .putStringArrayListExtra(
                        EXTRA_ACTIVE_NETWORK_NAMES,
                        ArrayList(normalizeActiveNetworkNames(activeNetworkNames, spec.displayName)),
                    ).putExtra(EXTRA_EXIT_NODE_LABEL, normalizedExitNodeLabel)
                    .putExtra(EXTRA_IPV4, spec.ipv4Cidr)
                    .putExtra(EXTRA_MAGIC_DNS, spec.magicDns)
                    .putExtra(EXTRA_DNS_ZONE, spec.dnsZone)
                    .putExtra(EXTRA_MTU, spec.mtu)
                    .putExtra(EXTRA_SPLIT_TUNNEL_MODE, spec.splitTunnelMode.wireValue)
                    .putStringArrayListExtra(EXTRA_SPLIT_TUNNEL_APPS, ArrayList(spec.splitTunnelApps))
                    .putExtra(EXTRA_PACKED_ROUTES, packRoutes(spec.routes))
            if (sessionStartWallClockMs != null && sessionStartWallClockMs > 0L) {
                intent.putExtra(EXTRA_SESSION_START_MS, sessionStartWallClockMs)
            }
            if (normalizedTrafficSummary != null) {
                intent.putExtra(EXTRA_TRAFFIC_SUMMARY, normalizedTrafficSummary)
            }
            startGate.startForegroundService(context, intent) {
                Log.e(TAG, "启动 EasyTierVpnService 失败: ${it.message}", it)
            }
        }

        /** 仅刷新正在运行的前台 VPN 通知文案，不打包路由表与分应用列表。 */
        internal fun updateNotification(
            context: Context,
            displayName: String,
            activeNetworkNames: List<String>,
            exitNodeLabel: String? = null,
            sessionStartWallClockMs: Long? = null,
            trafficSummary: String? = null,
        ) {
            val normalizedActiveNames =
                normalizeActiveNetworkNames(
                    activeNetworkNames = activeNetworkNames,
                    fallbackInstanceName = displayName,
                )
            val normalizedExitNodeLabel = normalizeExitNodeLabel(exitNodeLabel)
            val normalizedTrafficSummary = normalizeTrafficSummary(trafficSummary)
            val normalizedSessionStartMs = sessionStartWallClockMs?.takeIf { it > 0L }
            val activeService = activeServiceRef.get()?.get()
            if (activeService != null &&
                !startGate.hasPendingStart() &&
                activeService.tryUpdateNotificationInPlace(
                    displayName = displayName,
                    activeNetworkNames = normalizedActiveNames,
                    exitNodeLabel = normalizedExitNodeLabel,
                    sessionStartWallClockMs = normalizedSessionStartMs,
                    hasTrafficSummary = normalizedTrafficSummary != null,
                    trafficSummary = normalizedTrafficSummary,
                )
            ) {
                return
            }
            val intent =
                Intent(context, EasyTierVpnService::class.java)
                    .setAction(ACTION_UPDATE_NOTIFICATION)
                    .putExtra(EXTRA_DISPLAY_NAME, displayName)
                    .putStringArrayListExtra(EXTRA_ACTIVE_NETWORK_NAMES, ArrayList(normalizedActiveNames))
                    .putExtra(EXTRA_EXIT_NODE_LABEL, normalizedExitNodeLabel)
            if (normalizedSessionStartMs != null) {
                intent.putExtra(EXTRA_SESSION_START_MS, normalizedSessionStartMs)
            }
            if (normalizedTrafficSummary != null) {
                intent.putExtra(EXTRA_TRAFFIC_SUMMARY, normalizedTrafficSummary)
            }
            startGate.startForegroundService(context, intent) {
                Log.e(TAG, "刷新 EasyTierVpnService 通知失败: ${it.message}", it)
            }
        }

        internal fun packRoutes(routes: List<ParsedCidr>): LongArray = LongArray(routes.size) { routes[it].pack() }

        internal fun unpackRoutes(packed: LongArray): List<ParsedCidr> {
            if (packed.isEmpty()) return emptyList()
            val out = ArrayList<ParsedCidr>(packed.size)
            for (entry in packed) {
                ParsedCidr.unpack(entry)?.let(out::add)
            }
            return out
        }

        internal fun extractRoutesFromIntent(
            intent: Intent?,
            onInvalidLegacyCidr: (String) -> Unit = {},
        ): List<ParsedCidr> {
            if (intent == null) return emptyList()
            val packed = intent.getLongArrayExtra(EXTRA_PACKED_ROUTES)
            if (packed != null) {
                return unpackRoutes(packed)
            }
            val legacyCidrs = intent.getStringArrayListExtra(EXTRA_PROXY_CIDRS) ?: return emptyList()
            if (legacyCidrs.isEmpty()) return emptyList()
            val out = ArrayList<ParsedCidr>(legacyCidrs.size)
            for (rawCidr in legacyCidrs) {
                val parsed = ClashRouteGenerator.parseNormalizedCidr(rawCidr)
                if (parsed == null) {
                    onInvalidLegacyCidr(rawCidr)
                } else {
                    out.add(parsed)
                }
            }
            return out
        }

        /** 便捷启动。 */
        fun start(
            context: Context,
            instanceName: String,
            ipv4Cidr: String,
            proxyCidrs: List<String>,
            magicDns: Boolean = false,
            dnsZone: String? = null,
            mtu: Int = TunRoutePlanner.DEFAULT_MTU,
            splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Off,
            splitTunnelApps: List<String> = emptyList(),
            displayName: String = instanceName,
            activeNetworkNames: List<String> = listOf(displayName),
            exitNodeLabel: String? = null,
        ) {
            val normalizedActiveNames =
                normalizeActiveNetworkNames(
                    activeNetworkNames = activeNetworkNames,
                    fallbackInstanceName = displayName,
                )
            val normalizedExitNodeLabel = normalizeExitNodeLabel(exitNodeLabel)
            val intent =
                Intent(context, EasyTierVpnService::class.java)
                    .putExtra(EXTRA_INSTANCE_NAME, instanceName)
                    .putExtra(EXTRA_DISPLAY_NAME, displayName)
                    .putStringArrayListExtra(EXTRA_ACTIVE_NETWORK_NAMES, ArrayList(normalizedActiveNames))
                    .putExtra(EXTRA_EXIT_NODE_LABEL, normalizedExitNodeLabel)
                    .putExtra(EXTRA_IPV4, ipv4Cidr)
                    .putExtra(EXTRA_MAGIC_DNS, magicDns)
                    .putExtra(EXTRA_DNS_ZONE, dnsZone)
                    .putExtra(EXTRA_MTU, mtu)
                    .putExtra(EXTRA_SPLIT_TUNNEL_MODE, splitTunnelMode.wireValue)
                    .putStringArrayListExtra(EXTRA_SPLIT_TUNNEL_APPS, ArrayList(splitTunnelApps))
                    .putStringArrayListExtra(EXTRA_PROXY_CIDRS, ArrayList(proxyCidrs))
            startGate.startForegroundService(context, intent) {
                Log.e(TAG, "启动 EasyTierVpnService 失败: ${it.message}", it)
            }
        }

        /** 仅关闭 TUN 与前台服务，核心实例不受影响（服务/网络解耦）。 */
        fun stopTun(context: Context) {
            startGate.stopOrDefer(context, Intent(context, EasyTierVpnService::class.java)) {
                Log.w(TAG, "停止 VPN 服务失败: ${it.message}")
            }
        }

        /**
         * 纯逻辑分应用规则下发（无 Android Builder 硬依赖，便于单测）：
         * - 严格互斥：白名单（Include）仅调用 [addAllowed]，黑名单（Exclude）与关闭（Off）仅调用 [addDisallowed]；
         * - 自身包名 [selfPackageName] 永不进入 TUN（白名单中自动剔除，黑名单/关闭模式强制排除）；
         * - 逐包捕获 [PackageManager.NameNotFoundException]，已卸载应用不会阻断 TUN 建立；
         * - 若白名单为空或所选应用均已卸载，安全回退为仅排除自身，避免静默零应用入隧道。
         */
        internal fun applySplitTunnelRules(
            mode: SplitTunnelMode,
            apps: List<String>,
            selfPackageName: String,
            addAllowed: (String) -> Unit,
            addDisallowed: (String) -> Unit,
            onPackageNotFound: (String, PackageManager.NameNotFoundException) -> Unit = { _, _ -> },
            onSelfRuleError: (Throwable) -> Unit = {},
            onRuleError: (String, Throwable) -> Unit = { _, _ -> },
        ) {
            fun disallowSelf() {
                runCatching { addDisallowed(selfPackageName) }
                    .onFailure(onSelfRuleError)
            }

            fun applyPackages(applyRule: (String) -> Unit): Int {
                var appliedCount = 0
                apps
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != selfPackageName }
                    .distinct()
                    .forEach { pkg ->
                        try {
                            applyRule(pkg)
                            appliedCount++
                        } catch (e: PackageManager.NameNotFoundException) {
                            onPackageNotFound(pkg, e)
                        } catch (t: Throwable) {
                            onRuleError(pkg, t)
                        }
                    }
                return appliedCount
            }

            when (mode) {
                SplitTunnelMode.Off -> {
                    disallowSelf()
                }

                SplitTunnelMode.Exclude -> {
                    disallowSelf()
                    applyPackages(addDisallowed)
                }

                SplitTunnelMode.Include -> {
                    if (applyPackages(addAllowed) == 0) {
                        // 白名单为空或所选应用均已卸载：尚未成功调用 addAllowed，安全回退为仅排除自身
                        disallowSelf()
                    }
                }
            }
        }

        internal enum class UnderlyingNetworkAction {
            SET_NETWORK,
            SET_EMPTY,
            IGNORE,
        }

        internal sealed interface AppliedUnderlyingState {
            data object Unset : AppliedUnderlyingState

            data object Empty : AppliedUnderlyingState

            data class Single(
                val network: Any,
            ) : AppliedUnderlyingState
        }

        internal data class PhysicalNetworkCapabilities(
            val hasNotVpn: Boolean,
            val hasNotMetered: Boolean,
        )

        internal fun inspectNetworkCapabilities(capabilities: NetworkCapabilities?): PhysicalNetworkCapabilities? {
            if (capabilities == null) return null
            return PhysicalNetworkCapabilities(
                hasNotVpn = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                hasNotMetered = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            )
        }

        internal fun isPhysicalNetwork(capabilities: PhysicalNetworkCapabilities?): Boolean = capabilities?.hasNotVpn == true

        /**
         * 决定 API 29+ 上 [VpnService.Builder.setMetered] 的布尔参数：
         * - 默认网络回调已注册时固定传 `false`，由系统根据 [setUnderlyingNetworks] 动态推导计费状态；
         * - 回调注册失败时回退静态推导：优先使用物理网络的 `NET_CAPABILITY_NOT_METERED`，
         *   若能力不可用则回退 [fallbackActiveNetworkMetered]，否则（含无 ConnectivityManager 或返回 VPN 网络）
         *   保守视为计费网络（`true`）。
         */
        internal fun resolveBuilderMetered(
            defaultNetworkCallbackActive: Boolean,
            activeCapabilities: PhysicalNetworkCapabilities?,
            fallbackActiveNetworkMetered: Boolean? = null,
        ): Boolean {
            if (defaultNetworkCallbackActive) {
                return false
            }
            if (activeCapabilities != null) {
                return if (activeCapabilities.hasNotVpn) {
                    !activeCapabilities.hasNotMetered
                } else {
                    true
                }
            }
            return fallbackActiveNetworkMetered ?: true
        }

        /** 决定网络可用/能力变更时是否更新 [setUnderlyingNetworks]（仅绑定非 VPN 物理网络）。 */
        internal fun resolveUnderlyingNetworkUpdate(capabilities: PhysicalNetworkCapabilities?): UnderlyingNetworkAction =
            if (isPhysicalNetwork(capabilities)) {
                UnderlyingNetworkAction.SET_NETWORK
            } else {
                UnderlyingNetworkAction.IGNORE
            }

        internal fun targetUnderlyingState(physicalNetwork: Any?): AppliedUnderlyingState =
            if (physicalNetwork != null) {
                AppliedUnderlyingState.Single(physicalNetwork)
            } else {
                AppliedUnderlyingState.Empty
            }

        /**
         * 判断目标底层物理网络是否与最近一次成功提交给系统的状态不同，
         * 避免相同物理网络上的高频能力刷新或重复 sync 触发冗余 Binder IPC。
         */
        internal fun shouldApplyUnderlyingNetwork(
            appliedState: AppliedUnderlyingState,
            targetPhysicalNetwork: Any?,
        ): Boolean = appliedState != targetUnderlyingState(targetPhysicalNetwork)

        /** 决定网络丢失时是否清空 [setUnderlyingNetworks]（忽略已被新网络取代的旧网络回调）。 */
        internal fun resolveUnderlyingNetworkLoss(
            currentNetwork: Any?,
            lostNetwork: Any,
        ): UnderlyingNetworkAction =
            if (currentNetwork == null || currentNetwork == lostNetwork) {
                UnderlyingNetworkAction.SET_EMPTY
            } else {
                UnderlyingNetworkAction.IGNORE
            }

        private fun splitCidr(
            cidr: String,
            defaultPrefix: Int,
        ): Pair<String, Int> {
            val parts = cidr.trim().split('/')
            return parts[0] to (parts.getOrNull(1)?.toIntOrNull() ?: defaultPrefix)
        }
    }
}
