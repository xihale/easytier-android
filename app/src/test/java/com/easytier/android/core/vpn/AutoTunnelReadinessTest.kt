package com.easytier.android.core.vpn

import com.easytier.android.data.store.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTunnelReadinessTest {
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
                enabledNetworkCount = 0,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.OFF,
            resolveAutoTunnelReadiness(
                settings = disabledNoTriggers,
                enabledNetworkCount = 1,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )

        // Tile mode surfaces missing networks / triggers even while off.
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = disabledWithAllTriggers,
                enabledNetworkCount = 0,
                permissionState = WifiLocationPermissionState.GRANTED,
                reportBlockersWhenOff = true,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.NO_TRIGGERS_ENABLED,
            resolveAutoTunnelReadiness(
                settings = disabledNoTriggers,
                enabledNetworkCount = 1,
                permissionState = WifiLocationPermissionState.GRANTED,
                reportBlockersWhenOff = true,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.OFF,
            resolveAutoTunnelReadiness(
                settings = disabledWithAllTriggers,
                enabledNetworkCount = 1,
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
                enabledNetworkCount = 0,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.NO_ENABLED_NETWORK,
            resolveAutoTunnelReadiness(
                settings = enabledSettings,
                enabledNetworkCount = 0,
                permissionState = WifiLocationPermissionState.DENIED,
            ),
        )

        // All triggers disabled takes precedence over permission states and WATCHING.
        assertEquals(
            AutoTunnelReadiness.NO_TRIGGERS_ENABLED,
            resolveAutoTunnelReadiness(
                settings = noTriggersSettings,
                enabledNetworkCount = 2,
                permissionState = WifiLocationPermissionState.GRANTED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.NO_TRIGGERS_ENABLED,
            resolveAutoTunnelReadiness(
                settings = noTriggersSettings,
                enabledNetworkCount = 1,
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
                enabledNetworkCount = 1,
                permissionState = WifiLocationPermissionState.LOCATION_SERVICES_OFF,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.FOREGROUND_ONLY,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                enabledNetworkCount = 1,
                permissionState = WifiLocationPermissionState.FOREGROUND_ONLY,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.DENIED,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                enabledNetworkCount = 1,
                permissionState = WifiLocationPermissionState.DENIED,
            ),
        )
        assertEquals(
            AutoTunnelReadiness.WATCHING,
            resolveAutoTunnelReadiness(
                settings = ethernetOnly,
                enabledNetworkCount = 1,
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
}
