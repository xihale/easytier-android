package com.easytier.android.core.vpn

import com.easytier.android.core.vpn.EasyTierVpnService.Companion.PhysicalNetworkCapabilities
import com.easytier.android.core.vpn.EasyTierVpnService.Companion.UnderlyingNetworkAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnMeterednessPolicyTest {
    @Test
    fun `unmetered wifi binds underlying network and keeps builder unmetered`() {
        val wifiCaps = PhysicalNetworkCapabilities(hasNotVpn = true, hasNotMetered = true)

        assertTrue(EasyTierVpnService.isPhysicalNetwork(wifiCaps))
        assertEquals(
            UnderlyingNetworkAction.SET_NETWORK,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(wifiCaps),
        )
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = true,
                activeCapabilities = wifiCaps,
            ),
        )
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = wifiCaps,
                fallbackActiveNetworkMetered = true,
            ),
        )
    }

    @Test
    fun `metered cellular binds underlying network when callback active and marks metered on fallback`() {
        val cellularCaps = PhysicalNetworkCapabilities(hasNotVpn = true, hasNotMetered = false)

        assertTrue(EasyTierVpnService.isPhysicalNetwork(cellularCaps))
        assertEquals(
            UnderlyingNetworkAction.SET_NETWORK,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(cellularCaps),
        )
        // With callback active, builder uses setMetered(false) so Android derives meteredness
        // dynamically from setUnderlyingNetworks(arrayOf(cellularNetwork)).
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = true,
                activeCapabilities = cellularCaps,
            ),
        )
        // Without callback, static builder flag reflects metered cellular capability.
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = cellularCaps,
                fallbackActiveNetworkMetered = false,
            ),
        )
    }

    @Test
    fun `vpn network is filtered out and defaults to metered on fallback`() {
        val vpnCaps = PhysicalNetworkCapabilities(hasNotVpn = false, hasNotMetered = true)

        assertFalse(EasyTierVpnService.isPhysicalNetwork(vpnCaps))
        assertEquals(
            UnderlyingNetworkAction.IGNORE,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(vpnCaps),
        )
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = vpnCaps,
                fallbackActiveNetworkMetered = false,
            ),
        )
    }

    @Test
    fun `offline loss clears underlying networks for active or unknown network and ignores stale loss`() {
        val wifiToken = Any()
        val cellularToken = Any()

        assertNull(EasyTierVpnService.inspectNetworkCapabilities(null))
        assertFalse(EasyTierVpnService.isPhysicalNetwork(null))
        assertEquals(
            UnderlyingNetworkAction.IGNORE,
            EasyTierVpnService.resolveUnderlyingNetworkUpdate(null),
        )

        assertEquals(
            UnderlyingNetworkAction.SET_EMPTY,
            EasyTierVpnService.resolveUnderlyingNetworkLoss(
                currentNetwork = wifiToken,
                lostNetwork = wifiToken,
            ),
        )
        assertEquals(
            UnderlyingNetworkAction.SET_EMPTY,
            EasyTierVpnService.resolveUnderlyingNetworkLoss(
                currentNetwork = null,
                lostNetwork = wifiToken,
            ),
        )
        assertEquals(
            UnderlyingNetworkAction.IGNORE,
            EasyTierVpnService.resolveUnderlyingNetworkLoss(
                currentNetwork = cellularToken,
                lostNetwork = wifiToken,
            ),
        )
    }

    @Test
    fun `callback registration failure falls back to active network meteredness or defaults to metered`() {
        // ConnectivityManager unavailable (no capabilities and no fallback value) -> default metered
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = null,
                fallbackActiveNetworkMetered = null,
            ),
        )

        // Capabilities unavailable, ConnectivityManager.isActiveNetworkMetered == true -> metered
        assertTrue(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = null,
                fallbackActiveNetworkMetered = true,
            ),
        )

        // Capabilities unavailable, ConnectivityManager.isActiveNetworkMetered == false -> unmetered
        assertFalse(
            EasyTierVpnService.resolveBuilderMetered(
                defaultNetworkCallbackActive = false,
                activeCapabilities = null,
                fallbackActiveNetworkMetered = false,
            ),
        )
    }
}
