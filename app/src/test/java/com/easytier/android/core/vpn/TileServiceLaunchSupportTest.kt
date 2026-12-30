package com.easytier.android.core.vpn

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.data.store.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ControllableShadowTileService::class])
class TileServiceLaunchSupportTest {
    private lateinit var app: EasyTierApp
    private lateinit var service: AutoTunnelTileService
    private lateinit var shadowTileService: ControllableShadowTileService
    private lateinit var mainHandler: Handler

    @Before
    fun setUp() {
        ShadowToast.reset()
        app = RuntimeEnvironment.getApplication() as EasyTierApp
        service = Robolectric.buildService(AutoTunnelTileService::class.java).create().get()
        shadowTileService = Shadow.extract(service)
        mainHandler = Handler(Looper.getMainLooper())
    }

    @After
    fun tearDown() {
        app.container.appLockManager.onAppLockDisabled()
        ShadowToast.reset()
    }

    @Test
    fun `createMainActivityLaunchIntent targets MainActivity with new task and clear top flags`() {
        val intent = service.createMainActivityLaunchIntent()

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            intent.flags,
        )
    }

    @Test
    @Config(sdk = [34])
    fun `startActivityAndCollapseCompat uses immutable PendingIntent on API 34`() {
        val launchIntent = service.createMainActivityLaunchIntent()

        service.startActivityAndCollapseCompat(
            intent = launchIntent,
            requestCode = 1005,
            logTag = "TestTag",
            failureLogMessage = "launch failed",
        )

        assertEquals(1, shadowTileService.startActivityAndCollapseCalls)
        assertNull(shadowTileService.lastStartedIntent)
        val pendingIntent = shadowTileService.lastStartedPendingIntent
        assertNotNull("Expected PendingIntent on API 34", pendingIntent)
        val shadowPendingIntent = shadowOf(pendingIntent)
        assertEquals(1005, shadowPendingIntent.requestCode)
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            shadowPendingIntent.flags,
        )
        assertEquals(MainActivity::class.java.name, shadowPendingIntent.savedIntent.component?.className)
    }

    @Test
    @Config(sdk = [33])
    fun `startActivityAndCollapseCompat uses legacy Intent overload before API 34`() {
        val launchIntent = service.createMainActivityLaunchIntent()

        service.startActivityAndCollapseCompat(
            intent = launchIntent,
            requestCode = 1003,
            logTag = "TestTag",
            failureLogMessage = "launch failed",
        )

        assertEquals(1, shadowTileService.startActivityAndCollapseCalls)
        assertNull(shadowTileService.lastStartedPendingIntent)
        val startedIntent = shadowTileService.lastStartedIntent
        assertNotNull("Expected direct Intent before API 34", startedIntent)
        assertEquals(MainActivity::class.java.name, startedIntent?.component?.className)
    }

    @Test
    fun `launchActivityAndShowToast launches activity and posts short and long toasts`() {
        service.launchActivityAndShowToast(
            intent = service.createMainActivityLaunchIntent(),
            requestCode = 1005,
            logTag = "TestTag",
            failureLogMessage = "launch failed",
            mainHandler = mainHandler,
            toastResId = R.string.tile_no_network,
        )
        ShadowLooper.idleMainLooper()

        assertEquals(1, shadowTileService.startActivityAndCollapseCalls)
        assertEquals(app.getString(R.string.tile_no_network), ShadowToast.getTextOfLatestToast())
        assertEquals(Toast.LENGTH_SHORT, ShadowToast.getLatestToast().duration)

        ShadowToast.reset()
        service.launchActivityAndShowToast(
            intent = VpnGrantTrampolineActivity.createIntent(service),
            requestCode = 1002,
            logTag = "TestTag",
            failureLogMessage = "permission launch failed",
            mainHandler = mainHandler,
            toastResId = R.string.tile_need_vpn_permission,
            toastDuration = Toast.LENGTH_LONG,
        )
        ShadowLooper.idleMainLooper()

        assertEquals(2, shadowTileService.startActivityAndCollapseCalls)
        assertEquals(app.getString(R.string.tile_need_vpn_permission), ShadowToast.getTextOfLatestToast())
        assertEquals(Toast.LENGTH_LONG, ShadowToast.getLatestToast().duration)
    }

    @Test
    fun `blockQuickControlIfAppLocked returns false without launching when unlocked`() {
        val settings = AppSettings(appLockEnabled = false, lockQuickControls = true)

        val blocked =
            service.blockQuickControlIfAppLocked(
                container = app.container,
                settings = settings,
                requestCode = 1005,
                logTag = "TestTag",
                mainHandler = mainHandler,
            )
        ShadowLooper.idleMainLooper()

        assertFalse(blocked)
        assertEquals(0, shadowTileService.startActivityAndCollapseCalls)
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `blockQuickControlIfAppLocked launches MainActivity and shows toast when locked`() {
        val km = app.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setIsDeviceSecure(true)
        app.container.appLockManager.lockNow()
        val settings = AppSettings(appLockEnabled = true, lockQuickControls = true)

        val blocked =
            service.blockQuickControlIfAppLocked(
                container = app.container,
                settings = settings,
                requestCode = 1005,
                logTag = "TestTag",
                mainHandler = mainHandler,
            )
        ShadowLooper.idleMainLooper()

        assertTrue(blocked)
        assertEquals(1, shadowTileService.startActivityAndCollapseCalls)
        val pendingIntent = shadowTileService.lastStartedPendingIntent
        assertNotNull(pendingIntent)
        val shadowPendingIntent = shadowOf(pendingIntent)
        assertEquals(1005, shadowPendingIntent.requestCode)
        assertEquals(MainActivity::class.java.name, shadowPendingIntent.savedIntent.component?.className)
        assertEquals(
            app.getString(R.string.security_quick_control_locked_toast),
            ShadowToast.getTextOfLatestToast(),
        )
        assertEquals(Toast.LENGTH_SHORT, ShadowToast.getLatestToast().duration)
    }
}
