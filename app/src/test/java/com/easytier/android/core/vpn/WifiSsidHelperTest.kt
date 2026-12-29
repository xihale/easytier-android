package com.easytier.android.core.vpn

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WifiSsidHelperTest {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun setLocationEnabled(enabled: Boolean) {
        val lm = app.getSystemService(LocationManager::class.java)
        shadowOf(lm).setLocationEnabled(enabled)
    }

    @Test
    fun `permissionState reports DENIED when fine location is missing`() {
        shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(true)

        assertEquals(
            WifiLocationPermissionState.DENIED,
            WifiSsidHelper.permissionState(app, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE),
        )
        assertFalse(WifiLocationPermissionState.DENIED.isReady)
        assertFalse(WifiLocationPermissionState.DENIED.canReadInForeground)
    }

    @Test
    fun `permissionState reports FOREGROUND_ONLY on Android 10 plus when background location is missing and Location is on`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        setLocationEnabled(true)

        val state = WifiSsidHelper.permissionState(app, sdkInt = Build.VERSION_CODES.Q)
        assertEquals(WifiLocationPermissionState.FOREGROUND_ONLY, state)
        assertFalse(state.isReady)
        assertTrue(state.canReadInForeground)
    }

    @Test
    fun `permissionState reports LOCATION_SERVICES_OFF when permissions exist but Location Services are off`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(false)

        val state = WifiSsidHelper.permissionState(app, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(WifiLocationPermissionState.LOCATION_SERVICES_OFF, state)
        assertFalse(state.isReady)
        assertFalse(state.canReadInForeground)
        assertFalse(WifiSsidHelper.isLocationServicesEnabled(app))
    }

    @Test
    fun `permissionState reports GRANTED on Android 10 plus when fine, background, and Location Services are enabled`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        setLocationEnabled(true)

        val state = WifiSsidHelper.permissionState(app, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(WifiLocationPermissionState.GRANTED, state)
        assertTrue(state.isReady)
        assertTrue(state.canReadInForeground)
        assertTrue(WifiSsidHelper.isLocationServicesEnabled(app))
    }

    @Test
    fun `permissionState reports GRANTED on Android 9 with fine location and Location Services enabled`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        setLocationEnabled(true)

        assertEquals(
            WifiLocationPermissionState.GRANTED,
            WifiSsidHelper.permissionState(app, sdkInt = Build.VERSION_CODES.P),
        )
    }

    @Test
    fun `readCurrentWifiSsid returns null when system Location Services are off even with full permissions`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        val wifiManager = app.getSystemService(WifiManager::class.java)
        val wifiInfo = ShadowWifiInfo.newInstance()
        shadowOf(wifiInfo).setSSID("Home_Fiber_5G")
        shadowOf(wifiManager).setConnectionInfo(wifiInfo)

        setLocationEnabled(false)
        assertNull(WifiSsidHelper.readCurrentWifiSsid(app, sdkInt = Build.VERSION_CODES.R))

        setLocationEnabled(true)
        assertEquals("Home_Fiber_5G", WifiSsidHelper.readCurrentWifiSsid(app, sdkInt = Build.VERSION_CODES.R))
    }

    @Test
    fun `isLocationServicesEnabled returns false safely when LocationManager is unavailable`() {
        val noLocationManagerContext =
            object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this

                override fun getSystemService(name: String): Any? =
                    if (name == Context.LOCATION_SERVICE) null else super.getSystemService(name)
            }

        assertFalse(WifiSsidHelper.isLocationServicesEnabled(noLocationManagerContext))
    }

    @Test
    fun `readCurrentNetworkState reports Wi-Fi SSID when foreground location is ready and omits SSID when denied`() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val activeNetwork = cm.activeNetwork!!
        val wifiCaps = ShadowNetworkCapabilities.newInstance()
        shadowOf(wifiCaps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(wifiCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(wifiCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, wifiCaps)

        val wifiManager = app.getSystemService(WifiManager::class.java)
        val wifiInfo = ShadowWifiInfo.newInstance()
        shadowOf(wifiInfo).setSSID("Cafe_Guest_5G")
        shadowOf(wifiManager).setConnectionInfo(wifiInfo)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        setLocationEnabled(true)

        val fgState = WifiSsidHelper.readCurrentNetworkState(app, sdkInt = Build.VERSION_CODES.R)
        assertEquals(NetworkTransport.WIFI, fgState.transport)
        assertEquals("Cafe_Guest_5G", fgState.normalizedSsid)
        assertTrue(fgState.hasInternet)
        assertTrue(fgState.hasValidatedInternet)
        assertFalse(fgState.isCaptivePortal)
        assertFalse(fgState.locationPermissionGranted)

        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val deniedState = WifiSsidHelper.readCurrentNetworkState(app, sdkInt = Build.VERSION_CODES.R)
        assertEquals(NetworkTransport.WIFI, deniedState.transport)
        assertNull(deniedState.wifiSsid)
        assertFalse(deniedState.locationPermissionGranted)
    }

    @Test
    fun `readCurrentNetworkState reports cellular, ethernet, captive portal, other VPN, and offline states`() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val activeNetwork = cm.activeNetwork!!

        // Cellular with captive portal + other VPN
        val cellularCaps = ShadowNetworkCapabilities.newInstance()
        shadowOf(cellularCaps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(cellularCaps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(cellularCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cellularCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, cellularCaps)

        val cellularState = WifiSsidHelper.readCurrentNetworkState(app, sdkInt = Build.VERSION_CODES.R)
        assertEquals(NetworkTransport.CELLULAR, cellularState.transport)
        assertTrue(cellularState.hasInternet)
        assertFalse(cellularState.hasValidatedInternet)
        assertTrue(cellularState.isCaptivePortal)
        assertTrue(cellularState.otherVpnActive)
        assertNull(cellularState.wifiSsid)

        // Ethernet
        val ethCaps = ShadowNetworkCapabilities.newInstance()
        shadowOf(ethCaps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        shadowOf(ethCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(ethCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, ethCaps)

        val ethState = WifiSsidHelper.readCurrentNetworkState(app, sdkInt = Build.VERSION_CODES.R)
        assertEquals(NetworkTransport.ETHERNET, ethState.transport)
        assertTrue(ethState.hasValidatedInternet)
        assertFalse(ethState.otherVpnActive)

        // Offline (no active network capabilities)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, null)
        val offlineState = WifiSsidHelper.readCurrentNetworkState(app, sdkInt = Build.VERSION_CODES.R)
        assertEquals(NetworkTransport.NONE, offlineState.transport)
        assertFalse(offlineState.hasInternet)
    }
}
