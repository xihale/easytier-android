package com.easytier.android.core.vpn

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.diagnostics.LogRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoTunnelManifestAndRedactionTest {
    @Test
    fun `manifest declares location permissions AutoTunnelService and AutoTunnelTileService`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(Manifest.permission.ACCESS_COARSE_LOCATION in requestedPermissions)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in requestedPermissions)
        assertTrue(Manifest.permission.ACCESS_BACKGROUND_LOCATION in requestedPermissions)

        val autoTunnelServiceInfo =
            pm.getServiceInfo(ComponentName(context, AutoTunnelService::class.java), 0)
        assertNotNull(autoTunnelServiceInfo)
        assertFalse(autoTunnelServiceInfo.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, autoTunnelServiceInfo.foregroundServiceType)

        val tileServiceInfo =
            pm.getServiceInfo(ComponentName(context, AutoTunnelTileService::class.java), 0)
        assertNotNull(tileServiceInfo)
        assertTrue(tileServiceInfo.exported)
        assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, tileServiceInfo.permission)
    }

    @Test
    fun `LogRedactor redacts ssid key-value pairs and dynamic trusted ssid secrets`() {
        val sample =
            "network changed ssid=\"Home_Fiber_5G\" wifi_ssid=Studio_WiFi bssid=aa:bb:cc:dd:ee:ff"
        val redacted =
            LogRedactor.redactPreSorted(
                input = sample,
                sortedSecrets = LogRedactor.prepareSecrets(setOf("Home_Fiber_5G", "Studio_WiFi")),
            )

        assertFalse(redacted.contains("Home_Fiber_5G"))
        assertFalse(redacted.contains("Studio_WiFi"))
        assertFalse(redacted.contains("aa:bb:cc:dd:ee:ff"))
        assertTrue(redacted.contains(LogRedactor.REDACTED))
    }
}
