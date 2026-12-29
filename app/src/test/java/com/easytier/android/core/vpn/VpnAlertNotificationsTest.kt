package com.easytier.android.core.vpn

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import com.easytier.android.ACTION_OPEN_DIAGNOSTIC_LOGS
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnAlertNotificationsTest {
    private lateinit var app: EasyTierApp
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as EasyTierApp
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        VpnAlertNotifications.resetPermissionAlertDeduplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        VpnAlertNotifications.resetPermissionAlertDeduplication()
        notificationManager.cancelAll()
    }

    @Test
    fun postFailureAlertIncludesDiagnosticLogsActionAndOpenLogsOnFailureFlag() {
        val posted =
            VpnAlertNotifications.postFailureAlert(
                context = app,
                title = app.getString(R.string.vpn_alert_title),
                message = app.getString(R.string.vpn_post_update_recovery_failed_text),
            )
        assertTrue(posted)

        val alert = shadowOf(notificationManager).getNotification(VpnAlertNotifications.FAILURE_NOTIFICATION_ID)
        assertNotNull(alert)

        val contentTarget = shadowOf(alert!!.contentIntent).savedIntent
        assertEquals(VpnGrantTrampolineActivity::class.java.name, contentTarget.component?.className)
        assertTrue(
            "Failure alert content intent must set EXTRA_OPEN_LOGS_ON_FAILURE",
            contentTarget.getBooleanExtra(VpnGrantTrampolineActivity.EXTRA_OPEN_LOGS_ON_FAILURE, false),
        )

        val actions = alert.actions
        assertNotNull("Failure alert must include Diagnostic logs action", actions)
        assertEquals(1, actions!!.size)
        assertEquals(app.getString(R.string.vpn_alert_action_logs), actions[0].title?.toString())
        val logsIntent = shadowOf(actions[0].actionIntent).savedIntent
        assertEquals(MainActivity::class.java.name, logsIntent.component?.className)
        assertEquals(ACTION_OPEN_DIAGNOSTIC_LOGS, logsIntent.action)
    }

    @Test
    fun postPermissionAlertOmitsDiagnosticLogsActionAndOpenLogsFlag() {
        val posted =
            VpnAlertNotifications.postPermissionAlert(
                context = app,
                title = app.getString(R.string.vpn_post_update_permission_title),
                message = app.getString(R.string.vpn_post_update_permission_text),
            )
        assertTrue(posted)

        val alert = shadowOf(notificationManager).getNotification(VpnAlertNotifications.PERMISSION_NOTIFICATION_ID)
        assertNotNull(alert)

        val contentTarget = shadowOf(alert!!.contentIntent).savedIntent
        assertEquals(VpnGrantTrampolineActivity::class.java.name, contentTarget.component?.className)
        assertFalse(
            "Permission-only alert must not set EXTRA_OPEN_LOGS_ON_FAILURE",
            contentTarget.getBooleanExtra(VpnGrantTrampolineActivity.EXTRA_OPEN_LOGS_ON_FAILURE, false),
        )
        assertTrue(
            "Permission-only alert must not include Diagnostic logs action",
            alert.actions.isNullOrEmpty(),
        )
    }

    @Test
    fun failureAlertActionLabelIsLocalizedInEnglishAndChinese() {
        val enContext = localizedContext(Locale.ENGLISH)
        val zhContext = localizedContext(Locale.SIMPLIFIED_CHINESE)

        assertEquals("Diagnostic logs", enContext.getString(R.string.vpn_alert_action_logs))
        assertEquals("诊断日志", zhContext.getString(R.string.vpn_alert_action_logs))
    }

    private fun localizedContext(locale: Locale): Context {
        val config =
            Configuration(app.resources.configuration).apply {
                setLocale(locale)
            }
        return app.createConfigurationContext(config)
    }
}
