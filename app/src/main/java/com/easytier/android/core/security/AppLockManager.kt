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
    private var latestSettings: AppSettings = initialSettings
    private var hasUnlockedThisSession: Boolean = false
    private var backgroundedAtMs: Long? = null

    private val lockedState =
        MutableStateFlow(initialSettings.appLockEnabled && isDeviceSecure())
    val isLocked: StateFlow<Boolean> = lockedState.asStateFlow()

    init {
        scope.launch {
            settingsFlow.collect { settings ->
                onSettingsUpdated(settings)
            }
        }
    }

    private fun onSettingsUpdated(settings: AppSettings) {
        var shouldDisableInStore = false
        synchronized(lock) {
            latestSettings = settings
            when {
                !settings.appLockEnabled -> {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                }

                !isDeviceSecure() -> {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                    shouldDisableInStore = true
                }

                !hasUnlockedThisSession -> {
                    lockedState.value = true
                }

                else -> {
                    checkTimeoutLocked(settings)
                }
            }
        }
        if (shouldDisableInStore) {
            scope.launch { onDisableAppLock() }
        }
    }

    /** 应用从后台切回前台（首帧可见）时调用。 */
    fun onAppForeground() {
        var shouldDisableInStore = false
        synchronized(lock) {
            val settings = latestSettings
            if (!settings.appLockEnabled) {
                lockedState.value = false
                backgroundedAtMs = null
                return
            }
            if (!isDeviceSecure()) {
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
        synchronized(lock) {
            val settings = latestSettings
            if (!settings.appLockEnabled) {
                backgroundedAtMs = null
                return
            }
            if (!isDeviceSecure()) {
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
        synchronized(lock) {
            if (latestSettings.appLockEnabled && isDeviceSecure()) {
                backgroundedAtMs = null
                lockedState.value = true
            }
        }
    }

    /**
     * 判断快捷设置磁贴点击是否应被应用锁拦截。
     * 调用时会先按最新设置与后台宽限计时器刷新锁定状态。
     */
    fun shouldBlockQuickControl(settings: AppSettings = latestSettings): Boolean {
        var shouldDisableInStore = false
        val blocked =
            synchronized(lock) {
                latestSettings = settings
                if (!settings.appLockEnabled || !settings.lockQuickControls) {
                    false
                } else if (!isDeviceSecure()) {
                    lockedState.value = false
                    hasUnlockedThisSession = false
                    backgroundedAtMs = null
                    shouldDisableInStore = true
                    false
                } else {
                    if (!hasUnlockedThisSession) {
                        lockedState.value = true
                    } else {
                        checkTimeoutLocked(settings)
                    }
                    lockedState.value
                }
            }
        if (shouldDisableInStore) {
            scope.launch { onDisableAppLock() }
        }
        return blocked
    }

    private fun checkTimeoutLocked(settings: AppSettings) {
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
