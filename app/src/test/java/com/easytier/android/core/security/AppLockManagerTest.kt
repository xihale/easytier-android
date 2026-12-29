package com.easytier.android.core.security

import com.easytier.android.data.store.AppLockTimeout
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppLockManagerTest {
    @Test
    fun `cold start locks immediately when app lock is enabled and device is secure`() =
        runTest(UnconfinedTestDispatcher()) {
            val settings = MutableStateFlow(AppSettings(appLockEnabled = true))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = { true },
                )

            assertTrue(manager.isLocked.value)

            manager.onUnlocked()
            assertFalse(manager.isLocked.value)
        }

    @Test
    fun `cold start stays unlocked when app lock is disabled`() =
        runTest(UnconfinedTestDispatcher()) {
            val settings = MutableStateFlow(AppSettings(appLockEnabled = false))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = { true },
                )

            assertFalse(manager.isLocked.value)
        }

    @Test
    fun `cold start locks once datastore emits appLockEnabled true even if initial cache was false`() =
        runTest(UnconfinedTestDispatcher()) {
            val settings = MutableStateFlow(AppSettings(appLockEnabled = false))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = AppSettings(appLockEnabled = false),
                    scope = backgroundScope,
                    isDeviceSecure = { true },
                )
            assertFalse(manager.isLocked.value)

            settings.value = AppSettings(appLockEnabled = true)
            assertTrue(manager.isLocked.value)
        }

    @Test
    fun `enabling app lock in session keeps user unlocked until background grace timer expires`() =
        runTest(UnconfinedTestDispatcher()) {
            var nowMs = 1_000L
            val settings = MutableStateFlow(AppSettings(appLockEnabled = false, appLockTimeoutSec = 60))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = { true },
                    elapsedRealtimeMs = { nowMs },
                )

            manager.onAppLockEnabledInSession()
            settings.value = settings.value.copy(appLockEnabled = true)
            assertFalse(manager.isLocked.value)

            // Brief switch to VPN consent / file picker (59s < 60s grace window) stays unlocked
            manager.onAppBackground()
            nowMs += 59_000L
            manager.onAppForeground()
            assertFalse(manager.isLocked.value)

            // Returning at or after 60s re-locks
            manager.onAppBackground()
            nowMs += 60_000L
            manager.onAppForeground()
            assertTrue(manager.isLocked.value)
        }

    @Test
    fun `immediate timeout locks immediately when entering background`() =
        runTest(UnconfinedTestDispatcher()) {
            var nowMs = 10_000L
            val settings =
                MutableStateFlow(
                    AppSettings(
                        appLockEnabled = true,
                        appLockTimeoutSec = AppLockTimeout.IMMEDIATE_SEC,
                    ),
                )
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = { true },
                    elapsedRealtimeMs = { nowMs },
                )

            manager.onUnlocked()
            assertFalse(manager.isLocked.value)

            manager.onAppBackground()
            assertTrue(manager.isLocked.value)

            nowMs += 100L
            manager.onAppForeground()
            assertTrue(manager.isLocked.value)
        }

    @Test
    fun `removing OS device screen lock unlocks immediately and disables app lock to avoid lockout`() =
        runTest(UnconfinedTestDispatcher()) {
            var deviceSecure = true
            var disableCalls = 0
            val settings = MutableStateFlow(AppSettings(appLockEnabled = true))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = { deviceSecure },
                    onDisableAppLock = {
                        disableCalls++
                        settings.value = settings.value.copy(appLockEnabled = false)
                    },
                )

            assertTrue(manager.isLocked.value)

            // User removes Android PIN / pattern / biometric at OS level and returns to app
            deviceSecure = false
            manager.onAppForeground()

            assertFalse(manager.isLocked.value)
            assertEquals(1, disableCalls)
            assertFalse(settings.value.appLockEnabled)
        }

    @Test
    fun `quick control guard blocks when locked or grace expired and allows when unlocked or disabled`() =
        runTest(UnconfinedTestDispatcher()) {
            var nowMs = 5_000L
            val settings =
                MutableStateFlow(
                    AppSettings(
                        appLockEnabled = true,
                        appLockTimeoutSec = 30,
                        lockQuickControls = true,
                    ),
                )
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = { true },
                    elapsedRealtimeMs = { nowMs },
                )

            // Locked on cold start -> quick controls blocked
            assertTrue(manager.shouldBlockQuickControl(settings.value))

            // Unlocked -> quick controls allowed
            manager.onUnlocked()
            assertFalse(manager.shouldBlockQuickControl(settings.value))

            // Backgrounded within grace window -> still allowed
            manager.onAppBackground()
            nowMs += 10_000L
            assertFalse(manager.shouldBlockQuickControl(settings.value))

            // Backgrounded past 30s grace window -> blocked
            nowMs += 25_000L
            assertTrue(manager.shouldBlockQuickControl(settings.value))
            assertTrue(manager.isLocked.value)

            // Disabling lockQuickControls allows tile even while app is locked
            val unlockedQuick = settings.value.copy(lockQuickControls = false)
            assertFalse(manager.shouldBlockQuickControl(unlockedQuick))
        }
}
