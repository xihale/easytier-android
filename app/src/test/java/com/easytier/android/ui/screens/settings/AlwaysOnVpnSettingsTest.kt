package com.easytier.android.ui.screens.settings

import com.easytier.android.R
import com.easytier.android.core.vpn.AlwaysOnVpnStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AlwaysOnVpnSettingsTest {
    @Test
    fun `alwaysOnVpn entry is registered under Connection section`() {
        val meta = APP_SETTINGS_META.first { it.id == AppSettingId.AlwaysOnVpn }
        assertEquals(AppSettingSection.Connection, meta.section)
        assertEquals(R.string.settings_always_on_vpn, meta.titleRes)
        assertEquals(R.string.settings_keywords_always_on_vpn, meta.keywordsRes)
    }

    @Test
    fun `resolveAlwaysOnVpnBadge maps live states accurately and never claims Off when unavailable`() {
        val unsupported = resolveAlwaysOnVpnBadge(AlwaysOnVpnStatus.UnsupportedApi)
        assertEquals(R.string.settings_permissions_status_manual_check, unsupported.labelRes)
        assertEquals(AlwaysOnBadgeTone.Neutral, unsupported.tone)
        assertNotEquals(R.string.settings_always_on_vpn_status_off, unsupported.labelRes)

        val inactive = resolveAlwaysOnVpnBadge(AlwaysOnVpnStatus.ServiceInactive)
        assertEquals(R.string.settings_always_on_vpn_status_vpn_stopped, inactive.labelRes)
        assertEquals(AlwaysOnBadgeTone.Neutral, inactive.tone)
        assertNotEquals(R.string.settings_always_on_vpn_status_off, inactive.labelRes)

        val liveOff = resolveAlwaysOnVpnBadge(AlwaysOnVpnStatus.Live(isAlwaysOn = false, isLockdownEnabled = false))
        assertEquals(R.string.settings_always_on_vpn_status_off, liveOff.labelRes)
        assertEquals(AlwaysOnBadgeTone.Neutral, liveOff.tone)

        val liveActive = resolveAlwaysOnVpnBadge(AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = false))
        assertEquals(R.string.settings_always_on_vpn_status_active, liveActive.labelRes)
        assertEquals(AlwaysOnBadgeTone.Active, liveActive.tone)

        val liveLockdown = resolveAlwaysOnVpnBadge(AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = true))
        assertEquals(R.string.settings_always_on_vpn_status_lockdown, liveLockdown.labelRes)
        assertEquals(AlwaysOnBadgeTone.Active, liveLockdown.tone)
    }

    @Test
    fun `alwaysOnVpnRowSubtitleRes maps all statuses without false Off fallback`() {
        assertEquals(
            R.string.settings_always_on_vpn_subtitle_unsupported,
            alwaysOnVpnRowSubtitleRes(AlwaysOnVpnStatus.UnsupportedApi),
        )
        assertEquals(
            R.string.settings_always_on_vpn_subtitle_inactive,
            alwaysOnVpnRowSubtitleRes(AlwaysOnVpnStatus.ServiceInactive),
        )
        assertEquals(
            R.string.settings_always_on_vpn_subtitle_off,
            alwaysOnVpnRowSubtitleRes(AlwaysOnVpnStatus.Live(isAlwaysOn = false, isLockdownEnabled = false)),
        )
        assertEquals(
            R.string.settings_always_on_vpn_subtitle_active,
            alwaysOnVpnRowSubtitleRes(AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = false)),
        )
        assertEquals(
            R.string.settings_always_on_vpn_subtitle_active_lockdown,
            alwaysOnVpnRowSubtitleRes(AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = true)),
        )
    }
}
