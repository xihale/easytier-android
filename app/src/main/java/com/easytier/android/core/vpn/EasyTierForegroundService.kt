package com.easytier.android.core.vpn

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference

/**
 * EasyTier 常驻前台服务（无 TUN / SOCKS5 模式或等待连接时保活）。
 *
 * 职责：
 * 1. 提供常驻前台通知，提升进程优先级为 FOREGROUND_SERVICE (oom_adj <= 100)，
 *    防止系统（如 ColorOS、MIUI、HyperOS 等）将无 TUN 的后台进程冻结或剥夺网络能力。
 * 2. 提供通知栏快捷「停止」操作。
 *
 * 注：Wi-Fi MulticastLock 已收口至 [NetworkConnectivityMonitor] 按需脉冲持锁，
 * 不再在此处无期限常驻持有，避免息屏后阻碍 Wi-Fi 芯片进入 802.11 省电休眠。
 */
class EasyTierForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var recoveryJob: Job? = null
    private var reconnectJob: Job? = null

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
            stopActionIntent = Intent(this, EasyTierForegroundService::class.java).setAction(ACTION_STOP),
            reconnectActionIntent = Intent(this, EasyTierForegroundService::class.java).setAction(ACTION_RECONNECT),
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeServiceRef.set(WeakReference(this))
        createNotificationChannel(
            channelId = CHANNEL_ID,
            nameRes = R.string.fg_channel_name,
            descriptionRes = R.string.fg_channel_desc,
        )
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "收到通知栏停止指令")
                stopped = true
                inForeground = false
                recoveryJob?.cancel()
                reconnectJob?.cancel()
                reconnectJob = null
                enterForeground(getString(R.string.vpn_state_stopping))
                startGate.clearPendingStart()
                stopAllExternally(TAG)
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
                stopped = false
                recoveryJob?.cancel()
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
            stopped = true
            inForeground = false
            enterForeground(getString(R.string.vpn_state_stopping))
            stopSelf()
            return START_NOT_STICKY
        }

        // START_STICKY 进程被回收后系统以 null intent 拉起，或任务划掉兜底恢复：
        // 若控制器未运行则依据持久化开关决定是否自动恢复服务。
        if (intent == null || intent.action == ACTION_RECOVER) {
            val controller = runCatching { EasyTierApp.get().container.vpnController }.getOrNull()
            if (controller != null && controller.isTunEstablished()) {
                stopped = true
                inForeground = false
                enterForeground(getString(R.string.vpn_state_starting))
                stopSelf()
                return START_NOT_STICKY
            }
            stopped = false
            if (controller != null && controller.serviceRunning.value) {
                if (controller.isSleeping.value) {
                    enterForeground(getString(controller.currentSleepNotificationTextRes()))
                } else {
                    enterForeground(
                        text = controller.currentNoTunNotificationText(),
                        sessionStartWallClockMs = controller.currentSessionStartWallClockMs(),
                        includeReconnectAction = true,
                    )
                }
                return START_STICKY
            }
            enterForeground(getString(R.string.vpn_state_starting))
            recoveryJob?.cancel()
            recoveryJob =
                scope.launch {
                    val recovered =
                        runCatching {
                            controller?.recoverFromSystemRestart(isAlwaysOnVpn = false) ?: false
                        }.getOrDefault(false)
                    if (!recovered) {
                        stopSelf()
                    }
                }
            return START_STICKY
        }

        stopped = false
        recoveryJob?.cancel()
        recoveryJob = null
        val sessionStartMs = intent.getLongExtra(EXTRA_SESSION_START_MS, 0L).takeIf { it > 0L }
        val trafficSummary = intent.getStringExtra(EXTRA_TRAFFIC_SUMMARY)?.trim()?.takeIf { it.isNotEmpty() }
        val baseText =
            intent.getStringExtra(EXTRA_TEXT)
                ?: runCatching { EasyTierApp.get().container.vpnController }
                    .getOrNull()
                    ?.takeIf { it.serviceRunning.value }
                    ?.let { controller ->
                        if (controller.isSleeping.value) {
                            getString(controller.currentSleepNotificationTextRes())
                        } else {
                            controller.currentNoTunNotificationText()
                        }
                    }
                ?: getString(R.string.fg_state_running_default)
        val text = formatNotificationText(baseText = baseText, trafficSummary = trafficSummary)
        enterForeground(
            text = text,
            sessionStartWallClockMs = sessionStartMs,
            includeReconnectAction = sessionStartMs != null,
        )
        return START_STICKY
    }

    private suspend fun executeReconnect(controller: VpnController?): ReconnectOutcome {
        val override = reconnectRunner
        if (override != null) {
            return override(controller)
        }
        return (controller ?: EasyTierApp.get().container.vpnController).reconnectRunningNetworks()
    }

    private fun handleReconnectOutcome(
        outcome: ReconnectOutcome,
        controller: VpnController?,
    ) {
        when (outcome) {
            ReconnectOutcome.Reconnected,
            ReconnectOutcome.AlreadyInFlight,
            -> {
                if (reconnectingNotificationVisible) {
                    restoreNotificationFromController(controller)
                }
            }

            ReconnectOutcome.SkippedInactiveOrSleeping,
            ReconnectOutcome.NoRunningNetworks,
            -> {
                restoreNotificationFromController(controller)
            }

            ReconnectOutcome.Failed -> {
                handleReconnectFailure(controller)
            }
        }
    }

    private fun handleReconnectFailure(controller: VpnController?) {
        if (controller != null && !controller.serviceRunning.value) {
            stopped = true
            inForeground = false
            reconnectingNotificationVisible = false
            stopSelf()
            return
        }
        enterForeground(
            text = getString(R.string.vpn_state_reconnect_failed),
            includeReconnectAction = true,
        )
    }

    private fun restoreNotificationFromController(controller: VpnController?) {
        if (controller == null) {
            enterForeground(
                text = getString(R.string.vpn_state_starting),
                includeReconnectAction = true,
            )
            return
        }
        if (!controller.serviceRunning.value) {
            stopped = true
            inForeground = false
            reconnectingNotificationVisible = false
            stopSelf()
            return
        }
        if (controller.isSleeping.value) {
            enterForeground(getString(controller.currentSleepNotificationTextRes()))
            return
        }
        val sessionStartMs = controller.currentSessionStartWallClockMs()
        if (controller.lifecycleState.value == ServiceLifecycleState.Running || sessionStartMs != null) {
            enterForeground(
                text = controller.currentNoTunNotificationText(),
                sessionStartWallClockMs = sessionStartMs,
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
                        priority = NotificationCompat.PRIORITY_LOW,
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
        text: String,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ): Boolean {
        if (!inForeground || stopped || startGate.hasPendingStart()) return false
        val normalizedSessionStartMs = sessionStartWallClockMs?.takeIf { it > 0L }
        val formattedText = formatNotificationText(baseText = text, trafficSummary = trafficSummary)
        val notification =
            buildOngoingNotification(
                channelId = CHANNEL_ID,
                text = formattedText,
                pendingIntents = notificationPendingIntents,
                priority = NotificationCompat.PRIORITY_LOW,
                sessionStartWallClockMs = normalizedSessionStartMs,
                includeReconnectAction = normalizedSessionStartMs != null,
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        scheduleTaskRecovery(
            serviceClass = EasyTierForegroundService::class.java,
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
        stopped = true
        inForeground = false
        startGate.clearPendingStart()
        recoveryJob?.cancel()
        reconnectJob?.cancel()
        scope.cancel()
        runIgnoringExceptions {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EasyTierForegroundService"
        private const val CHANNEL_ID = "easytier_service_channel"
        internal const val NOTIFICATION_ID = 2048
        const val ACTION_STOP = "com.easytier.android.STOP_FOREGROUND_SERVICE"
        const val ACTION_RECOVER = "com.easytier.android.RECOVER_FOREGROUND_SERVICE"
        const val ACTION_RECONNECT = "com.easytier.android.RECONNECT_FOREGROUND_SERVICE"
        private const val RECOVER_ALARM_REQUEST_CODE = 1002
        private const val EXTRA_TEXT = "extra_text"
        const val EXTRA_SESSION_START_MS = "extra_session_start_ms"
        const val EXTRA_TRAFFIC_SUMMARY = "extra_traffic_summary"

        private val startGate = ForegroundStartGate()
        private val activeServiceRef = AtomicReference<WeakReference<EasyTierForegroundService>?>(null)

        internal fun formatNotificationText(
            baseText: String,
            trafficSummary: String?,
        ): String {
            val normalizedTraffic = trafficSummary?.trim()?.takeIf { it.isNotEmpty() }
            return if (normalizedTraffic != null && !baseText.contains(normalizedTraffic)) {
                "$baseText\n$normalizedTraffic"
            } else {
                baseText
            }
        }

        fun updateNotification(
            context: Context,
            text: String,
            sessionStartWallClockMs: Long? = null,
            trafficSummary: String? = null,
        ) {
            val activeService = activeServiceRef.get()?.get()
            if (activeService != null &&
                !startGate.hasPendingStart() &&
                activeService.tryUpdateNotificationInPlace(
                    text = text,
                    sessionStartWallClockMs = sessionStartWallClockMs,
                    trafficSummary = trafficSummary,
                )
            ) {
                return
            }
            start(
                context = context,
                text = text,
                sessionStartWallClockMs = sessionStartWallClockMs,
                trafficSummary = trafficSummary,
            )
        }

        fun start(
            context: Context,
            text: String,
            sessionStartWallClockMs: Long? = null,
            trafficSummary: String? = null,
        ) {
            val intent =
                Intent(context, EasyTierForegroundService::class.java).apply {
                    putExtra(EXTRA_TEXT, text)
                    if (sessionStartWallClockMs != null && sessionStartWallClockMs > 0L) {
                        putExtra(EXTRA_SESSION_START_MS, sessionStartWallClockMs)
                    }
                    trafficSummary?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        putExtra(EXTRA_TRAFFIC_SUMMARY, it)
                    }
                }
            startGate.startForegroundService(context, intent) {
                Log.w(TAG, "启动前台保活服务受限: ${it.message}")
            }
        }

        fun stop(context: Context) {
            startGate.stopOrDefer(context, Intent(context, EasyTierForegroundService::class.java)) {
                Log.w(TAG, "停止前台服务失败: ${it.message}")
            }
        }
    }
}
