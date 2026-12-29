package com.easytier.android.core.vpn

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.Intent
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class AutoTunnelServiceBroadcastTest {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun setLocationEnabled(enabled: Boolean) {
        val lm = app.getSystemService(LocationManager::class.java)
        shadowOf(lm).setLocationEnabled(enabled)
    }

    @Test
    fun `foreground notification updates reactively on MODE_CHANGED and PROVIDERS_CHANGED and unregisters cleanly`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(true)

        val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        val shadowService = shadowOf(service)

        try {
            val initialText =
                shadowService.lastForegroundNotification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
            assertEquals(app.getString(R.string.auto_tunnel_notification_watching), initialText)

            // Toggling system Location Services off and delivering MODE_CHANGED_ACTION updates notification immediately.
            setLocationEnabled(false)
            app.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
            shadowOf(app.mainLooper).idle()

            val locationOffText =
                shadowService.lastForegroundNotification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
            assertEquals(app.getString(R.string.auto_tunnel_notification_location_off), locationOffText)

            // Toggling system Location Services back on and delivering PROVIDERS_CHANGED_ACTION restores watching text.
            setLocationEnabled(true)
            app.sendBroadcast(Intent(LocationManager.PROVIDERS_CHANGED_ACTION))
            shadowOf(app.mainLooper).idle()

            val restoredText =
                shadowService.lastForegroundNotification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
            assertEquals(app.getString(R.string.auto_tunnel_notification_watching), restoredText)

            val hasRegisteredLocationReceiver =
                shadowOf(app).registeredReceivers.any { wrapper ->
                    wrapper.intentFilter.hasAction(LocationManager.MODE_CHANGED_ACTION) &&
                        wrapper.intentFilter.hasAction(LocationManager.PROVIDERS_CHANGED_ACTION)
                }
            assertTrue(hasRegisteredLocationReceiver)
        } finally {
            controller.destroy()
        }

        // After onDestroy, the location receiver must be cleanly unregistered.
        val stillRegistered =
            shadowOf(app).registeredReceivers.any { wrapper ->
                wrapper.intentFilter.hasAction(LocationManager.MODE_CHANGED_ACTION) ||
                    wrapper.intentFilter.hasAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            }
        assertFalse(stillRegistered)
    }

    @Test
    fun `foreground-only permission on Android 10 plus shows non-watching notification text`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        setLocationEnabled(true)

        val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        try {
            val notification = shadowOf(service).lastForegroundNotification
            assertNotNull(notification)
            val text = notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            assertEquals(app.getString(R.string.auto_tunnel_notification_foreground_only), text)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `onDestroy resets liveNetworkState to null`() {
        val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
        try {
            val snapshot =
                AutoTunnelNetworkState(
                    transport = NetworkTransport.WIFI,
                    wifiSsid = "Cafe_Guest_5G",
                    hasInternet = true,
                    hasValidatedInternet = true,
                    locationPermissionGranted = true,
                )
            AutoTunnelService.publishLiveNetworkState(snapshot)
            assertEquals(snapshot, AutoTunnelService.liveNetworkState.value)
        } finally {
            controller.destroy()
        }
        assertNull(AutoTunnelService.liveNetworkState.value)
    }

    @Test
    fun `stale worker permission update does not overwrite newer locationReceiver update`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(true)

        val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        val shadowService = shadowOf(service)

        try {
            val staleGeneration = service.currentNotificationGeneration()

            // Location turns off and locationReceiver updates the notification immediately on the main thread.
            setLocationEnabled(false)
            app.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
            shadowOf(app.mainLooper).idle()

            assertEquals(
                app.getString(R.string.auto_tunnel_notification_location_off),
                shadowService.lastForegroundNotification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString(),
            )

            // A worker evaluation that started before MODE_CHANGED_ACTION finishes late with GRANTED.
            service.postWatchingNotificationUpdate(WifiLocationPermissionState.GRANTED, staleGeneration)
            shadowOf(app.mainLooper).idle()

            assertEquals(
                app.getString(R.string.auto_tunnel_notification_location_off),
                shadowService.lastForegroundNotification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString(),
            )

            // Even if a worker runnable is already queued on mainHandler before a newer main-thread update,
            // incrementing the generation drops the queued stale runnable when the looper drains.
            val queuedGeneration = service.currentNotificationGeneration()
            service.postWatchingNotificationUpdate(WifiLocationPermissionState.GRANTED, queuedGeneration)
            controller.startCommand(0, 2)
            shadowOf(app.mainLooper).idle()

            assertEquals(
                app.getString(R.string.auto_tunnel_notification_location_off),
                shadowService.lastForegroundNotification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString(),
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `onDestroy cancels queued notification callbacks and ignores late worker updates`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(true)

        val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        val shadowService = shadowOf(service)

        assertEquals(
            app.getString(R.string.auto_tunnel_notification_watching),
            shadowService.lastForegroundNotification
                ?.extras
                ?.getCharSequence(Notification.EXTRA_TEXT)
                ?.toString(),
        )

        val generationBeforeDestroy = service.currentNotificationGeneration()
        service.postWatchingNotificationUpdate(
            WifiLocationPermissionState.LOCATION_SERVICES_OFF,
            generationBeforeDestroy,
        )

        controller.destroy()
        shadowOf(app.mainLooper).idle()

        assertNull(shadowService.lastForegroundNotification)

        // Late worker callbacks after onDestroy must also be ignored.
        service.postWatchingNotificationUpdate(
            WifiLocationPermissionState.DENIED,
            service.currentNotificationGeneration(),
        )
        shadowOf(app.mainLooper).idle()

        assertNull(shadowService.lastForegroundNotification)
    }
}
