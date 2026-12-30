package com.easytier.android.core.vpn

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.location.LocationManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.easytier.android.AUTO_TUNNEL_SETTINGS_ROUTE
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.resolveTilePreferencesRoute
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ControllableShadowTileService::class])
class AutoTunnelTileServiceTest {
    private lateinit var app: EasyTierApp
    private lateinit var service: AutoTunnelTileService
    private lateinit var shadowTileService: ControllableShadowTileService

    private val enabledNetwork =
        SavedNetwork(
            id = "auto-tunnel-tile-net",
            enabled = true,
            config = NetworkConfig(networkName = "tile-net"),
        )

    private val disabledMappedNetwork =
        SavedNetwork(
            id = "auto-tunnel-mapped-net",
            enabled = false,
            config = NetworkConfig(networkName = "mapped-net"),
        )

    private suspend fun resetAutoTunnelSettings() {
        val repo = app.container.settingsRepository
        val existingMappings =
            repo.settings
                .first()
                .wifiSsidNetworkMappings.keys
        for (ssid in existingMappings) {
            repo.removeWifiSsidNetworkMapping(ssid)
        }
        repo.setAutoTunnelEnabled(false)
        repo.setAutoTunnelTileAdded(false)
        repo.setAutoTunnelOnUntrustedWifi(true)
        repo.setAutoTunnelUntrustedWifiNetworkId(null)
        repo.setAutoTunnelOnMobileData(true)
        repo.setAutoTunnelMobileDataNetworkId(null)
        repo.setAutoTunnelOnEthernet(false)
        repo.setAutoTunnelEthernetNetworkId(null)
        withTimeout(5_000) {
            repo.settings.first {
                !it.autoTunnelEnabled &&
                    !it.autoTunnelTileAdded &&
                    it.autoTunnelOnUntrustedWifi &&
                    it.autoTunnelUntrustedWifiNetworkId == null &&
                    it.autoTunnelOnMobileData &&
                    it.autoTunnelMobileDataNetworkId == null &&
                    !it.autoTunnelOnEthernet &&
                    it.autoTunnelEthernetNetworkId == null &&
                    it.wifiSsidNetworkMappings.isEmpty()
            }
        }
    }

    private fun setLocationEnabled(enabled: Boolean) {
        val lm = app.getSystemService(LocationManager::class.java)
        shadowOf(lm).setLocationEnabled(enabled)
    }

    private fun grantFullLocationAccess() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(true)
    }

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
            app = RuntimeEnvironment.getApplication() as EasyTierApp
            resetAutoTunnelSettings()
            clearAllNetworks()
            grantFullLocationAccess()
            shadowOf(app).clearStartedServices()
            ShadowToast.reset()
            service = Robolectric.buildService(AutoTunnelTileService::class.java).create().get()
            shadowTileService = Shadow.extract(service)
        }

    @After
    fun tearDown() =
        runBlocking {
            service.onStopListening()
            clearAllNetworks()
            resetAutoTunnelSettings()
            Unit
        }

    @Test
    fun manifestDeclaresToggleableTileMetadataWithoutActiveTileMode() {
        val component = ComponentName(app, AutoTunnelTileService::class.java)
        val serviceInfo =
            app.packageManager.getServiceInfo(
                component,
                PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        val metaData = serviceInfo.metaData
        assertNotNull("Expected AutoTunnelTileService manifest metadata", metaData)
        assertTrue(metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE, false))
        assertFalse(metaData.getBoolean(TileService.META_DATA_ACTIVE_TILE, false))
    }

    @Test
    fun `tile reflects auto tunnel state and toggles setting on click`() =
        runBlocking {
            val repo = app.container.settingsRepository
            app.container.networksRepository.save(enabledNetwork)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.enabled } }
            }

            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_inactive)
            }
            assertEquals(app.getString(R.string.auto_tunnel_tile_label), service.qsTile.label)
            val syncedAdded = withTimeout(5_000) { repo.settings.first { it.autoTunnelTileAdded } }
            assertTrue(syncedAdded.autoTunnelTileAdded)

            shadowTileService.setLocked(false)
            service.onClick()
            val enabled = withTimeout(5_000) { repo.settings.first { it.autoTunnelEnabled } }
            assertTrue(enabled.autoTunnelEnabled)
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_active)
            }

            service.onClick()
            val disabled = withTimeout(5_000) { repo.settings.first { !it.autoTunnelEnabled } }
            assertFalse(disabled.autoTunnelEnabled)
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_inactive)
            }
        }

    @Test
    fun `tapping tile with zero enabled networks keeps auto tunnel off, shows toast, and opens MainActivity`() =
        runBlocking {
            val repo = app.container.settingsRepository
            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_no_network)
            }

            shadowOf(app).clearStartedServices()
            shadowTileService.setLocked(false)
            service.onClick()

            awaitCondition {
                ShadowLooper.idleMainLooper()
                shadowTileService.startActivityAndCollapseCalls == 1 &&
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.auto_tunnel_tile_toast_no_network)
            }

            assertFalse(repo.settings.first().autoTunnelEnabled)
            assertNull(shadowOf(app).nextStartedService)
            val pendingIntent = shadowTileService.lastStartedPendingIntent
            assertNotNull("Expected PendingIntent on API 34", pendingIntent)
            val launchedIntent = shadowOf(pendingIntent).savedIntent
            assertEquals(MainActivity::class.java.name, launchedIntent.component?.className)
            assertNull(resolveTilePreferencesRoute(launchedIntent))
        }

    @Test
    fun `tapping tile with valid ssid mapping and zero enabled networks enables auto tunnel and activates tile`() =
        runBlocking {
            val repo = app.container.settingsRepository
            app.container.networksRepository.save(disabledMappedNetwork)
            repo.setAutoTunnelOnUntrustedWifi(false)
            repo.setAutoTunnelOnMobileData(false)
            repo.setAutoTunnelOnEthernet(false)
            repo.setWifiSsidNetworkMapping("Office_5G", disabledMappedNetwork.id)
            withTimeout(5_000) {
                repo.settings.first {
                    !it.autoTunnelOnUntrustedWifi &&
                        !it.autoTunnelOnMobileData &&
                        !it.autoTunnelOnEthernet &&
                        it.wifiSsidNetworkMappings["Office_5G"] == disabledMappedNetwork.id
                }
            }
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.id == disabledMappedNetwork.id && !it.enabled } }
            }

            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_inactive)
            }

            shadowTileService.setLocked(false)
            service.onClick()
            val enabled = withTimeout(5_000) { repo.settings.first { it.autoTunnelEnabled } }
            assertTrue(enabled.autoTunnelEnabled)
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_active)
            }
            assertEquals(0, shadowTileService.startActivityAndCollapseCalls)
            assertNull(ShadowToast.getTextOfLatestToast())
        }

    @Test
    fun `tapping tile with stale mapped network id keeps auto tunnel off and shows no network`() =
        runBlocking {
            val repo = app.container.settingsRepository
            repo.setAutoTunnelOnUntrustedWifi(false)
            repo.setAutoTunnelOnMobileData(true)
            repo.setAutoTunnelMobileDataNetworkId("deleted-network-id")
            withTimeout(5_000) {
                repo.settings.first {
                    !it.autoTunnelOnUntrustedWifi &&
                        it.autoTunnelOnMobileData &&
                        it.autoTunnelMobileDataNetworkId == "deleted-network-id"
                }
            }

            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_no_network)
            }

            shadowTileService.setLocked(false)
            service.onClick()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                shadowTileService.startActivityAndCollapseCalls == 1 &&
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.auto_tunnel_tile_toast_no_network)
            }
            assertFalse(repo.settings.first().autoTunnelEnabled)
        }

    @Test
    fun `tapping tile with all triggers disabled keeps auto tunnel off, shows toast, and opens AutoTunnelSettingsScreen`() =
        runBlocking {
            val repo = app.container.settingsRepository
            app.container.networksRepository.save(enabledNetwork)
            repo.setAutoTunnelOnUntrustedWifi(false)
            repo.setAutoTunnelOnMobileData(false)
            repo.setAutoTunnelOnEthernet(false)
            withTimeout(5_000) {
                repo.settings.first {
                    !it.autoTunnelOnUntrustedWifi &&
                        !it.autoTunnelOnMobileData &&
                        !it.autoTunnelOnEthernet
                }
            }
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.enabled } }
            }

            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_no_triggers)
            }

            shadowOf(app).clearStartedServices()
            shadowTileService.setLocked(false)
            service.onClick()

            awaitCondition {
                ShadowLooper.idleMainLooper()
                shadowTileService.startActivityAndCollapseCalls == 1 &&
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.auto_tunnel_tile_toast_no_triggers)
            }

            assertFalse(repo.settings.first().autoTunnelEnabled)
            assertNull(shadowOf(app).nextStartedService)
            val pendingIntent = shadowTileService.lastStartedPendingIntent
            assertNotNull("Expected PendingIntent on API 34", pendingIntent)
            val launchedIntent = shadowOf(pendingIntent).savedIntent
            assertEquals(MainActivity::class.java.name, launchedIntent.component?.className)
            assertEquals(AUTO_TUNNEL_SETTINGS_ROUTE, resolveTilePreferencesRoute(launchedIntent))
        }

    @Test
    fun `tile shows degraded permission subtitles while active when enabled with valid config`() =
        runBlocking {
            val repo = app.container.settingsRepository
            app.container.networksRepository.save(enabledNetwork)
            repo.setAutoTunnelEnabled(true)
            withTimeout(5_000) {
                repo.settings.first { it.autoTunnelEnabled }
            }
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.enabled } }
            }

            // 1. LOCATION_SERVICES_OFF
            setLocationEnabled(false)
            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_location_off)
            }
            service.onStopListening()

            // 2. FOREGROUND_ONLY
            setLocationEnabled(true)
            shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_foreground_only)
            }
            service.onStopListening()

            // 3. DENIED
            shadowOf(app).denyPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            )
            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_transport_only)
            }
        }

    @Test
    fun `disabling auto tunnel from tile always succeeds even when configuration is incomplete`() =
        runBlocking {
            val repo = app.container.settingsRepository
            repo.setAutoTunnelEnabled(true)
            repo.setAutoTunnelOnUntrustedWifi(false)
            repo.setAutoTunnelOnMobileData(false)
            repo.setAutoTunnelOnEthernet(false)
            withTimeout(5_000) {
                repo.settings.first {
                    it.autoTunnelEnabled &&
                        !it.autoTunnelOnUntrustedWifi &&
                        !it.autoTunnelOnMobileData &&
                        !it.autoTunnelOnEthernet
                }
            }

            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_no_network)
            }

            shadowTileService.setLocked(false)
            service.onClick()

            val disabled = withTimeout(5_000) { repo.settings.first { !it.autoTunnelEnabled } }
            assertFalse(disabled.autoTunnelEnabled)
            ShadowLooper.idleMainLooper()
            assertEquals(0, shadowTileService.startActivityAndCollapseCalls)
            assertNull(ShadowToast.getTextOfLatestToast())
        }

    @Test
    fun `onTileAdded and onTileRemoved persist autoTunnelTileAdded flag`() =
        runBlocking {
            val repo = app.container.settingsRepository
            service.onTileAdded()
            val added = withTimeout(5_000) { repo.settings.first { it.autoTunnelTileAdded } }
            assertTrue(added.autoTunnelTileAdded)

            service.onTileRemoved()
            val removed = withTimeout(5_000) { repo.settings.first { !it.autoTunnelTileAdded } }
            assertFalse(removed.autoTunnelTileAdded)
        }

    @Test
    fun `click is blocked and opens MainActivity when lockQuickControls is enabled and app is locked`() =
        runBlocking {
            val km = app.getSystemService(android.app.KeyguardManager::class.java)
            shadowOf(km).setIsDeviceSecure(true)
            val repo = app.container.settingsRepository
            app.container.networksRepository.save(enabledNetwork)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.any { it.enabled } }
            }
            try {
                repo.setAppLockEnabled(true)
                repo.setLockQuickControls(true)
                withTimeout(5_000) {
                    repo.settings.first { it.appLockEnabled && it.lockQuickControls }
                }
                app.container.appLockManager.lockNow()

                shadowTileService.setLocked(false)
                service.onClick()

                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    shadowTileService.startActivityAndCollapseCalls == 1 &&
                        ShadowToast.getTextOfLatestToast() != null
                }
                assertFalse(repo.settings.first().autoTunnelEnabled)
                assertEquals(
                    app.getString(R.string.security_quick_control_locked_toast),
                    ShadowToast.getTextOfLatestToast(),
                )
            } finally {
                app.container.appLockManager.onAppLockDisabled()
                repo.setLockQuickControls(false)
                repo.setAppLockEnabled(false)
                withTimeout(5_000) {
                    repo.settings.first { !it.appLockEnabled && !it.lockQuickControls }
                }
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
