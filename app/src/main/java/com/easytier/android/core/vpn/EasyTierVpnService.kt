package com.easytier.android.core.vpn

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.jni.EasyTierJNI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val fdLock = Any()
    private val tunMutex = Mutex()
    private var applyJob: Job? = null
    private var recoveryJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var stopped = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // 通知栏停止：停 TUN + 停全部网络实例（服务与网络一起关）
                safeStartForeground(buildNotification(getString(R.string.vpn_state_stopping)))
                clearPendingStart()
                stopVpn()
                stopAllExternally()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_TUN -> {
                // 仅关 TUN 与前台服务，不动核心实例（服务/网络解耦）
                safeStartForeground(buildNotification(getString(R.string.vpn_state_stopping)))
                clearPendingStart()
                stopVpn()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (consumePendingStop()) {
            safeStartForeground(buildNotification(getString(R.string.vpn_state_stopping)))
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        val name = intent?.getStringExtra(EXTRA_INSTANCE_NAME)
        val ipv4 = intent?.getStringExtra(EXTRA_IPV4)
        val cidrs = intent?.getStringArrayListExtra(EXTRA_PROXY_CIDRS).orEmpty()
        val magicDns = intent?.getBooleanExtra(EXTRA_MAGIC_DNS, false) ?: false
        val dnsZone = intent?.getStringExtra(EXTRA_DNS_ZONE)
        val mtu = intent?.getIntExtra(EXTRA_MTU, TunRoutePlanner.DEFAULT_MTU)
            ?: TunRoutePlanner.DEFAULT_MTU
        val splitModeRaw = intent?.getStringExtra(EXTRA_SPLIT_TUNNEL_MODE)
        val splitAppsRaw = intent?.getStringArrayListExtra(EXTRA_SPLIT_TUNNEL_APPS).orEmpty()
        val (splitMode, splitApps) = TunRoutePlanner.normalizeSplitTunnel(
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
                safeStartForeground(buildNotification(getString(R.string.vpn_state_starting)))
                stopSelf()
                return START_NOT_STICKY
            }
            val activeSpec = synchronized(fdLock) {
                if (vpnInterface != null) appliedSpec else null
            }
            val alreadyRunning = runCatching {
                EasyTierApp.get().container.vpnController.serviceRunning.value
            }.getOrDefault(false)
            if (alreadyRunning && activeSpec != null) {
                safeStartForeground(
                    buildNotification(getString(R.string.vpn_state_running, activeSpec.instanceName)),
                )
                return START_STICKY
            }
            stopped = false
            safeStartForeground(buildNotification(getString(R.string.vpn_state_starting)))
            recoveryJob?.cancel()
            recoveryJob = scope.launch {
                val recovered = runCatching {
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

        val targetSpec = TunSpec(
            instanceName = name,
            ipv4Cidr = ipv4,
            routes = cidrs,
            magicDns = magicDns,
            dnsZone = dnsZone,
            mtu = mtu.coerceIn(TunRoutePlanner.MIN_MTU, TunRoutePlanner.MAX_MTU),
            splitTunnelMode = splitMode,
            splitTunnelApps = splitApps,
        )
        // 服务已建立相同规格 TUN 且处于前台运行时，跳过重复重建与通知 IPC；冷启动仍立即调用 startForeground
        val alreadyApplied = synchronized(fdLock) {
            !stopped && vpnInterface != null && appliedSpec == targetSpec
        }
        if (alreadyApplied) {
            return START_STICKY
        }

        stopped = false
        safeStartForeground(buildNotification(getString(R.string.vpn_state_running, name)))

        applyJob?.cancel()
        applyJob = scope.launch {
            tunMutex.withLock {
                if (stopped || !isActive) return@withLock
                val alreadyApplied = synchronized(fdLock) {
                    vpnInterface != null && appliedSpec == targetSpec
                }
                if (alreadyApplied) {
                    return@withLock
                }
                runCatching { establish(targetSpec) }
                    .onFailure { err ->
                        if (err is CancellationException || stopped || !isActive) return@onFailure
                        Log.e(TAG, "VPN 建立失败", err)
                        onEstablishFailed(err)
                    }
            }
        }
        return START_STICKY
    }

    private fun safeStartForeground(notification: Notification) {
        markStartForegroundCalled()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            Log.w(TAG, "VPN startForeground 受限降级为普通状态通知: ${err.message}")
            runCatching {
                getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    private suspend fun establish(spec: TunSpec) {
        if (stopped || !currentCoroutineContext().isActive) return
        val (ip, prefix) = splitCidr(spec.ipv4Cidr, 24)
        val builder = Builder()
            .setSession("EasyTier")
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
                    .onFailure { Log.w(TAG, "添加 DNS 搜索域失败: ${it.message}") }
            }
        }
        // 关闭 Magic DNS 时不调用 addDnsServer：Android 分流模式下会自动沿用底层物理网络
        // 原生 DNS（及系统私人 DNS），避免劫持局域网/公司内网域名、Wi-Fi 认证页或跨区 CDN。

        // 与官方 TauriVpnService 对齐：给 TUN 一个 ULA IPv6 地址，避免核心 IPv6 路径无接口。
        runCatching { builder.addAddress("fd00::1", 128) }
            .onFailure { Log.w(TAG, "添加 IPv6 地址失败: ${it.message}") }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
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
            },
            onRuleError = { pkg, err ->
                Log.w(TAG, "应用分流规则失败 $pkg: ${err.message}")
            },
        )

        spec.routes.forEach { rawCidr ->
            val normalized = ClashRouteGenerator.normalizeCidr(rawCidr)
            if (normalized == null) {
                Log.w(TAG, "跳过无效路由: $rawCidr")
                return@forEach
            }
            if (TunRoutePlanner.isReservedNonRoutableCidr(normalized)) {
                Log.w(TAG, "跳过保留或不可路由网段: $normalized")
                return@forEach
            }
            runCatching {
                val (routeIp, routePrefix) = splitCidr(normalized, 24)
                builder.addRoute(routeIp, routePrefix)
            }.onFailure { Log.w(TAG, "无效路由 $rawCidr: ${it.message}") }
        }

        val newTun = builder.establish()
            ?: throw IllegalStateException(getString(R.string.vpn_err_establish_null))

        if (stopped || !currentCoroutineContext().isActive) {
            runCatching { newTun.close() }
            return
        }

        val rc = EasyTierJNI.setTunFd(spec.instanceName, newTun.fd)
        if (stopped || !currentCoroutineContext().isActive) {
            runCatching { newTun.close() }
            return
        }
        if (rc != 0) {
            runCatching { newTun.close() }
            throw IllegalStateException(
                getString(R.string.vpn_err_set_tun_fd, EasyTierJNI.getLastError()),
            )
        }

        // 先切新 fd 再关旧 fd：消除热更新期间的数据包黑洞与泄漏窗口
        var aborted = false
        val oldTun = synchronized(fdLock) {
            if (stopped) {
                aborted = true
                null
            } else {
                val prev = vpnInterface
                vpnInterface = newTun
                appliedSpec = spec
                prev
            }
        }
        if (aborted) {
            runCatching { newTun.close() }
            return
        }
        runCatching { oldTun?.close() }

        Log.i(
            TAG,
            "TUN 已就绪: $ip/$prefix, MTU=${spec.mtu}, 路由 ${spec.routes.size} 条" +
                if (spec.magicDns) ", Magic DNS(${spec.dnsZone})" else "",
        )
    }

    private fun stopVpn() {
        val old = synchronized(fdLock) {
            stopped = true
            appliedSpec = null
            vpnInterface.also { vpnInterface = null }
        }
        applyJob?.cancel()
        applyJob = null
        runCatching { old?.close() }
    }

    override fun onRevoke() {
        stopVpn()
        // VPN 被挤掉即整体收摊：核心实例一起停，进程不留在后台空转、不再阻碍系统休眠
        stopAllExternally()
        stopSelf()
    }

    /**
     * TUN 建立失败（VPN 授权被收回 / 被其他 VPN 占用等）。重置服务状态（磁贴/首页回到
     * 未运行），停掉全部核心实例让进程尽快退场，并发一条可点击授权重试的通知。
     */
    private fun onEstablishFailed(cause: Throwable) {
        stopVpn()
        stopAllExternally()
        postFailureNotification(cause)
        stopSelf()
    }

    /** 外部停止（通知栏「停止」/ VPN 被撤销 / TUN 建立失败）：重置服务开关并停全部核心实例。 */
    private fun stopAllExternally() {
        runCatching { EasyTierApp.get().container.vpnController.onStoppedExternally() }
            .onFailure { Log.w(TAG, "获取容器失败，跳过停止核心实例", it) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val shouldRecover = runCatching {
            EasyTierApp.get().container.vpnController.shouldAutoRecover()
        }.getOrDefault(false)
        if (!shouldRecover) return
        scheduleServiceRecoveryAlarm(
            context = applicationContext,
            intent = Intent(applicationContext, EasyTierVpnService::class.java).setAction(ACTION_RECOVER),
            requestCode = RECOVER_ALARM_REQUEST_CODE,
        )
    }

    override fun onDestroy() {
        clearPendingStart()
        stopped = true
        scope.cancel()
        stopVpn()
        runCatching {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
        super.onDestroy()
    }

    // --- 通知 ---

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.vpn_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EasyTierVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.vpn_action_stop), stopIntent)
            .setOngoing(true)
            .build()
    }

    /** 失败通知：点按打开应用申请授权并自动重试。无通知权限时静默放弃。 */
    private fun postFailureNotification(cause: Throwable) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                manager.getNotificationChannel(CHANNEL_ALERT_ID) == null
            ) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ALERT_ID,
                        getString(R.string.vpn_alert_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply { description = getString(R.string.vpn_alert_channel_desc) },
                )
            }
            val retryIntent = PendingIntent.getActivity(
                this,
                2,
                VpnGrantTrampolineActivity.createIntent(this),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            manager.notify(
                ALERT_NOTIFICATION_ID,
                NotificationCompat.Builder(this, CHANNEL_ALERT_ID)
                    .setSmallIcon(R.drawable.ic_stat_vpn)
                    .setContentTitle(getString(R.string.vpn_alert_title))
                    .setContentText(getString(R.string.vpn_alert_text))
                    .setStyle(
                        NotificationCompat.BigTextStyle().bigText(
                            getString(
                                R.string.vpn_alert_big_text,
                                cause.message ?: getString(R.string.vpn_alert_unknown),
                            ),
                        ),
                    )
                    .setContentIntent(retryIntent)
                    .setAutoCancel(true)
                    .build(),
            )
        }.onFailure { Log.w(TAG, "发送失败通知出错", it) }
    }

    companion object {
        private const val TAG = "EasyTierVpnService"
        private const val CHANNEL_ID = "easytier_vpn"
        private const val CHANNEL_ALERT_ID = "easytier_vpn_alert"
        private const val NOTIFICATION_ID = 1
        private const val ALERT_NOTIFICATION_ID = 2

        const val EXTRA_INSTANCE_NAME = "instance_name"
        const val EXTRA_IPV4 = "ipv4_address"
        const val EXTRA_PROXY_CIDRS = "proxy_cidrs"
        const val EXTRA_MAGIC_DNS = "magic_dns"
        const val EXTRA_DNS_ZONE = "dns_zone"
        const val EXTRA_MTU = "mtu"
        const val EXTRA_SPLIT_TUNNEL_MODE = "split_tunnel_mode"
        const val EXTRA_SPLIT_TUNNEL_APPS = "split_tunnel_apps"

        /** 核心 Magic DNS 的固定 fake IP（MAGIC_DNS_FAKE_IP），查询由 TUN 数据面拦截应答 */
        private const val MAGIC_DNS_FAKE_IP = "100.100.100.101"
        const val ACTION_STOP = "com.easytier.android.STOP_VPN"
        const val ACTION_STOP_TUN = "com.easytier.android.STOP_VPN_TUN"
        const val ACTION_RECOVER = "com.easytier.android.RECOVER_VPN"
        private const val RECOVER_ALARM_REQUEST_CODE = 1001

        internal fun scheduleServiceRecoveryAlarm(
            context: Context,
            intent: Intent,
            requestCode: Int,
            delayMs: Long = 5_000L,
        ) {
            runCatching {
                val alarm = context.getSystemService(AlarmManager::class.java) ?: return
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    PendingIntent.getForegroundService(context, requestCode, intent, flags)
                } else {
                    PendingIntent.getService(context, requestCode, intent, flags)
                }
                alarm.set(
                    AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + delayMs,
                    pending,
                )
            }.onFailure { Log.w(TAG, "调度任务移除恢复闹钟失败: ${it.message}") }
        }

        /** 按 [TunSpec] 启动或平滑热更新系统 TUN。 */
        internal fun start(context: Context, spec: TunSpec) {
            start(
                context = context,
                instanceName = spec.instanceName,
                ipv4Cidr = spec.ipv4Cidr,
                proxyCidrs = spec.routes,
                magicDns = spec.magicDns,
                dnsZone = spec.dnsZone,
                mtu = spec.mtu,
                splitTunnelMode = spec.splitTunnelMode,
                splitTunnelApps = spec.splitTunnelApps,
            )
        }

        private val stateLock = Any()
        private var pendingStartForeground = false
        private var stopRequested = false

        private fun markStartForegroundCalled() = synchronized(stateLock) {
            pendingStartForeground = false
        }

        private fun consumePendingStop(): Boolean = synchronized(stateLock) {
            pendingStartForeground = false
            val shouldStop = stopRequested
            stopRequested = false
            shouldStop
        }

        private fun clearPendingStart() = synchronized(stateLock) {
            pendingStartForeground = false
            stopRequested = false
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
        ) {
            val intent = Intent(context, EasyTierVpnService::class.java)
                .putExtra(EXTRA_INSTANCE_NAME, instanceName)
                .putExtra(EXTRA_IPV4, ipv4Cidr)
                .putExtra(EXTRA_MAGIC_DNS, magicDns)
                .putExtra(EXTRA_DNS_ZONE, dnsZone)
                .putExtra(EXTRA_MTU, mtu)
                .putExtra(EXTRA_SPLIT_TUNNEL_MODE, splitTunnelMode.wireValue)
                .putStringArrayListExtra(EXTRA_SPLIT_TUNNEL_APPS, ArrayList(splitTunnelApps))
                .putStringArrayListExtra(EXTRA_PROXY_CIDRS, ArrayList(proxyCidrs))
            synchronized(stateLock) {
                stopRequested = false
                pendingStartForeground = true
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                clearPendingStart()
                Log.e(TAG, "启动 EasyTierVpnService 失败: ${it.message}", it)
            }
        }

        /** 仅关闭 TUN 与前台服务，核心实例不受影响（服务/网络解耦）。 */
        fun stopTun(context: Context) {
            val deferStop = synchronized(stateLock) {
                if (pendingStartForeground) {
                    stopRequested = true
                    true
                } else {
                    stopRequested = false
                    false
                }
            }
            if (deferStop) return
            runCatching {
                context.stopService(Intent(context, EasyTierVpnService::class.java))
            }.onFailure { Log.w(TAG, "停止 VPN 服务失败: ${it.message}") }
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

            when (mode) {
                SplitTunnelMode.Off -> disallowSelf()
                SplitTunnelMode.Exclude -> {
                    disallowSelf()
                    val uniqueApps = apps
                        .asSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it != selfPackageName }
                        .distinct()
                    for (pkg in uniqueApps) {
                        try {
                            addDisallowed(pkg)
                        } catch (e: PackageManager.NameNotFoundException) {
                            onPackageNotFound(pkg, e)
                        } catch (t: Throwable) {
                            onRuleError(pkg, t)
                        }
                    }
                }
                SplitTunnelMode.Include -> {
                    val uniqueApps = apps
                        .asSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it != selfPackageName }
                        .distinct()
                        .toList()
                    var appliedCount = 0
                    for (pkg in uniqueApps) {
                        try {
                            addAllowed(pkg)
                            appliedCount++
                        } catch (e: PackageManager.NameNotFoundException) {
                            onPackageNotFound(pkg, e)
                        } catch (t: Throwable) {
                            onRuleError(pkg, t)
                        }
                    }
                    if (appliedCount == 0) {
                        // 白名单为空或所选应用均已卸载：尚未成功调用 addAllowed，安全回退为仅排除自身
                        disallowSelf()
                    }
                }
            }
        }

        private fun splitCidr(cidr: String, defaultPrefix: Int): Pair<String, Int> {
            val parts = cidr.trim().split('/')
            return parts[0] to (parts.getOrNull(1)?.toIntOrNull() ?: defaultPrefix)
        }
    }
}
