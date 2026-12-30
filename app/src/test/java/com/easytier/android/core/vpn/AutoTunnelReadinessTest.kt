package com.easytier.android.core.vpn

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTunnelReadinessTest {
    private fun savedNetwork(
        id: String,
        enabled: Boolean = false,
    ): SavedNetwork =
        SavedNetwork(
            id = id,
            enabled = enabled,
            config = NetworkConfig(networkName = id),
        )

    @Test
    fun `disabled auto tunnel returns OFF by default and surfaces blockers when requested`() {
        val disabledWithAllTriggers =
            AppSettings(
                autoTunnelEnabled = false,
                autoTunnelOnUntrustedWifi = true,
                autoTunnelOnMobileData = true,
                autoTunnelOnEthernet = false,
            )
        val disabledNoTriggers =
            disabledWithAllTriggers.copy(
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = false,
            )

        assertEquals(
            AutoTunnelReadiness.OFF,
            resolveAutoTunnelReadiness(
                settings = disabledWithAllTriggers,
                hasTargetNetwork = false,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.OFF,
            resolveAutoTunnelReadiness(
                settings = disabledNoTriggers,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )

        // Tile mode surfaces missing networks / triggers even while off.
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = disabledWithAllTriggers,
                hasTargetNetwork = false,
                permissionState = WifiLocationPermissionState.GRANTED,
                reportBlockersWhenOff = true,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.NO_TRIGGERS_ENABLED,
            resolveAutoTunnelReadiness(
                settings = disabledNoTriggers,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.GRANTED,
                reportBlockersWhenOff = true,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.OFF,
            resolveAutoTunnelReadiness(
                settings = disabledWithAllTriggers,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.DENIED,
                reportBlockersWhenOff = true,
            ),
        )
    }

    @Test
    fun `missing networks and missing triggers take precedence over permission states and WATCHING`() {
        val enabledSettings =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = true,
                autoTunnelOnMobileData = true,
                autoTunnelOnEthernet = false,
            )
        val noTriggersSettings =
            enabledSettings.copy(
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = false,
            )

        // Zero enabled networks takes precedence even when triggers are also off or permission is GRANTED.
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = noTriggersSettings,
                hasTargetNetwork = false,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = enabledSettings,
                hasTargetNetwork = false,
                permissionState = WifiLocationPermissionState.DENIED,
            ),
        )

        // All triggers disabled takes precedence over permission states and WATCHING.
        assertEquals(
            AutoTunnelReadiness.NO_TRIGGERS_ENABLED,
            resolveAutoTunnelReadiness(
                settings = noTriggersSettings,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.NO_TRIGGERS_ENABLED,
            resolveAutoTunnelReadiness(
                settings = noTriggersSettings,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.LOCATION_SERVICES_OFF,
            ),
        )
    }

    @Test
    fun `enabled auto tunnel with valid config maps every WifiLocationPermissionState accurately`() {
        val ethernetOnly =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = true,
            )
        assertTrue(hasAnyAutoTunnelTrigger(ethernetOnly))

        assertEquals(
            AutoTunnelReadiness.LOCATION_SERVICES_OFF,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.LOCATION_SERVICES_OFF,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.FOREGROUND_ONLY,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.FOREGROUND_ONLY,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.DENIED,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.DENIED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.WATCHING,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                hasTargetNetwork = true,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
    }

    @Test
    fun `isTileActive is false for OFF and configuration blockers and true for active states`() {
        assertFalse(AutoTunnelReadiness.OFF.isTileActive)
        assertFalse(AutoTunnelReadiness.NO_ENABLED_NETWORK.isTileActive)
        assertFalse(AutoTunnelReadiness.NO_TRIGGERS_ENABLED.isTileActive)
        assertTrue(AutoTunnelReadiness.LOCATION_SERVICES_OFF.isTileActive)
        assertTrue(AutoTunnelReadiness.FOREGROUND_ONLY.isTileActive)
        assertTrue(AutoTunnelReadiness.DENIED.isTileActive)
        assertTrue(AutoTunnelReadiness.WATCHING.isTileActive)
    }

    @Test
    fun `hasAnyAutoTunnelTrigger checks all three trigger switches and ssid mappings`() {
        val base =
            AppSettings(
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = false,
            )
        assertFalse(hasAnyAutoTunnelTrigger(base))
        assertTrue(hasAnyAutoTunnelTrigger(base.copy(autoTunnelOnUntrustedWifi = true)))
        assertTrue(hasAnyAutoTunnelTrigger(base.copy(autoTunnelOnMobileData = true)))
        assertTrue(hasAnyAutoTunnelTrigger(base.copy(autoTunnelOnEthernet = true)))
        assertTrue(hasAnyAutoTunnelTrigger(base.copy(wifiSsidNetworkMappings = mapOf("Office_5G" to "net-office"))))
    }

    @Test
    fun `hasEffectiveAutoTunnelTarget accepts enabled network or valid active transport and ssid mappings`() {
        val disabledNet = savedNetwork("net-1", enabled = false)
        val enabledNet = savedNetwork("net-enabled", enabled = true)
        val allOff =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = false,
            )

        assertFalse(hasEffectiveAutoTunnelTarget(allOff, emptyList()))
        assertFalse(hasEffectiveAutoTunnelTarget(allOff, listOf(disabledNet)))
        assertTrue(hasEffectiveAutoTunnelTarget(allOff, listOf(enabledNet)))

        // Per-transport mappings when enabled.
        assertTrue(
            hasEffectiveAutoTunnelTarget(
                allOff.copy(autoTunnelOnUntrustedWifi = true, autoTunnelUntrustedWifiNetworkId = "net-1"),
                listOf(disabledNet),
            ),
        )
        assertTrue(
            hasEffectiveAutoTunnelTarget(
                allOff.copy(autoTunnelOnMobileData = true, autoTunnelMobileDataNetworkId = " net-1 "),
                listOf(disabledNet),
            ),
        )
        assertTrue(
            hasEffectiveAutoTunnelTarget(
                allOff.copy(autoTunnelOnEthernet = true, autoTunnelEthernetNetworkId = "net-1"),
                listOf(disabledNet),
            ),
        )

        // Per-SSID mapping when all transport switches are off.
        assertTrue(
            hasEffectiveAutoTunnelTarget(
                allOff.copy(wifiSsidNetworkMappings = mapOf("Office_5G" to "net-1")),
                listOf(disabledNet),
            ),
        )
    }

    @Test
    fun `hasEffectiveAutoTunnelTarget ignores disabled trigger mappings and stale or blank ids`() {
        val disabledNet = savedNetwork("net-1", enabled = false)
        val base =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = false,
            )

        // Mapping on a disabled trigger switch must be ignored.
        assertFalse(
            hasEffectiveAutoTunnelTarget(
                base.copy(autoTunnelUntrustedWifiNetworkId = "net-1"),
                listOf(disabledNet),
            ),
        )
        assertFalse(
            hasEffectiveAutoTunnelTarget(
                base.copy(autoTunnelMobileDataNetworkId = "net-1"),
                listOf(disabledNet),
            ),
        )
        assertFalse(
            hasEffectiveAutoTunnelTarget(
                base.copy(autoTunnelEthernetNetworkId = "net-1"),
                listOf(disabledNet),
            ),
        )

        // Stale / deleted target IDs or blank IDs must be ignored.
        assertFalse(
            hasEffectiveAutoTunnelTarget(
                base.copy(autoTunnelOnMobileData = true, autoTunnelMobileDataNetworkId = "deleted-net"),
                listOf(disabledNet),
            ),
        )
        assertFalse(
            hasEffectiveAutoTunnelTarget(
                base.copy(autoTunnelOnMobileData = true, autoTunnelMobileDataNetworkId = "   "),
                listOf(disabledNet),
            ),
        )
        assertFalse(
            hasEffectiveAutoTunnelTarget(
                base.copy(wifiSsidNetworkMappings = mapOf("Office_5G" to "deleted-net")),
                listOf(disabledNet),
            ),
        )
    }

    @Test
    fun `resolveAutoTunnelReadiness with savedNetworks evaluates valid mappings and stale deletions`() {
        val disabledNet = savedNetwork("net-office", enabled = false)
        val ssidMappedSettings =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = false,
                autoTunnelOnEthernet = false,
                wifiSsidNetworkMappings = mapOf("Office_5G" to "net-office"),
            )

        assertEquals(
            AutoTunnelReadiness.WATCHING,
            resolveAutoTunnelReadiness(
                settings = ssidMappedSettings,
                savedNetworks = listOf(disabledNet),
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.DENIED,
            resolveAutoTunnelReadiness(
                settings = ssidMappedSettings,
                savedNetworks = listOf(disabledNet),
                permissionState = WifiLocationPermissionState.DENIED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.OFF,
            resolveAutoTunnelReadiness(
                settings = ssidMappedSettings.copy(autoTunnelEnabled = false),
                savedNetworks = listOf(disabledNet),
                permissionState = WifiLocationPermissionState.GRANTED,
                reportBlockersWhenOff = true,
            ),
        )

        // Deleting the mapped network causes NO_ENABLED_NETWORK.
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = ssidMappedSettings,
                savedNetworks = emptyList(),
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )

        // Mapping on a disabled trigger switch causes NO_ENABLED_NETWORK even when another trigger is on.
        val disabledEthernetMapping =
            AppSettings(
                autoTunnelEnabled = true,
                autoTunnelOnUntrustedWifi = false,
                autoTunnelOnMobileData = true,
                autoTunnelMobileDataNetworkId = null,
                autoTunnelOnEthernet = false,
                autoTunnelEthernetNetworkId = "net-office",
            )
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = disabledEthernetMapping,
                savedNetworks = listOf(disabledNet),
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
    }
}
