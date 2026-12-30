package com.easytier.android.ui.screens.settings

import com.easytier.android.R
import com.easytier.android.core.vpn.AlwaysOnVpnStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun `resolveAlwaysOnVpnUiState overrides inactive and unsupported fallbacks in engine-only mode`() {
        for (status in listOf(AlwaysOnVpnStatus.ServiceInactive, AlwaysOnVpnStatus.UnsupportedApi)) {
            val state =
                resolveAlwaysOnVpnUiState(
                    status = status,
                    enableVpn = false,
                )
            assertEquals(R.string.settings_always_on_vpn_subtitle_vpn_off, state.rowSubtitleRes)
            assertNotEquals(R.string.settings_always_on_vpn_subtitle_inactive, state.rowSubtitleRes)
            assertEquals(R.string.settings_always_on_vpn_status_vpn_off, state.badge.labelRes)
            assertEquals(AlwaysOnBadgeTone.Neutral, state.badge.tone)
            assertEquals(R.string.settings_permissions_always_on_desc_vpn_off, state.permissionsDescriptionRes)
            assertEquals(R.string.settings_always_on_vpn_fallback_vpn_off, state.sheetFallbackDescriptionRes)
            assertFalse(state.showLiveStatusRows)
            assertTrue(state.isEngineOnly)
            assertNull(state.lockdownConflict)

            assertEquals(
                R.string.settings_always_on_vpn_subtitle_vpn_off,
                alwaysOnVpnRowSubtitleRes(status = status, enableVpn = false),
            )
            assertEquals(
                R.string.settings_always_on_vpn_status_vpn_off,
                resolveAlwaysOnVpnBadge(status = status, enableVpn = false).labelRes,
            )
        }
    }

    @Test
    fun `resolveAlwaysOnVpnUiState preserves vpn-enabled states when automation is off`() {
        val inactive =
            resolveAlwaysOnVpnUiState(
                status = AlwaysOnVpnStatus.ServiceInactive,
                enableVpn = true,
            )
        assertEquals(R.string.settings_always_on_vpn_subtitle_inactive, inactive.rowSubtitleRes)
        assertEquals(R.string.settings_always_on_vpn_status_vpn_stopped, inactive.badge.labelRes)
        assertEquals(R.string.settings_permissions_always_on_desc, inactive.permissionsDescriptionRes)
        assertEquals(R.string.settings_always_on_vpn_fallback_inactive, inactive.sheetFallbackDescriptionRes)
        assertFalse(inactive.showLiveStatusRows)
        assertFalse(inactive.isEngineOnly)
        assertNull(inactive.lockdownConflict)

        val liveActive =
            resolveAlwaysOnVpnUiState(
                status = AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = false),
                enableVpn = true,
            )
        assertEquals(R.string.settings_always_on_vpn_subtitle_active, liveActive.rowSubtitleRes)
        assertEquals(R.string.settings_always_on_vpn_status_active, liveActive.badge.labelRes)
        assertEquals(AlwaysOnBadgeTone.Active, liveActive.badge.tone)
        assertEquals(R.string.settings_permissions_always_on_desc_active, liveActive.permissionsDescriptionRes)
        assertNull(liveActive.sheetFallbackDescriptionRes)
        assertTrue(liveActive.showLiveStatusRows)
        assertFalse(liveActive.isEngineOnly)
        assertNull(liveActive.lockdownConflict)
    }

    @Test
    fun `resolveAlwaysOnVpnUiState emits preventive warning for single and combined automation`() {
        val autoTunnelOnly =
            resolveAlwaysOnVpnUiState(
                status = AlwaysOnVpnStatus.ServiceInactive,
                enableVpn = true,
                autoTunnelEnabled = true,
                idleSleepEnabled = false,
            )
        val autoTunnelConflict = assertNotNullAndReturn(autoTunnelOnly.lockdownConflict)
        assertEquals(AlwaysOnConflictSeverity.Warning, autoTunnelConflict.severity)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_title, autoTunnelConflict.titleRes)
        assertEquals(R.string.settings_always_on_vpn_lockdown_warning_auto_tunnel, autoTunnelConflict.messageRes)

        val idleSleepOnly =
            resolveAlwaysOnVpnUiState(
                status = AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = false),
                enableVpn = true,
                autoTunnelEnabled = false,
                idleSleepEnabled = true,
            )
        val idleSleepConflict = assertNotNullAndReturn(idleSleepOnly.lockdownConflict)
        assertEquals(AlwaysOnConflictSeverity.Warning, idleSleepConflict.severity)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_title, idleSleepConflict.titleRes)
        assertEquals(R.string.settings_always_on_vpn_lockdown_warning_idle_sleep, idleSleepConflict.messageRes)

        val both =
            resolveAlwaysOnVpnUiState(
                status = AlwaysOnVpnStatus.UnsupportedApi,
                enableVpn = false,
                autoTunnelEnabled = true,
                idleSleepEnabled = true,
            )
        val bothConflict = assertNotNullAndReturn(both.lockdownConflict)
        assertEquals(AlwaysOnConflictSeverity.Warning, bothConflict.severity)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_title, bothConflict.titleRes)
        assertEquals(R.string.settings_always_on_vpn_lockdown_warning_both, bothConflict.messageRes)
    }

    @Test
    fun `resolveAlwaysOnVpnUiState elevates conflict to error when lockdown is live with automation`() {
        val liveLockdown = AlwaysOnVpnStatus.Live(isAlwaysOn = true, isLockdownEnabled = true)

        val autoTunnelConflict =
            assertNotNullAndReturn(
                resolveAlwaysOnVpnUiState(
                    status = liveLockdown,
                    enableVpn = true,
                    autoTunnelEnabled = true,
                    idleSleepEnabled = false,
                ).lockdownConflict,
            )
        assertEquals(AlwaysOnConflictSeverity.Error, autoTunnelConflict.severity)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_active_title, autoTunnelConflict.titleRes)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_auto_tunnel, autoTunnelConflict.messageRes)

        val idleSleepConflict =
            assertNotNullAndReturn(
                resolveAlwaysOnVpnUiState(
                    status = liveLockdown,
                    enableVpn = true,
                    autoTunnelEnabled = false,
                    idleSleepEnabled = true,
                ).lockdownConflict,
            )
        assertEquals(AlwaysOnConflictSeverity.Error, idleSleepConflict.severity)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_active_title, idleSleepConflict.titleRes)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_idle_sleep, idleSleepConflict.messageRes)

        val bothConflict =
            assertNotNullAndReturn(
                resolveAlwaysOnVpnUiState(
                    status = liveLockdown,
                    enableVpn = true,
                    autoTunnelEnabled = true,
                    idleSleepEnabled = true,
                ).lockdownConflict,
            )
        assertEquals(AlwaysOnConflictSeverity.Error, bothConflict.severity)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_active_title, bothConflict.titleRes)
        assertEquals(R.string.settings_always_on_vpn_lockdown_conflict_both, bothConflict.messageRes)

        val noAutomation =
            resolveAlwaysOnVpnUiState(
                status = liveLockdown,
                enableVpn = true,
                autoTunnelEnabled = false,
                idleSleepEnabled = false,
            )
        assertNull(noAutomation.lockdownConflict)
    }

    private fun <T> assertNotNullAndReturn(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
