package com.easytier.android.core.vpn

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.location.LocationManager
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
}
