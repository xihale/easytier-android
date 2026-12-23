package com.easytier.android.core.vpn

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenSleepMonitorTest {
    @Test
    fun lockedScreenOnKeepsUserDisengagedUntilUserPresent() {
        val app: Application = RuntimeEnvironment.getApplication()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguardManager = app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val shadowPower = shadowOf(powerManager)
        val shadowKeyguard = shadowOf(keyguardManager)

        shadowPower.setIsInteractive(false)
        shadowKeyguard.setKeyguardLocked(true)

        val snapshots = mutableListOf<ScreenSleepSnapshot>()
        val monitor = ScreenSleepMonitor(app) { snapshots.add(it) }
        monitor.start()
        try {
            assertTrue("ScreenSleepMonitor should register receiver", monitor.isStarted)
            assertFalse(monitor.currentSnapshot().screenInteractive)
            assertFalse(monitor.currentSnapshot().userUnlocked)
            assertFalse(monitor.currentSnapshot().isUserEngaged)

            // Brief lock-screen wake while keyguard is locked
            shadowPower.setIsInteractive(true)
            shadowKeyguard.setKeyguardLocked(true)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(Looper.getMainLooper()).idle()

            val lockedWake = snapshots.last()
            assertTrue(lockedWake.screenInteractive)
            assertFalse(lockedWake.userUnlocked)
            assertFalse(lockedWake.isUserEngaged)

            // User unlocks the device -> ACTION_USER_PRESENT
            shadowKeyguard.setKeyguardLocked(false)
            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()

            val unlocked = snapshots.last()
            assertTrue(unlocked.screenInteractive)
            assertTrue(unlocked.userUnlocked)
            assertTrue(unlocked.isUserEngaged)

            // Screen turns off -> non-interactive and locked
            shadowPower.setIsInteractive(false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()

            val screenOff = snapshots.last()
            assertFalse(screenOff.screenInteractive)
            assertFalse(screenOff.userUnlocked)
            assertFalse(screenOff.isUserEngaged)
        } finally {
            monitor.stop()
        }
    }

    @Test
    fun noKeyguardScreenOnMarksUserUnlockedImmediately() {
        val app: Application = RuntimeEnvironment.getApplication()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguardManager = app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val shadowPower = shadowOf(powerManager)
        val shadowKeyguard = shadowOf(keyguardManager)

        shadowPower.setIsInteractive(false)
        shadowKeyguard.setKeyguardLocked(false)

        val snapshots = mutableListOf<ScreenSleepSnapshot>()
        val monitor = ScreenSleepMonitor(app) { snapshots.add(it) }
        monitor.start()
        try {
            assertTrue("ScreenSleepMonitor should register receiver", monitor.isStarted)
            assertFalse(monitor.currentSnapshot().isUserEngaged)

            shadowPower.setIsInteractive(true)
            shadowKeyguard.setKeyguardLocked(false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(Looper.getMainLooper()).idle()

            val wake = snapshots.last()
            assertTrue(wake.screenInteractive)
            assertTrue(wake.userUnlocked)
            assertTrue(wake.isUserEngaged)
        } finally {
            monitor.stop()
        }
    }

    @Test
    fun refreshQueriesPowerManagerAndKeyguardManager() {
        val app: Application = RuntimeEnvironment.getApplication()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguardManager = app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val shadowPower = shadowOf(powerManager)
        val shadowKeyguard = shadowOf(keyguardManager)

        val monitor = ScreenSleepMonitor(app) {}

        shadowPower.setIsInteractive(true)
        shadowKeyguard.setKeyguardLocked(true)
        val lockedSnapshot = monitor.refresh()
        assertTrue(lockedSnapshot.screenInteractive)
        assertFalse(lockedSnapshot.userUnlocked)
        assertFalse(lockedSnapshot.isUserEngaged)

        shadowPower.setIsInteractive(true)
        shadowKeyguard.setKeyguardLocked(false)
        val unlockedSnapshot = monitor.refresh()
        assertTrue(unlockedSnapshot.screenInteractive)
        assertTrue(unlockedSnapshot.userUnlocked)
        assertTrue(unlockedSnapshot.isUserEngaged)

        shadowPower.setIsInteractive(false)
        shadowKeyguard.setKeyguardLocked(false)
        val offSnapshot = monitor.refresh()
        assertFalse(offSnapshot.screenInteractive)
        assertFalse(offSnapshot.userUnlocked)
        assertFalse(offSnapshot.isUserEngaged)
    }
}
