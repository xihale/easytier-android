package com.easytier.android.core.vpn

import android.Manifest
import android.app.Notification
import android.content.Intent
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class AutoTunnelServiceBroadcastTest {
    private lateinit var app: EasyTierApp

    private val enabledNetwork =
        SavedNetwork(
            id = "auto-tunnel-broadcast-net",
            enabled = true,
            config = NetworkConfig(networkName = "broadcast-net"),
        )

    private suspend fun clearAllNetworks() {
        val netRepo = app.container.networksRepository
        val existing = netRepo.networks.first()
        for (net in existing) {
            netRepo.delete(net.id)
        }
        withTimeout(5_000) {
            netRepo.networks.first { it.isEmpty() }
        }
    }

    @Before
    fun setUp() =
        runBlocking {
            app = ApplicationProvider.getApplicationContext()
            AutoTunnelService.resetStartGateForTesting()
            val repo = app.container.settingsRepository
            withTimeout(5_000) {
                repo.settings.first()
            }
            repo.setAutoTunnelEnabled(true)
            repo.setAutoTunnelOnUntrustedWifi(true)
            repo.setAutoTunnelOnMobileData(true)
            repo.setAutoTunnelOnEthernet(false)
            withTimeout(5_000) {
                repo.settings.first {
                    it.autoTunnelEnabled &&
                        it.autoTunnelOnUntrustedWifi &&
                        it.autoTunnelOnMobileData &&
                        !it.autoTunnelOnEthernet
                }
            }
            clearAllNetworks()
            app.container.networksRepository.save(enabledNetwork)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.enabled } }
            }
            Unit
        }

    @After
    fun tearDown() =
        runBlocking {
            clearAllNetworks()
            val repo = app.container.settingsRepository
            repo.setAutoTunnelEnabled(false)
            repo.setAutoTunnelOnUntrustedWifi(true)
            repo.setAutoTunnelOnMobileData(true)
            repo.setAutoTunnelOnEthernet(false)
            withTimeout(5_000) {
                repo.settings.first {
                    !it.autoTunnelEnabled &&
                        it.autoTunnelOnUntrustedWifi &&
                        it.autoTunnelOnMobileData &&
                        !it.autoTunnelOnEthernet
                }
            }
            AutoTunnelService.resetStartGateForTesting()
        }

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
        val controller = Robolectric.buildService(AutoTunnelService::class.java).create()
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
            controller.startCommand(0, 1)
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

    @Test
    fun `foreground notification resolves to no network after settingsJob observes zero enabled networks`() =
        runBlocking {
            shadowOf(app).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            )
            setLocationEnabled(true)
            clearAllNetworks()

            val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
            val service = controller.get()
            val shadowService = shadowOf(service)
            val expectedText = app.getString(R.string.auto_tunnel_notification_no_network)

            try {
                awaitCondition {
                    shadowOf(app.mainLooper).idle()
                    shadowService.lastForegroundNotification
                        ?.extras
                        ?.getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString() == expectedText
                }
                val actualText =
                    shadowService.lastForegroundNotification
                        ?.extras
                        ?.getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                assertEquals(expectedText, actualText)
            } finally {
                controller.destroy()
            }
        }

    @Test
    fun `foreground notification resolves to watching when zero global networks are enabled but valid target mapping exists`() =
        runBlocking {
            shadowOf(app).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            )
            setLocationEnabled(true)
            clearAllNetworks()
            val mappedNet =
                SavedNetwork(
                    id = "mapped-only-net",
                    enabled = false,
                    config = NetworkConfig(networkName = "mapped-only"),
                )
            app.container.networksRepository.save(mappedNet)
            val repo = app.container.settingsRepository
            repo.setAutoTunnelMobileDataNetworkId(mappedNet.id)
            withTimeout(5_000) {
                repo.settings.first { it.autoTunnelMobileDataNetworkId == mappedNet.id }
            }
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.id == mappedNet.id && !it.enabled } }
            }

            val controller = Robolectric.buildService(AutoTunnelService::class.java).create().startCommand(0, 1)
            val service = controller.get()
            val shadowService = shadowOf(service)
            val expectedText = app.getString(R.string.auto_tunnel_notification_watching)

            try {
                awaitCondition {
                    shadowOf(app.mainLooper).idle()
                    shadowService.lastForegroundNotification
                        ?.extras
                        ?.getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString() == expectedText
                }
                val actualText =
                    shadowService.lastForegroundNotification
                        ?.extras
                        ?.getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                assertEquals(expectedText, actualText)
            } finally {
                repo.setAutoTunnelMobileDataNetworkId(null)
                withTimeout(5_000) {
                    repo.settings.first { it.autoTunnelMobileDataNetworkId == null }
                }
                controller.destroy()
            }
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(15)
            }
        }
    }
}
