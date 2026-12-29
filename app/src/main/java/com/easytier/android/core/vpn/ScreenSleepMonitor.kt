package com.easytier.android.core.vpn

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.TimeZone

internal data class ScreenSleepSnapshot(
    val screenInteractive: Boolean,
    val userUnlocked: Boolean = screenInteractive,
    val isCharging: Boolean,
    val isWirelessDebugging: Boolean,
) {
    /** 仅当屏幕处于交互态且锁屏已解除时，才视为用户正在主动使用设备。 */
    val isUserEngaged: Boolean
        get() = screenInteractive && userUnlocked
}

internal sealed interface SleepDecision {
    data object Awake : SleepDecision

    data object SleepNow : SleepDecision

    data class SleepAfter(
        val delayMs: Long,
    ) : SleepDecision
}

/** 纯函数：判断给定分钟数 [minuteOfDay] (0..1439) 是否落在生效时段内（支持跨午夜，如 23:00 → 07:00）。 */
internal fun isInSleepSchedule(
    minuteOfDay: Int,
    startMinutes: Int,
    endMinutes: Int,
): Boolean {
    if (startMinutes == endMinutes) return false
    val m = ((minuteOfDay % 1440) + 1440) % 1440
    val s = ((startMinutes % 1440) + 1440) % 1440
    val e = ((endMinutes % 1440) + 1440) % 1440
    return if (s < e) {
        m in s until e
    } else {
        m >= s || m < e
    }
}

/** 格式化当日分钟数为 `HH:mm`。 */
internal fun formatMinutesOfDay(minutes: Int): String {
    val normalized = ((minutes % 1440) + 1440) % 1440
    return "%02d:%02d".format(normalized / 60, normalized % 60)
}

/** 计算给定墙钟时间在 [zone] 下的当日分钟数 (0..1439)。 */
internal fun currentMinuteOfDay(
    nowMillis: Long,
    zone: TimeZone = TimeZone.getDefault(),
): Int {
    val cal = Calendar.getInstance(zone).apply { timeInMillis = nowMillis }
    return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
}

/** 计算距离下一个生效时段边界（开始或结束时刻）的毫秒数。 */
internal fun millisUntilNextScheduleBoundary(
    nowMillis: Long,
    startMinutes: Int,
    endMinutes: Int,
    zone: TimeZone = TimeZone.getDefault(),
): Long? {
    if (startMinutes == endMinutes) return null
    val candidates =
        listOf(
            nextOccurrenceMillis(nowMillis, startMinutes, zone),
            nextOccurrenceMillis(nowMillis, endMinutes, zone),
        )
    return candidates.minOrNull()?.let { (it - nowMillis).coerceAtLeast(1_000L) }
}

private fun nextOccurrenceMillis(
    nowMillis: Long,
    targetMinutes: Int,
    zone: TimeZone,
): Long {
    val normalized = ((targetMinutes % 1440) + 1440) % 1440
    val cal =
        Calendar.getInstance(zone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, normalized / 60)
            set(Calendar.MINUTE, normalized % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    if (cal.timeInMillis <= nowMillis) {
        cal.add(Calendar.DAY_OF_YEAR, 1)
    }
    return cal.timeInMillis
}

/**
 * 纯函数：评估「息屏状态下无流量休眠 + 可选生效时段」的下一步决策。
 *
 * 规则：
 * 1. 服务未运行、未开启无流量休眠、当前亮屏且已解锁、启用了「充电时不休眠」且正在充电，
 *    或启用了「无线调试时不休眠」且检测到无线调试已开启 → [SleepDecision.Awake]；
 * 2. 若启用了生效时段且当前不在该时段内 → [SleepDecision.Awake]；
 * 3. 若无有效流量时长已达到阈值 → [SleepDecision.SleepNow]；否则返回剩余等待时间 [SleepDecision.SleepAfter]。
 */
internal fun isKeepAwakeHeld(
    keepAwakeWhileCharging: Boolean,
    isCharging: Boolean,
    keepAwakeOnWirelessDebugging: Boolean,
    isWirelessDebugging: Boolean,
): Boolean =
    (keepAwakeWhileCharging && isCharging) ||
        (keepAwakeOnWirelessDebugging && isWirelessDebugging)

internal fun computeSleepDecision(
    serviceRunning: Boolean,
    screenInteractive: Boolean,
    userUnlocked: Boolean = screenInteractive,
    keepAwakeWhileCharging: Boolean,
    isCharging: Boolean,
    keepAwakeOnWirelessDebugging: Boolean = false,
    isWirelessDebugging: Boolean = false,
    idleSleepMinutes: Int,
    lastActiveTrafficAtMs: Long,
    nowElapsedMs: Long,
    sleepScheduleEnabled: Boolean,
    sleepScheduleStartMinutes: Int,
    sleepScheduleEndMinutes: Int,
    minuteOfDay: Int,
): SleepDecision {
    val userEngaged = screenInteractive && userUnlocked
    if (!serviceRunning || idleSleepMinutes <= 0 || userEngaged) return SleepDecision.Awake
    if (
        isKeepAwakeHeld(
            keepAwakeWhileCharging = keepAwakeWhileCharging,
            isCharging = isCharging,
            keepAwakeOnWirelessDebugging = keepAwakeOnWirelessDebugging,
            isWirelessDebugging = isWirelessDebugging,
        )
    ) {
        return SleepDecision.Awake
    }

    if (sleepScheduleEnabled &&
        !isInSleepSchedule(minuteOfDay, sleepScheduleStartMinutes, sleepScheduleEndMinutes)
    ) {
        return SleepDecision.Awake
    }

    if (lastActiveTrafficAtMs <= 0L) return SleepDecision.Awake
    val thresholdMs = idleSleepMinutes.coerceIn(1, 240) * 60_000L
    val elapsedIdleMs = (nowElapsedMs - lastActiveTrafficAtMs).coerceAtLeast(0L)
    val remainingMs = thresholdMs - elapsedIdleMs
    return if (remainingMs <= 0L) {
        SleepDecision.SleepNow
    } else {
        SleepDecision.SleepAfter(remainingMs)
    }
}

internal interface ScreenSleepController {
    val isStarted: Boolean
    val screenInteractive: Boolean
    val userUnlocked: Boolean
        get() = screenInteractive
    val isUserEngaged: Boolean
        get() = screenInteractive && userUnlocked

    fun start()

    fun stop()

    fun currentSnapshot(): ScreenSleepSnapshot

    fun refresh(): ScreenSleepSnapshot
}

/**
 * 亮屏、充电与时间变更监听器。
 *
 * 动态注册系统受保护广播（`ACTION_SCREEN_ON` 无法静态注册），
 * 为 [VpnController] 提供休眠唤醒与时段/充电重评信号。
 */
internal typealias ScreenSleepMonitorPort = ScreenSleepController

internal class ScreenSleepMonitor(
    context: Context,
    private val onStateChanged: (state: ScreenSleepSnapshot) -> Unit,
) : ScreenSleepController {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val keyguardManager = appContext.getSystemService(KeyguardManager::class.java)

    @Volatile
    private var registered = false

    @Volatile
    private var observerRegistered = false

    override val isStarted: Boolean
        get() = registered

    @Volatile
    override var screenInteractive: Boolean = true
        private set

    @Volatile
    override var userUnlocked: Boolean = true
        private set

    @Volatile
    var isCharging: Boolean = false
        private set

    @Volatile
    var isWirelessDebugging: Boolean = false
        private set

    override fun currentSnapshot() =
        ScreenSleepSnapshot(
            screenInteractive = screenInteractive,
            userUnlocked = userUnlocked,
            isCharging = isCharging,
            isWirelessDebugging = isWirelessDebugging,
        )

    private val wirelessDebuggingObserver =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val enabled = queryWirelessDebugging()
                if (enabled != isWirelessDebugging) {
                    isWirelessDebugging = enabled
                    onStateChanged(currentSnapshot())
                }
            }
        }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenInteractive = false
                        userUnlocked = false
                        onStateChanged(currentSnapshot())
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        screenInteractive = true
                        userUnlocked = !queryKeyguardLocked()
                        onStateChanged(currentSnapshot())
                    }

                    Intent.ACTION_USER_PRESENT -> {
                        screenInteractive = true
                        userUnlocked = true
                        onStateChanged(currentSnapshot())
                    }

                    Intent.ACTION_POWER_CONNECTED -> {
                        isCharging = true
                        onStateChanged(currentSnapshot())
                    }

                    Intent.ACTION_POWER_DISCONNECTED -> {
                        isCharging = false
                        onStateChanged(currentSnapshot())
                    }

                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    -> {
                        onStateChanged(currentSnapshot())
                    }
                }
            }
        }

    /** 开始监听（幂等）。 */
    override fun start() {
        if (registered) return
        refresh()
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            registered = true
        }.onFailure {
            Log.w(TAG, "注册亮屏/充电/时间广播监听失败: ${it.message}")
        }
        if (!observerRegistered) {
            runCatching {
                val uri = Settings.Global.getUriFor(ADB_WIFI_ENABLED)
                if (uri != null) {
                    appContext.contentResolver.registerContentObserver(
                        uri,
                        false,
                        wirelessDebuggingObserver,
                    )
                    observerRegistered = true
                }
            }.onFailure {
                Log.w(TAG, "注册无线调试状态监听失败: ${it.message}")
            }
        }
    }

    /** 停止监听（幂等）。 */
    override fun stop() {
        if (registered) {
            registered = false
            runCatching {
                appContext.unregisterReceiver(receiver)
            }.onFailure {
                Log.w(TAG, "注销亮屏/充电/时间广播监听失败: ${it.message}")
            }
        }
        if (observerRegistered) {
            observerRegistered = false
            runCatching {
                appContext.contentResolver.unregisterContentObserver(wirelessDebuggingObserver)
            }.onFailure {
                Log.w(TAG, "注销无线调试状态监听失败: ${it.message}")
            }
        }
    }

    /** 主动刷新当前状态快照。 */
    override fun refresh(): ScreenSleepSnapshot {
        val interactive = queryScreenInteractive()
        screenInteractive = interactive
        userUnlocked = interactive && !queryKeyguardLocked()
        isCharging = queryCharging()
        isWirelessDebugging = queryWirelessDebugging()
        return currentSnapshot()
    }

    private fun queryScreenInteractive(): Boolean = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true)

    private fun queryKeyguardLocked(): Boolean = runCatching { keyguardManager?.isKeyguardLocked ?: false }.getOrDefault(false)

    private fun queryCharging(): Boolean =
        runCatching {
            val battery =
                appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    ?: return false
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                plugged != 0
        }.getOrDefault(false)

    private fun queryWirelessDebugging(): Boolean =
        runCatching {
            Settings.Global.getInt(appContext.contentResolver, ADB_WIFI_ENABLED, 0) == 1
        }.getOrDefault(false)

    companion object {
        private const val TAG = "ScreenSleepMonitor"
        internal const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    }
}
