package com.easytier.android.core.vpn

import android.app.PendingIntent
import android.os.Build
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EasyTierVpnServiceAlwaysOnTest {
    @Test
    fun createConfigureIntentTargetsMainActivityWithImmutableFlags() {
        val app = RuntimeEnvironment.getApplication() as EasyTierApp
        val pendingIntent = EasyTierVpnService.createConfigureIntent(app)
        val shadow = shadowOf(pendingIntent)

        assertTrue(shadow.isActivity)
        assertEquals(MainActivity::class.java.name, shadow.savedIntent.component?.className)
        assertNotEquals(0, shadow.flags and PendingIntent.FLAG_IMMUTABLE)
        assertNotEquals(0, shadow.flags and PendingIntent.FLAG_UPDATE_CURRENT)
    }

    @Test
    fun resolveAlwaysOnVpnStatusRespectsApiLevelAndServiceState() {
        assertEquals(
            AlwaysOnVpnStatus.UnsupportedApi,
            EasyTierVpnService.resolveAlwaysOnVpnStatus(
                sdkInt = Build.VERSION_CODES.P,
                isServiceActive = true,
                readFlags = { true to true },
            ),
        )
        assertEquals(
            AlwaysOnVpnStatus.ServiceInactive,
            EasyTierVpnService.resolveAlwaysOnVpnStatus(
                sdkInt = Build.VERSION_CODES.Q,
                isServiceActive = false,
                readFlags = { true to true },
            ),
        )
        assertEquals(
            AlwaysOnVpnStatus.Live(isAlwaysOn = false, isLockdownEnabled = false),
            EasyTierVpnService.resolveAlwaysOnVpnStatus(
                sdkInt = Build.VERSION_CODES.Q,
                isServiceActive = true,
                readFlags = { false to false },
            ),
        )
        assertEquals(
            AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = false),
            EasyTierVpnService.resolveAlwaysOnVpnStatus(
                sdkInt = Build.VERSION_CODES.Q,
                isServiceActive = true,
                readFlags = { true to false },
            ),
        )
        assertEquals(
            AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = true),
            EasyTierVpnService.resolveAlwaysOnVpnStatus(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isServiceActive = true,
                readFlags = { true to true },
            ),
        )
        assertEquals(
            AlwaysOnVpnStatus.ServiceInactive,
            EasyTierVpnService.resolveAlwaysOnVpnStatus(
                sdkInt = Build.VERSION_CODES.Q,
                isServiceActive = true,
                readFlags = { throw IllegalStateException("binder unavailable") },
            ),
        )
    }

    @Test
    fun queryAlwaysOnStatusTracksServiceLifecycle() {
        assertEquals(AlwaysOnVpnStatus.ServiceInactive, EasyTierVpnService.queryAlwaysOnStatus())
        assertEquals(
            AlwaysOnVpnStatus.UnsupportedApi,
            EasyTierVpnService.queryAlwaysOnStatus(sdkInt = Build.VERSION_CODES.P),
        )

        val controller = Robolectric.buildService(EasyTierVpnService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(
                AlwaysOnVpnStatus.Live(isAlwaysOn = false, isLockdownEnabled = false),
                EasyTierVpnService.queryAlwaysOnStatus(),
            )
            assertEquals(
                AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = true),
                service.readLiveAlwaysOnStatus(
                    sdkInt = Build.VERSION_CODES.Q,
                    readFlags = { true to true },
                ),
            )

            service.stopVpn()
            assertEquals(AlwaysOnVpnStatus.ServiceInactive, EasyTierVpnService.queryAlwaysOnStatus())
        } finally {
            controller.destroy()
        }
        assertEquals(AlwaysOnVpnStatus.ServiceInactive, EasyTierVpnService.queryAlwaysOnStatus())
    }
}
