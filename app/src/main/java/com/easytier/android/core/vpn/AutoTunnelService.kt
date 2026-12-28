package com.easytier.android.core.vpn

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
    private var settingsJob: Job? = null
    private var vpnStateJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    private var physicalCallback: ConnectivityManager.NetworkCallback? = null
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null
    private var callbacksRegistered = false

    private val stateLock = Any()
    private val activePhysicalNetworks = LinkedHashMap<Network, NetworkCapabilities>()
    private val activeVpnNetworks = HashSet<Network>()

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
            enterForeground(getString(R.string.auto_tunnel_notification_stopping))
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
            enterForeground(getString(R.string.auto_tunnel_notification_stopping))
            stopSelf()
            return START_NOT_STICKY
        }

        enterForeground(buildWatchingNotificationText())
        ensureMonitoringStarted()
        return START_STICKY
    }

    private fun buildWatchingNotificationText(): String =
        if (WifiSsidHelper.hasFineLocationPermission(this)) {
            getString(R.string.auto_tunnel_notification_watching)
        } else {
            getString(R.string.auto_tunnel_notification_transport_only)
        }

    private fun enterForeground(text: String) {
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

        if (settingsJob == null) {
            settingsJob =
                scope.launch {
                    app.container.settingsRepository.settings.collect { settings ->
                        val config = AutoTunnelConfig.fromAppSettings(settings)
                        if (!config.enabled) {
                            activeCoordinator.updateConfig(config)
                            stopSelf()
                            return@collect
                        }
                        activeCoordinator.updateConfig(config)
                        enterForeground(buildWatchingNotificationText())
                        publishCurrentNetworkState()
                    }
                }
        }

        if (vpnStateJob == null) {
            vpnStateJob =
                scope.launch {
                    val controller = app.container.vpnController
                    combine(
                        controller.serviceRunning,
                        controller.isSleeping,
                    ) { running, sleeping ->
                        running to sleeping
                    }.collect { (running, sleeping) ->
                        activeCoordinator.updateVpnState(running = running, sleeping = sleeping)
                    }
                }
        }

        if (!callbacksRegistered) {
            registerNetworkCallbacks()
            publishCurrentNetworkState()
        }
    }

    private fun createActions(app: EasyTierApp): AutoTunnelActions =
        object : AutoTunnelActions {
            override fun isVpnPermissionNeeded(): Boolean {
                val settings = app.container.settingsRepository.initialSettings()
                if (!settings.enableVpn) return false
                return app.container.vpnController.needsPermission() != null
            }

            override suspend fun startVpn(): Boolean {
                val settings =
                    app.container.settingsRepository.settings
                        .first()
                val controller = app.container.vpnController
                if (settings.enableVpn && controller.needsPermission() != null) {
                    notifyBlockedOnce(AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED)
                    return false
                }
                val enabledNetworks =
                    app.container.networksRepository.networks
                        .first()
                        .filter { it.enabled }
                if (enabledNetworks.isEmpty()) {
                    Log.d(TAG, "自动隧道跳过启动：没有勾选的网络")
                    return false
                }
                val result = controller.startService(enabledNetworks)
                if (result.isFailure) {
                    Log.w(TAG, "自动隧道启动服务失败: ${result.exceptionOrNull()?.message}")
                }
                return result.isSuccess
            }

            override suspend fun stopVpn() {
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
                    synchronized(stateLock) {
                        activeVpnNetworks.add(network)
                    }
                    publishCurrentNetworkState()
                }

                override fun onLost(network: Network) {
                    synchronized(stateLock) {
                        activeVpnNetworks.remove(network)
                    }
                    publishCurrentNetworkState()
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

    private fun createPhysicalNetworkCallback(): ConnectivityManager.NetworkCallback {
        val onCaps: (Network, NetworkCapabilities) -> Unit = { network, caps ->
            synchronized(stateLock) {
                activePhysicalNetworks[network] = caps
            }
            publishCurrentNetworkState()
        }
        val onLostCb: (Network) -> Unit = { network ->
            synchronized(stateLock) {
                activePhysicalNetworks.remove(network)
            }
            publishCurrentNetworkState()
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

    private fun publishCurrentNetworkState() {
        val activeCoordinator = coordinator ?: return
        val snapshot = buildCurrentNetworkState()
        activeCoordinator.updateNetworkState(snapshot)
    }

    private fun buildCurrentNetworkState(): AutoTunnelNetworkState {
        val locationGranted = WifiSsidHelper.hasFineLocationPermission(this)
        val app = applicationContext as? EasyTierApp
        val ownTunEstablished =
            app != null &&
                app.isContainerInitialized &&
                app.container.isVpnControllerInitialized &&
                app.container.vpnController.isTunEstablished()

        val (selectedCaps, otherVpnActive) =
            synchronized(stateLock) {
                val chosen = selectPrimaryPhysicalCapabilities(activePhysicalNetworks.values)
                val hasExternalVpn = activeVpnNetworks.isNotEmpty() && !ownTunEstablished
                chosen to hasExternalVpn
            }

        if (selectedCaps == null) {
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

        val transport = resolveTransport(selectedCaps)
        val ssid =
            if (transport == NetworkTransport.WIFI && locationGranted) {
                WifiSsidHelper.extractSsidFromCapabilities(selectedCaps)
                    ?: WifiSsidHelper.readCurrentWifiSsid(this)
            } else {
                null
            }

        return AutoTunnelNetworkState(
            transport = transport,
            wifiSsid = ssid,
            hasInternet = selectedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            hasValidatedInternet = selectedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isCaptivePortal = selectedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            otherVpnActive = otherVpnActive,
            locationPermissionGranted = locationGranted,
        )
    }

    private fun selectPrimaryPhysicalCapabilities(candidates: Collection<NetworkCapabilities>): NetworkCapabilities? {
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
            ?: candidates.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            ?: candidates.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
            ?: candidates.firstOrNull()
    }

    private fun resolveTransport(caps: NetworkCapabilities): NetworkTransport =
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            else -> NetworkTransport.OTHER
        }

    private fun postBlockedNotification(reason: AutoTunnelBlockReason) {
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
        coordinator?.cancelTimers()
        settingsJob?.cancel()
        vpnStateJob?.cancel()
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
