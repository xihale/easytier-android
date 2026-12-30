package com.easytier.android.core.security

import android.content.Context
import android.os.SystemClock
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.util.BiometricSecretGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 应用级生物识别 / 设备锁屏会话锁定管理器。
 *
 * - 冷启动且已开启应用锁时立即锁定；
 * - 退到后台时记录单调时钟时间戳，回前台时若超出配置的宽限时长则重新锁定；
 * - 若系统锁屏凭据被移除，自动解锁并关闭应用锁以防永久锁死；
 * - 为快捷设置磁贴提供锁定门控判断。
 */
class AppLockManager internal constructor(
    settingsFlow: Flow<AppSettings>,
    initialSettings: AppSettings,
    private val scope: CoroutineScope,
    private val isDeviceSecure: () -> Boolean,
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
    private val onDisableAppLock: suspend () -> Unit = {},
) {
    private data class LockSettingsSnapshot(
        val appLockEnabled: Boolean,
        val appLockTimeoutSec: Int,
        val lockQuickControls: Boolean,
    ) {
        companion object {
            fun from(settings: AppSettings): LockSettingsSnapshot =
                LockSettingsSnapshot(
                    appLockEnabled = settings.appLockEnabled,
                    appLockTimeoutSec = settings.appLockTimeoutSec,
                    lockQuickControls = settings.lockQuickControls,
                )
        }
    }

    constructor(
        appContext: Context,
        settingsRepository: SettingsRepository,
        scope: CoroutineScope,
    ) : this(
        settingsFlow = settingsRepository.settings,
        initialSettings = settingsRepository.initialSettings(),
        scope = scope,
        isDeviceSecure = { BiometricSecretGuard.isDeviceSecure(appContext) },
        elapsedRealtimeMs = SystemClock::elapsedRealtime,
        onDisableAppLock = { settingsRepository.setAppLockEnabled(false) },
    )

    private val lock = Any()
    private var latestSettings: LockSettingsSnapshot = LockSettingsSnapshot.from(initialSettings)
    private var hasUnlockedThisSession: Boolean = false
    private var backgroundedAtMs: Long? = null

    private val initialDeviceSecure: Boolean =
        if (initialSettings.appLockEnabled) isDeviceSecure() else true

    private val lockedState =
        MutableStateFlow(initialSettings.appLockEnabled && initialDeviceSecure)
    val isLocked: StateFlow<Boolean> = lockedState.asStateFlow()

    init {
        if (initialSettings.appLockEnabled && !initialDeviceSecure) {
            scope.launch { onDisableAppLock() }
        }
        scope.launch {
            settingsFlow
                .map { LockSettingsSnapshot.from(it) }
                .distinctUntilChanged()
                .collect { settings ->
                    onSettingsUpdated(settings)
                }
        }
    }

    private fun onSettingsUpdated(settings: LockSettingsSnapshot) {
        val shouldCheckDeviceSecurity =
            synchronized(lock) {
                val previous = latestSettings
                latestSettings = settings
                if (!settings.appLockEnabled) {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                    false
                } else if (
                    previous.appLockEnabled == settings.appLockEnabled &&
                    previous.appLockTimeoutSec == settings.appLockTimeoutSec
                ) {
                    false
                } else {
                    true
                }
            }
        if (!shouldCheckDeviceSecurity) return

        val deviceSecure = isDeviceSecure()
        var shouldDisableInStore = false
        synchronized(lock) {
            val current = latestSettings
            when {
                !current.appLockEnabled -> {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                }

                !deviceSecure -> {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                    shouldDisableInStore = true
                }

                !hasUnlockedThisSession -> {
                    lockedState.value = true
                }

                else -> {
                    checkTimeoutLocked(current)
                }
            }
        }
        if (shouldDisableInStore) {
            scope.launch { onDisableAppLock() }
        }
    }

    /** 应用从后台切回前台（首帧可见）时调用。 */
    fun onAppForeground() {
        val shouldCheckDeviceSecurity =
            synchronized(lock) {
                if (!latestSettings.appLockEnabled) {
                    lockedState.value = false
                    backgroundedAtMs = null
                    false
                } else {
                    true
                }
            }
        if (!shouldCheckDeviceSecurity) return

        val deviceSecure = isDeviceSecure()
        var shouldDisableInStore = false
        synchronized(lock) {
            val settings = latestSettings
            if (!settings.appLockEnabled) {
                lockedState.value = false
                backgroundedAtMs = null
            } else if (!deviceSecure) {
                lockedState.value = false
                hasUnlockedThisSession = false
                backgroundedAtMs = null
                shouldDisableInStore = true
            } else {
                checkTimeoutLocked(settings)
                if (!lockedState.value) {
                    backgroundedAtMs = null
                }
            }
        }
        if (shouldDisableInStore) {
            scope.launch { onDisableAppLock() }
        }
    }

    /** 所有 Activity 不可见（按 Home、切换系统对话框或息屏）时调用。 */
    fun onAppBackground() {
        val shouldCheckDeviceSecurity =
            synchronized(lock) {
                if (!latestSettings.appLockEnabled) {
                    backgroundedAtMs = null
                    false
                } else {
                    true
                }
            }
        if (!shouldCheckDeviceSecurity) return

        val deviceSecure = isDeviceSecure()
        synchronized(lock) {
            val settings = latestSettings
            if (!settings.appLockEnabled) {
                backgroundedAtMs = null
                return
            }
            if (!deviceSecure) {
                lockedState.value = false
                backgroundedAtMs = null
                return
            }
            if (settings.appLockTimeoutSec <= 0) {
                lockedState.value = true
                backgroundedAtMs = null
            } else if (!lockedState.value && backgroundedAtMs == null) {
                backgroundedAtMs = elapsedRealtimeMs()
            }
        }
    }

    /** 用户通过系统生物识别或设备凭据解锁成功。 */
    fun onUnlocked() {
        synchronized(lock) {
            hasUnlockedThisSession = true
            backgroundedAtMs = null
            lockedState.value = false
        }
    }

    /** 用户在安全设置页通过身份校验后开启应用锁：保持当前会话已解锁。 */
    fun onAppLockEnabledInSession() {
        synchronized(lock) {
            latestSettings = latestSettings.copy(appLockEnabled = true)
            hasUnlockedThisSession = true
            backgroundedAtMs = null
            lockedState.value = false
        }
    }

    /** 用户在安全设置页关闭应用锁。 */
    fun onAppLockDisabled() {
        synchronized(lock) {
            latestSettings = latestSettings.copy(appLockEnabled = false)
            hasUnlockedThisSession = false
            backgroundedAtMs = null
            lockedState.value = false
        }
    }

    /** 立即锁定当前会话（需已开启应用锁且设备有锁屏凭据）。 */
    fun lockNow() {
        val appLockEnabled = synchronized(lock) { latestSettings.appLockEnabled }
        if (!appLockEnabled) return

        val deviceSecure = isDeviceSecure()
        if (!deviceSecure) return

        synchronized(lock) {
            if (latestSettings.appLockEnabled) {
                backgroundedAtMs = null
                lockedState.value = true
            }
        }
    }

    /**
     * 判断快捷设置磁贴点击是否应被应用锁拦截。
     * 调用时会先按最新设置与后台宽限计时器刷新锁定状态。
     */
    fun shouldBlockQuickControl(settings: AppSettings? = null): Boolean {
        val incomingSnapshot = settings?.let(LockSettingsSnapshot::from)
        val shouldCheckDeviceSecurity =
            synchronized(lock) {
                val effective =
                    if (incomingSnapshot != null) {
                        latestSettings = incomingSnapshot
                        incomingSnapshot
                    } else {
                        latestSettings
                    }
                effective.appLockEnabled && effective.lockQuickControls
            }
        if (!shouldCheckDeviceSecurity) return false

        val deviceSecure = isDeviceSecure()
        var shouldDisableInStore = false
        val blocked =
            synchronized(lock) {
                val current = latestSettings
                if (!current.appLockEnabled || !current.lockQuickControls) {
                    false
                } else if (!deviceSecure) {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                    shouldDisableInStore = true
                    false
                } else {
                    if (!hasUnlockedThisSession) {
                        lockedState.value = true
                    } else {
                        checkTimeoutLocked(current)
                    }
                    lockedState.value
                }
            }
        if (shouldDisableInStore) {
            scope.launch { onDisableAppLock() }
        }
        return blocked
    }

    private fun checkTimeoutLocked(settings: LockSettingsSnapshot) {
        if (lockedState.value) return
        val bgAt = backgroundedAtMs ?: return
        val timeoutMs = settings.appLockTimeoutSec.coerceAtLeast(0) * 1_000L
        val elapsed = (elapsedRealtimeMs() - bgAt).coerceAtLeast(0L)
        if (elapsed >= timeoutMs) {
            lockedState.value = true
            backgroundedAtMs = null
        }
    }
}
