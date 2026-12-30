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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `cold start invokes isDeviceSecure only once and disables app lock on insecure device`() =
        runTest(UnconfinedTestDispatcher()) {
            val secureChecks = AtomicInteger(0)
            val secureSettings = MutableStateFlow(AppSettings(appLockEnabled = true))
            val secureManager =
                AppLockManager(
                    settingsFlow = secureSettings,
                    initialSettings = secureSettings.value,
                    scope = backgroundScope,
                    isDeviceSecure = {
                        secureChecks.incrementAndGet()
                        true
                    },
                )

            assertTrue(secureManager.isLocked.value)
            assertEquals(1, secureChecks.get())

            val insecureChecks = AtomicInteger(0)
            val disableCalls = AtomicInteger(0)
            val insecureSettings = MutableStateFlow(AppSettings(appLockEnabled = true))
            val insecureManager =
                AppLockManager(
                    settingsFlow = insecureSettings,
                    initialSettings = insecureSettings.value,
                    scope = backgroundScope,
                    isDeviceSecure = {
                        insecureChecks.incrementAndGet()
                        false
                    },
                    onDisableAppLock = {
                        disableCalls.incrementAndGet()
                        insecureSettings.value = insecureSettings.value.copy(appLockEnabled = false)
                    },
                )

            assertFalse(insecureManager.isLocked.value)
            assertEquals(1, insecureChecks.get())
            assertEquals(1, disableCalls.get())
            assertFalse(insecureSettings.value.appLockEnabled)
        }

    @Test
    fun `unrelated settings emissions do not invoke isDeviceSecure`() =
        runTest(UnconfinedTestDispatcher()) {
            val checks = AtomicInteger(0)
            val settings = MutableStateFlow(AppSettings(appLockEnabled = true, appLockTimeoutSec = 60))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = {
                        checks.incrementAndGet()
                        true
                    },
                )

            assertTrue(manager.isLocked.value)
            assertEquals(1, checks.get())

            settings.value = settings.value.copy(themeMode = "dark")
            settings.value = settings.value.copy(pinnedPeers = setOf("peer-1"))
            settings.value = settings.value.copy(lastUpdateCheckAt = 123_456L)
            settings.value = settings.value.copy(serviceDesiredRunning = true)
            settings.value = settings.value.copy(lockQuickControls = true)

            assertEquals(1, checks.get())
            assertTrue(manager.isLocked.value)
        }

    @Test
    fun `onUnlocked does not block while isDeviceSecure runs on another thread and stale IPC does not relock`() =
        runTest(UnconfinedTestDispatcher()) {
            val blockNextIpc = AtomicBoolean(false)
            val ipcEntered = CountDownLatch(1)
            val releaseIpc = CountDownLatch(1)
            val settings = MutableStateFlow(AppSettings(appLockEnabled = false, appLockTimeoutSec = 60))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = {
                        if (blockNextIpc.get()) {
                            ipcEntered.countDown()
                            assertTrue(releaseIpc.await(5, TimeUnit.SECONDS))
                        }
                        true
                    },
                )

            blockNextIpc.set(true)
            val ipcThread =
                Thread {
                    settings.value = settings.value.copy(appLockEnabled = true)
                }
            ipcThread.start()
            assertTrue(ipcEntered.await(5, TimeUnit.SECONDS))

            val unlockFinished = CountDownLatch(1)
            val unlockThread =
                Thread {
                    manager.onUnlocked()
                    unlockFinished.countDown()
                }
            unlockThread.start()

            assertTrue(
                "onUnlocked() should not block while isDeviceSecure() is in flight",
                unlockFinished.await(2, TimeUnit.SECONDS),
            )
            assertFalse(manager.isLocked.value)

            releaseIpc.countDown()
            ipcThread.join(5_000)
            unlockThread.join(5_000)

            assertFalse(manager.isLocked.value)
        }

    @Test
    fun `onAppLockDisabled while isDeviceSecure is in flight stays unlocked and skips disable callback`() =
        runTest(UnconfinedTestDispatcher()) {
            val blockNextIpc = AtomicBoolean(false)
            val ipcEntered = CountDownLatch(1)
            val releaseIpc = CountDownLatch(1)
            val disableCalls = AtomicInteger(0)
            val settings = MutableStateFlow(AppSettings(appLockEnabled = true, appLockTimeoutSec = 60))
            val manager =
                AppLockManager(
                    settingsFlow = settings,
                    initialSettings = settings.value,
                    scope = backgroundScope,
                    isDeviceSecure = {
                        if (blockNextIpc.get()) {
                            ipcEntered.countDown()
                            assertTrue(releaseIpc.await(5, TimeUnit.SECONDS))
                            false
                        } else {
                            true
                        }
                    },
                    onDisableAppLock = {
                        disableCalls.incrementAndGet()
                    },
                )

            blockNextIpc.set(true)
            val foregroundThread = Thread { manager.onAppForeground() }
            foregroundThread.start()
            assertTrue(ipcEntered.await(5, TimeUnit.SECONDS))

            val disableFinished = CountDownLatch(1)
            val disableThread =
                Thread {
                    manager.onAppLockDisabled()
                    disableFinished.countDown()
                }
            disableThread.start()

            assertTrue(
                "onAppLockDisabled() should not block while isDeviceSecure() is in flight",
                disableFinished.await(2, TimeUnit.SECONDS),
            )

            releaseIpc.countDown()
            foregroundThread.join(5_000)
            disableThread.join(5_000)

            assertFalse(manager.isLocked.value)
            assertEquals(0, disableCalls.get())
        }
}
