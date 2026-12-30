package com.easytier.android.core.vpn

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 物理网络能力的轻量摘要，仅保留自动隧道决策所需字段，
 * 用于在 `ConnectivityThread` 上零 Binder IPC 去重信号强度/速率等高频回调。
 */
internal data class PhysicalNetworkSummary(
    val transport: NetworkTransport,
    val hasInternet: Boolean,
    val hasValidatedInternet: Boolean,
    val isCaptivePortal: Boolean,
    val capabilitiesSsid: String?,
)

/**
 * 自动隧道后台网络状态管线：
 * - 在网络回调线程上仅比较并存储 [PhysicalNetworkSummary] / VPN 集合，未变化时直接丢弃；
 * - 通过 `Channel.CONFLATED` 将变化信号异步交由后台协程重建 [AutoTunnelNetworkState]；
 * - 当 Wi-Fi 未从 `NetworkCapabilities` 拿到 SSID 且具备定位权限时，短窗口合并突发回调并在 `ioDispatcher` 上回退读取 SSID。
 */
internal class AutoTunnelNetworkPipeline(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ssidFallbackCoalesceMs: Long = DEFAULT_SSID_FALLBACK_COALESCE_MS,
    private val readLocationPermissionState: () -> WifiLocationPermissionState,
    private val isOwnTunEstablished: () -> Boolean,
    private val readFallbackWifiSsid: () -> String?,
    private val onLocationPermissionEvaluated: (WifiLocationPermissionState) -> Unit = {},
    private val onSnapshot: (AutoTunnelNetworkState) -> Unit,
) {
    private val stateLock = Any()
    private val activePhysicalNetworks = LinkedHashMap<Any, PhysicalNetworkSummary>()
    private val activeVpnNetworks = HashSet<Any>()
    private val refreshChannel = Channel<Unit>(Channel.CONFLATED)
    private var workerJob: Job? = null

    fun start() {
        synchronized(stateLock) {
            if (workerJob?.isActive == true) return
            workerJob =
                scope.launch {
                    for (signal in refreshChannel) {
                        val snapshot = buildCurrentNetworkState()
                        onSnapshot(snapshot)
                    }
                }
        }
    }

    fun onPhysicalCapabilitiesChanged(
        networkKey: Any,
        summary: PhysicalNetworkSummary,
    ): Boolean {
        val changed =
            synchronized(stateLock) {
                val previous = activePhysicalNetworks[networkKey]
                if (previous == summary) {
                    false
                } else {
                    activePhysicalNetworks[networkKey] = summary
                    true
                }
            }
        if (changed) {
            refreshChannel.trySend(Unit)
        }
        return changed
    }

    fun onPhysicalNetworkLost(networkKey: Any): Boolean {
        val removed =
            synchronized(stateLock) {
                activePhysicalNetworks.remove(networkKey) != null
            }
        if (removed) {
            refreshChannel.trySend(Unit)
        }
        return removed
    }

    fun onVpnNetworkAvailable(networkKey: Any): Boolean {
        val added =
            synchronized(stateLock) {
                activeVpnNetworks.add(networkKey)
            }
        if (added) {
            refreshChannel.trySend(Unit)
        }
        return added
    }

    fun onVpnNetworkLost(networkKey: Any): Boolean {
        val removed =
            synchronized(stateLock) {
                activeVpnNetworks.remove(networkKey)
            }
        if (removed) {
            refreshChannel.trySend(Unit)
        }
        return removed
    }

    fun requestRefresh() {
        refreshChannel.trySend(Unit)
    }

    fun close() {
        val jobToCancel =
            synchronized(stateLock) {
                activePhysicalNetworks.clear()
                activeVpnNetworks.clear()
                val job = workerJob
                workerJob = null
                job
            }
        refreshChannel.close()
        jobToCancel?.cancel()
    }

    private suspend fun buildCurrentNetworkState(): AutoTunnelNetworkState {
        var permissionState = readLocationPermissionState()
        onLocationPermissionEvaluated(permissionState)
        var locationGranted = permissionState.isReady
        var (selectedSummary, otherVpnActive) = snapshotTrackedState()

        if (needsFallbackSsidRead(selectedSummary, locationGranted)) {
            if (ssidFallbackCoalesceMs > 0L) {
                delay(ssidFallbackCoalesceMs)
            }
            // 吸收合并窗口内已到达的合并信号，避免紧接着重复执行回退读取
            refreshChannel.tryReceive()
            permissionState = readLocationPermissionState()
            onLocationPermissionEvaluated(permissionState)
            locationGranted = permissionState.isReady
            val refreshed = snapshotTrackedState()
            selectedSummary = refreshed.first
            otherVpnActive = refreshed.second
        }

        val summary = selectedSummary
        if (summary == null) {
            return AutoTunnelNetworkState(
                transport = NetworkTransport.NONE,
                wifiSsid = null,
                hasInternet = false,
                hasValidatedInternet = false,
                isCaptivePortal = false,
                otherVpnActive = otherVpnActive,
                locationPermissionGranted = locationGranted,
            )
        }

        val ssid =
            if (summary.transport == NetworkTransport.WIFI && locationGranted) {
                summary.capabilitiesSsid ?: withContext(ioDispatcher) { readFallbackWifiSsid() }
            } else {
                null
            }

        return AutoTunnelNetworkState(
            transport = summary.transport,
            wifiSsid = ssid,
            hasInternet = summary.hasInternet,
            hasValidatedInternet = summary.hasValidatedInternet,
            isCaptivePortal = summary.isCaptivePortal,
            otherVpnActive = otherVpnActive,
            locationPermissionGranted = locationGranted,
        )
    }

    private fun needsFallbackSsidRead(
        summary: PhysicalNetworkSummary?,
        locationGranted: Boolean,
    ): Boolean =
        summary != null &&
            summary.transport == NetworkTransport.WIFI &&
            locationGranted &&
            summary.capabilitiesSsid == null

    private fun snapshotTrackedState(): Pair<PhysicalNetworkSummary?, Boolean> {
        val ownTunEstablished = isOwnTunEstablished()
        return synchronized(stateLock) {
            val chosen = selectPrimaryPhysicalSummary(activePhysicalNetworks.values)
            val hasExternalVpn = activeVpnNetworks.isNotEmpty() && !ownTunEstablished
            chosen to hasExternalVpn
        }
    }

    companion object {
        const val DEFAULT_SSID_FALLBACK_COALESCE_MS = 100L

        internal fun selectPrimaryPhysicalSummary(candidates: Collection<PhysicalNetworkSummary>): PhysicalNetworkSummary? {
            if (candidates.isEmpty()) return null
            return candidates.firstOrNull { it.transport == NetworkTransport.ETHERNET }
                ?: candidates.firstOrNull { it.transport == NetworkTransport.WIFI }
                ?: candidates.firstOrNull { it.transport == NetworkTransport.CELLULAR }
                ?: candidates.firstOrNull()
        }
    }
}

/** 仅在文本变更或强制更新时触发前台通知 IPC，避免重复 Binder 调用。 */
internal class ForegroundNotificationTextCache {
    private val lock = Any()
    private var lastText: String? = null

    fun shouldUpdate(
        text: String,
        force: Boolean = false,
    ): Boolean =
        synchronized(lock) {
            if (!force && lastText == text) {
                false
            } else {
                lastText = text
                true
            }
        }

    fun reset() {
        synchronized(lock) {
            lastText = null
        }
    }
}

/** 根据统一自动隧道就绪状态映射前台常驻通知文案资源。 */
@StringRes
internal fun watchingNotificationTextRes(readiness: AutoTunnelReadiness): Int =
    when (readiness) {
        AutoTunnelReadiness.WATCHING -> R.string.auto_tunnel_notification_watching
        AutoTunnelReadiness.LOCATION_SERVICES_OFF -> R.string.auto_tunnel_notification_location_off
        AutoTunnelReadiness.FOREGROUND_ONLY -> R.string.auto_tunnel_notification_foreground_only
        AutoTunnelReadiness.DENIED -> R.string.auto_tunnel_notification_transport_only
        AutoTunnelReadiness.NO_ENABLED_NETWORK -> R.string.auto_tunnel_notification_no_network
        AutoTunnelReadiness.NO_TRIGGERS_ENABLED -> R.string.auto_tunnel_notification_no_triggers
        AutoTunnelReadiness.OFF -> R.string.auto_tunnel_notification_stopping
    }

/** 根据 Wi-Fi 就绪状态映射前台常驻通知文案资源（保留兼容入口，委托至统一就绪模型）。 */
@StringRes
internal fun watchingNotificationTextRes(readiness: WifiLocationPermissionState): Int =
    watchingNotificationTextRes(
        resolveAutoTunnelReadiness(
            settings = AppSettings(autoTunnelEnabled = true),
            enabledNetworkCount = 1,
            permissionState = readiness,
        ),
    )

/**
 * 根据自动隧道策略解析本次应启动的目标网络列表：
 * - 若指定了非空 `targetNetworkId` 且该网络仍存在于已保存列表中，则仅启动该网络；
 * - 若 `targetNetworkId` 为空或对应网络已被删除，则回退为全部已勾选（`enabled == true`）的网络。
 */
internal fun resolveAutoTunnelTargetNetworks(
    allNetworks: List<SavedNetwork>,
    targetNetworkId: String?,
): List<SavedNetwork> {
    val normalizedTargetId = targetNetworkId?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedTargetId != null) {
        val matched = allNetworks.firstOrNull { it.id == normalizedTargetId }
        if (matched != null) {
            return listOf(matched)
        }
    }
    return allNetworks.filter { it.enabled }
}

/** 将全局 [AppSettings] 投影为去重后的 [AutoTunnelConfig] 流。 */
internal fun Flow<AppSettings>.distinctAutoTunnelConfig(): Flow<AutoTunnelConfig> =
    map { AutoTunnelConfig.fromAppSettings(it) }.distinctUntilChanged()

/**
 * 自动隧道常驻监听前台服务（`specialUse`）。
 *
 * 职责：
 * 1. 使用 `ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)`（Android 12+）
 *    与 `WifiManager` 回退（旧版本）监听物理网络切换、Wi-Fi SSID、强制门户与其他活跃 VPN；
 * 2. 通过 [AutoTunnelCoordinator] 协调受信任 Wi-Fi 白名单、Wi-Fi 停止延迟、强制门户防抖、
 *    手动覆盖锁定与 [VpnController.isSleeping] 空闲休眠态；
 * 3. 在缺少 VPN 授权或存在其他 VPN 时跳过启动，且每次切换仅发送一次通知；
 * 4. 绝不记录或上传原始 SSID 或 GPS 位置。
 */
class AutoTunnelService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var coordinator: AutoTunnelCoordinator? = null
    private var networkPipeline: AutoTunnelNetworkPipeline? = null
    private var screenSleepMonitor: ScreenSleepMonitor? = null
    private var settingsJob: Job? = null
    private var vpnStateJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    private var physicalCallback: ConnectivityManager.NetworkCallback? = null
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null
    private var callbacksRegistered = false
    private var locationReceiver: BroadcastReceiver? = null
    private var locationReceiverRegistered = false
    private val foregroundTextCache = ForegroundNotificationTextCache()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val notificationGeneration = AtomicLong(0L)

    @Volatile
    private var isDestroyed = false

    @Volatile
    private var latestSettings: AppSettings = AppSettings(autoTunnelEnabled = true)

    @Volatile
    private var latestEnabledNetworkCount: Int? = null

    internal fun currentNotificationGeneration(): Long = notificationGeneration.get()

    /**
     * 后台协程（网络管线回调）不得直接更新前台通知：
     * 与主线程生命周期/广播接收器的更新并发时会乱序覆盖。统一携带工作线程评估结果与代际号投递到主线程，
     * 避免在主线程重复执行定位 Binder IPC，同时丢弃过期或销毁后的回调。
     */
    internal fun postWatchingNotificationUpdate(
        readiness: WifiLocationPermissionState,
        generation: Long,
    ) {
        if (isDestroyed || notificationGeneration.get() != generation) return
        mainHandler.post {
            if (isDestroyed || notificationGeneration.get() != generation) return@post
            enterForeground(buildWatchingNotificationText(readiness))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        createNotificationChannel(
            channelId = CHANNEL_ID,
            nameRes = R.string.auto_tunnel_channel_name,
            descriptionRes = R.string.auto_tunnel_channel_desc,
        )
        createNotificationChannel(
            channelId = ALERT_CHANNEL_ID,
            nameRes = R.string.auto_tunnel_alert_channel_name,
            descriptionRes = R.string.auto_tunnel_alert_channel_desc,
        )
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "收到通知栏停止自动隧道指令")
            notificationGeneration.incrementAndGet()
            enterForeground(getString(R.string.auto_tunnel_notification_stopping), force = true)
            startGate.clearPendingStart()
            val app = applicationContext as? EasyTierApp
            app?.applicationScope?.launch {
                val repo = app.container.settingsRepository
                repo.setAutoTunnelEnabled(false)
                val settings = repo.settings.first()
                BootCompletedReceiver.syncEnabled(
                    context = applicationContext,
                    autoStartOnBoot = settings.autoStartOnBoot,
                    autoTunnelEnabled = false,
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (startGate.consumePendingStop()) {
            notificationGeneration.incrementAndGet()
            enterForeground(getString(R.string.auto_tunnel_notification_stopping), force = true)
            stopSelf()
            return START_NOT_STICKY
        }

        notificationGeneration.incrementAndGet()
        enterForeground(buildWatchingNotificationText(), force = true)
        ensureMonitoringStarted()
        return START_STICKY
    }

    private fun buildWatchingNotificationText(readiness: WifiLocationPermissionState = WifiSsidHelper.permissionState(this)): String {
        val currentSettings = latestSettings
        val effectiveSettings =
            if (currentSettings.autoTunnelEnabled) {
                currentSettings
            } else {
                currentSettings.copy(autoTunnelEnabled = true)
            }
        val unifiedReadiness =
            resolveAutoTunnelReadiness(
                settings = effectiveSettings,
                enabledNetworkCount = latestEnabledNetworkCount ?: 1,
                permissionState = readiness,
            )
        return getString(watchingNotificationTextRes(unifiedReadiness))
    }

    private fun enterForeground(
        text: String,
        force: Boolean = false,
    ) {
        if (!foregroundTextCache.shouldUpdate(text = text, force = force)) return
        safeStartForeground(
            gate = startGate,
            notificationId = NOTIFICATION_ID,
            notification =
                buildOngoingNotification(
                    channelId = CHANNEL_ID,
                    text = text,
                    stopActionIntent =
                        Intent(this, AutoTunnelService::class.java)
                            .setAction(ACTION_STOP),
                    priority = NotificationCompat.PRIORITY_LOW,
                ),
            logTag = TAG,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun ensureMonitoringStarted() {
        val app = applicationContext as? EasyTierApp ?: return
        if (coordinator == null) {
            coordinator =
                AutoTunnelCoordinator(
                    scope = scope,
                    actions = createActions(app),
                )
        }
        val activeCoordinator = coordinator ?: return

        if (screenSleepMonitor == null) {
            val monitor =
                ScreenSleepMonitor(this) { snapshot ->
                    activeCoordinator.updateScreenSleepState(snapshot)
                }
            monitor.start()
            screenSleepMonitor = monitor
            activeCoordinator.updateScreenSleepState(monitor.currentSnapshot())
        }

        if (networkPipeline == null) {
            val evaluatedGeneration = AtomicLong(0L)
            networkPipeline =
                AutoTunnelNetworkPipeline(
                    scope = scope,
                    ioDispatcher = Dispatchers.IO,
                    readLocationPermissionState = {
                        evaluatedGeneration.set(notificationGeneration.get())
                        WifiSsidHelper.permissionState(this)
                    },
                    isOwnTunEstablished = {
                        app.isContainerInitialized &&
                            app.container.isVpnControllerInitialized &&
                            app.container.vpnController.isTunEstablished()
                    },
                    readFallbackWifiSsid = { WifiSsidHelper.readCurrentWifiSsid(this) },
                    onLocationPermissionEvaluated = { readiness ->
                        postWatchingNotificationUpdate(readiness, evaluatedGeneration.get())
                    },
                    onSnapshot = { snapshot ->
                        val published =
                            synchronized(liveStateLock) {
                                if (isDestroyed) {
                                    false
                                } else {
                                    publishLiveNetworkState(snapshot)
                                    true
                                }
                            }
                        if (published) {
                            activeCoordinator.updateNetworkState(snapshot)
                        }
                    },
                ).also { it.start() }
        }
        val activePipeline = networkPipeline ?: return

        if (settingsJob == null) {
            settingsJob =
                scope.launch {
                    combine(
                        app.container.settingsRepository.settings,
                        app.container.networksRepository.networks
                            .map { networks -> networks.count { it.enabled } }
                            .distinctUntilChanged(),
                    ) { settings, enabledCount ->
                        Triple(
                            settings,
                            AutoTunnelConfig.fromAppSettings(settings),
                            enabledCount,
                        )
                    }.distinctUntilChanged { old, new ->
                        old.second == new.second && old.third == new.third
                    }.collect { (settings, config, enabledCount) ->
                        latestSettings = settings
                        latestEnabledNetworkCount = enabledCount
                        if (!config.enabled) {
                            activeCoordinator.updateConfig(config)
                            stopSelf()
                            return@collect
                        }
                        activeCoordinator.updateConfig(config)
                        activePipeline.requestRefresh()
                    }
                }
        }

        if (vpnStateJob == null) {
            vpnStateJob =
                scope.launch {
                    val container = app.container
                    container.vpnControllerInitialized
                        .flatMapLatest { initialized ->
                            if (initialized || container.isVpnControllerInitialized) {
                                val controller = container.vpnController
                                combine(
                                    controller.serviceRunning,
                                    controller.isSleeping,
                                ) { running, sleeping ->
                                    running to sleeping
                                }
                            } else {
                                flowOf(false to false)
                            }
                        }.collect { (running, sleeping) ->
                            activeCoordinator.updateVpnState(running = running, sleeping = sleeping)
                        }
                }
        }

        if (!callbacksRegistered) {
            registerNetworkCallbacks()
            activePipeline.requestRefresh()
        }

        if (!locationReceiverRegistered) {
            registerLocationStateReceiver()
        }
    }

    internal fun createActions(app: EasyTierApp): AutoTunnelActions =
        object : AutoTunnelActions {
            override fun isVpnPermissionNeeded(): Boolean {
                val settings = app.container.settingsRepository.initialSettings()
                if (!settings.enableVpn) return false
                return if (app.container.isVpnControllerInitialized) {
                    app.container.vpnController.needsPermission() != null
                } else {
                    VpnService.prepare(app) != null
                }
            }

            override suspend fun startVpn(targetNetworkId: String?): Boolean {
                val settings =
                    app.container.settingsRepository.settings
                        .first()
                val controller = app.container.vpnController
                if (settings.enableVpn && controller.needsPermission() != null) {
                    notifyBlockedOnce(AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED)
                    return false
                }
                val allNetworks =
                    app.container.networksRepository.networks
                        .first()
                val targetNetworks = resolveAutoTunnelTargetNetworks(allNetworks, targetNetworkId)
                if (targetNetworks.isEmpty()) {
                    Log.d(TAG, "自动隧道跳过启动：没有可启动的目标网络")
                    return false
                }
                val result = controller.startService(targetNetworks)
                if (result.isFailure) {
                    Log.w(TAG, "自动隧道启动服务失败: ${result.exceptionOrNull()?.message}")
                }
                return result.isSuccess
            }

            override suspend fun stopVpn() {
                if (!app.isContainerInitialized || !app.container.isVpnControllerInitialized) return
                app.container.vpnController.stopService()
            }

            override fun notifyBlockedOnce(reason: AutoTunnelBlockReason) {
                postBlockedNotification(reason)
            }
        }

    private fun registerNetworkCallbacks() {
        val cm = connectivityManager ?: return
        val physCb = createPhysicalNetworkCallback()
        val vpnCb =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    networkPipeline?.onVpnNetworkAvailable(network)
                }

                override fun onLost(network: Network) {
                    networkPipeline?.onVpnNetworkLost(network)
                }
            }

        val physicalRequest =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
        val vpnRequest =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()

        runCatching {
            cm.registerNetworkCallback(physicalRequest, physCb)
            cm.registerNetworkCallback(vpnRequest, vpnCb)
            physicalCallback = physCb
            vpnCallback = vpnCb
            callbacksRegistered = true
        }.onFailure { err ->
            Log.w(TAG, "注册自动隧道网络监听失败: ${err.message}")
        }
    }

    private fun registerLocationStateReceiver() {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context?,
                    intent: Intent?,
                ) {
                    val action = intent?.action ?: return
                    val isLocationStateAction =
                        action == LocationManager.PROVIDERS_CHANGED_ACTION ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && action == LocationManager.MODE_CHANGED_ACTION)
                    if (!isLocationStateAction) return
                    notificationGeneration.incrementAndGet()
                    enterForeground(buildWatchingNotificationText())
                    networkPipeline?.requestRefresh()
                }
            }
        val filter =
            IntentFilter().apply {
                addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    addAction(LocationManager.MODE_CHANGED_ACTION)
                }
            }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            locationReceiver = receiver
            locationReceiverRegistered = true
        }.onFailure { err ->
            Log.w(TAG, "注册系统定位服务状态广播失败: ${err.message}")
        }
    }

    private fun createPhysicalNetworkCallback(): ConnectivityManager.NetworkCallback {
        val onCaps: (Network, NetworkCapabilities) -> Unit = { network, caps ->
            val summary = extractPhysicalNetworkSummary(caps)
            networkPipeline?.onPhysicalCapabilitiesChanged(network, summary)
        }
        val onLostCb: (Network) -> Unit = { network ->
            networkPipeline?.onPhysicalNetworkLost(network)
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) = onCaps(network, networkCapabilities)

                override fun onLost(network: Network) = onLostCb(network)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) = onCaps(network, networkCapabilities)

                override fun onLost(network: Network) = onLostCb(network)
            }
        }
    }

    private fun extractPhysicalNetworkSummary(caps: NetworkCapabilities): PhysicalNetworkSummary {
        val transport = resolveTransport(caps)
        val capabilitiesSsid =
            if (transport == NetworkTransport.WIFI) {
                WifiSsidHelper.extractSsidFromCapabilities(caps)
            } else {
                null
            }
        return PhysicalNetworkSummary(
            transport = transport,
            hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            hasValidatedInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            capabilitiesSsid = capabilitiesSsid,
        )
    }

    private fun resolveTransport(caps: NetworkCapabilities): NetworkTransport =
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            else -> NetworkTransport.OTHER
        }

    internal fun postBlockedNotification(reason: AutoTunnelBlockReason) {
        if (reason == AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED &&
            !VpnAlertNotifications.tryAcquirePermissionAlertSlot()
        ) {
            Log.d(TAG, "跳过重复的 VPN 授权提醒通知")
            return
        }
        val (titleRes, bodyRes, targetIntent) =
            when (reason) {
                AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED -> {
                    Triple(
                        R.string.auto_tunnel_blocked_vpn_perm_title,
                        R.string.auto_tunnel_blocked_vpn_perm_body,
                        VpnGrantTrampolineActivity.createIntent(this),
                    )
                }

                AutoTunnelBlockReason.OTHER_VPN_ACTIVE -> {
                    Triple(
                        R.string.auto_tunnel_blocked_other_vpn_title,
                        R.string.auto_tunnel_blocked_other_vpn_body,
                        Intent(this, MainActivity::class.java),
                    )
                }
            }
        val contentIntent =
            PendingIntent.getActivity(
                this,
                BLOCKED_NOTIFICATION_REQUEST_CODE,
                targetIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat
                .Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_vpn)
                .setContentTitle(getString(titleRes))
                .setContentText(getString(bodyRes))
                .setStyle(NotificationCompat.BigTextStyle().bigText(getString(bodyRes)))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(BLOCKED_NOTIFICATION_ID, notification)
        }.onFailure { err ->
            Log.w(TAG, "发送自动隧道提醒通知失败: ${err.message}")
        }
    }

    override fun onDestroy() {
        synchronized(liveStateLock) {
            isDestroyed = true
            publishLiveNetworkState(null)
        }
        notificationGeneration.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        startGate.clearPendingStart()
        if (callbacksRegistered) {
            callbacksRegistered = false
            physicalCallback?.let { cb ->
                runIgnoringExceptions { connectivityManager?.unregisterNetworkCallback(cb) }
            }
            vpnCallback?.let { cb ->
                runIgnoringExceptions { connectivityManager?.unregisterNetworkCallback(cb) }
            }
            physicalCallback = null
            vpnCallback = null
        }
        if (locationReceiverRegistered) {
            locationReceiverRegistered = false
            locationReceiver?.let { receiver ->
                runIgnoringExceptions { unregisterReceiver(receiver) }
            }
            locationReceiver = null
        }
        networkPipeline?.close()
        networkPipeline = null
        screenSleepMonitor?.stop()
        screenSleepMonitor = null
        coordinator?.close()
        settingsJob?.cancel()
        vpnStateJob?.cancel()
        foregroundTextCache.reset()
        scope.cancel()
        runIgnoringExceptions {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AutoTunnelService"
        private const val CHANNEL_ID = "easytier_auto_tunnel_channel"
        private const val ALERT_CHANNEL_ID = "easytier_auto_tunnel_alert_channel"
        private const val NOTIFICATION_ID = 2049
        private const val BLOCKED_NOTIFICATION_ID = 2050
        private const val BLOCKED_NOTIFICATION_REQUEST_CODE = 1004
        const val ACTION_STOP = "com.easytier.android.STOP_AUTO_TUNNEL_SERVICE"

        private val startGate = ForegroundStartGate()
        private val liveStateLock = Any()
        private val liveNetworkStateFlow = MutableStateFlow<AutoTunnelNetworkState?>(null)
        internal val liveNetworkState: StateFlow<AutoTunnelNetworkState?> = liveNetworkStateFlow.asStateFlow()

        internal fun resetStartGateForTesting() {
            startGate.clearPendingStart()
        }

        internal fun publishLiveNetworkState(snapshot: AutoTunnelNetworkState?) {
            synchronized(liveStateLock) {
                liveNetworkStateFlow.value = snapshot
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, AutoTunnelService::class.java)
            startGate.startForegroundService(context, intent) { err ->
                Log.w(TAG, "启动自动隧道服务受限: ${err.message}")
            }
        }

        fun stop(context: Context) {
            startGate.stopOrDefer(context, Intent(context, AutoTunnelService::class.java)) { err ->
                Log.w(TAG, "停止自动隧道服务失败: ${err.message}")
            }
        }

        fun syncServiceState(
            context: Context,
            enabled: Boolean,
        ) {
            if (enabled) {
                start(context)
            } else {
                stop(context)
            }
        }
    }
}
