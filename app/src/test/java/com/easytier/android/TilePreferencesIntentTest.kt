package com.easytier.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.vpn.AutoTunnelTileService
import com.easytier.android.core.vpn.QuickSettingsTileService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TilePreferencesIntentTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun qsPreferencesIntent(tileClass: Class<*>?): Intent =
        Intent(TileService.ACTION_QS_TILE_PREFERENCES).apply {
            if (tileClass != null) {
                putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(context, tileClass))
            }
        }

    @Test
    fun `resolveTilePreferencesRoute routes AutoTunnelTileService and ignores other tiles or missing extras`() {
        assertEquals(
            AUTO_TUNNEL_SETTINGS_ROUTE,
            resolveTilePreferencesRoute(qsPreferencesIntent(AutoTunnelTileService::class.java)),
        )
        assertNull(resolveTilePreferencesRoute(qsPreferencesIntent(QuickSettingsTileService::class.java)))
        assertNull(resolveTilePreferencesRoute(qsPreferencesIntent(null)))
        assertNull(resolveTilePreferencesRoute(Intent(Intent.ACTION_MAIN)))
        assertNull(resolveTilePreferencesRoute(null))

        val historyIntent =
            qsPreferencesIntent(AutoTunnelTileService::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertNull(resolveTilePreferencesRoute(historyIntent))
    }

    @Test
    fun `ExportDraftHolderViewModel enforces one-shot consumption for tile preferences routes`() {
        val holder = ExportDraftHolderViewModel()
        assertNull(holder.pendingTilePreferencesRoute.value)

        val firstId = holder.enqueueTilePreferencesRoute(AUTO_TUNNEL_SETTINGS_ROUTE)
        assertEquals(
            PendingTilePreferencesRoute(requestId = firstId, route = AUTO_TUNNEL_SETTINGS_ROUTE),
            holder.pendingTilePreferencesRoute.value,
        )

        // Mismatched requestId does not consume
        assertNull(holder.consumeTilePreferencesRoute(firstId + 99))
        assertNotNull(holder.pendingTilePreferencesRoute.value)

        // Matching requestId consumes exactly once
        assertEquals(AUTO_TUNNEL_SETTINGS_ROUTE, holder.consumeTilePreferencesRoute(firstId))
        assertNull(holder.pendingTilePreferencesRoute.value)
        assertNull(holder.consumeTilePreferencesRoute(firstId))

        // Re-enqueuing increments requestId so repeated long-presses re-trigger navigation
        val secondId = holder.enqueueTilePreferencesRoute(AUTO_TUNNEL_SETTINGS_ROUTE)
        assertTrue(secondId > firstId)
        assertEquals(AUTO_TUNNEL_SETTINGS_ROUTE, holder.consumeTilePreferencesRoute(secondId))
        assertNull(holder.pendingTilePreferencesRoute.value)
    }

    @Test
    fun `MainActivity enqueues Auto Tunnel route on create and onNewIntent and clears consumed extra`() {
        val autoTunnelIntent = qsPreferencesIntent(AutoTunnelTileService::class.java)
        val controller = Robolectric.buildActivity(MainActivity::class.java, autoTunnelIntent)
        controller.create()
        try {
            val holder = ViewModelProvider(controller.get())[ExportDraftHolderViewModel::class.java]
            val firstPending = holder.pendingTilePreferencesRoute.value
            assertNotNull("Expected pending route on cold start from AutoTunnelTileService", firstPending)
            assertEquals(AUTO_TUNNEL_SETTINGS_ROUTE, firstPending!!.route)
            assertFalse(autoTunnelIntent.hasExtra(Intent.EXTRA_COMPONENT_NAME))
            assertNull(autoTunnelIntent.action)

            // Consume one-shot route
            assertEquals(AUTO_TUNNEL_SETTINGS_ROUTE, holder.consumeTilePreferencesRoute(firstPending.requestId))
            assertNull(holder.pendingTilePreferencesRoute.value)

            // Long-pressing QuickSettingsTileService via onNewIntent leaves pending route null
            val mainTileIntent = qsPreferencesIntent(QuickSettingsTileService::class.java)
            controller.newIntent(mainTileIntent)
            assertNull(holder.pendingTilePreferencesRoute.value)

            // Long-pressing AutoTunnelTileService via onNewIntent enqueues a new requestId and clears extra
            val secondAutoTunnelIntent = qsPreferencesIntent(AutoTunnelTileService::class.java)
            controller.newIntent(secondAutoTunnelIntent)
            val secondPending = holder.pendingTilePreferencesRoute.value
            assertNotNull("Expected pending route on onNewIntent from AutoTunnelTileService", secondPending)
            assertEquals(AUTO_TUNNEL_SETTINGS_ROUTE, secondPending!!.route)
            assertTrue(secondPending.requestId > firstPending.requestId)
            assertFalse(secondAutoTunnelIntent.hasExtra(Intent.EXTRA_COMPONENT_NAME))
            assertNull(secondAutoTunnelIntent.action)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `MainActivity ignores QuickSettingsTileService, missing extras, and recreated state`() {
        val mainTileIntent = qsPreferencesIntent(QuickSettingsTileService::class.java)
        val mainTileController = Robolectric.buildActivity(MainActivity::class.java, mainTileIntent)
        mainTileController.create()
        try {
            val holder = ViewModelProvider(mainTileController.get())[ExportDraftHolderViewModel::class.java]
            assertNull(holder.pendingTilePreferencesRoute.value)
        } finally {
            mainTileController.destroy()
        }

        val missingExtraIntent = qsPreferencesIntent(null)
        val missingExtraController = Robolectric.buildActivity(MainActivity::class.java, missingExtraIntent)
        missingExtraController.create()
        try {
            val holder = ViewModelProvider(missingExtraController.get())[ExportDraftHolderViewModel::class.java]
            assertNull(holder.pendingTilePreferencesRoute.value)
        } finally {
            missingExtraController.destroy()
        }

        // Configuration-change recreation (savedInstanceState != null) must not re-enqueue
        val recreatedIntent = qsPreferencesIntent(AutoTunnelTileService::class.java)
        val recreatedController = Robolectric.buildActivity(MainActivity::class.java, recreatedIntent)
        recreatedController.create(Bundle().apply { putBoolean("recreated", true) })
        try {
            val holder = ViewModelProvider(recreatedController.get())[ExportDraftHolderViewModel::class.java]
            assertNull(holder.pendingTilePreferencesRoute.value)
        } finally {
            recreatedController.destroy()
        }
    }

    @Test
    fun `resolveInternalRoute routes diagnostic logs action and ignores history flag or other actions`() {
        assertEquals(
            DIAGNOSTIC_LOGS_ROUTE,
            resolveInternalRoute(MainActivity.createDiagnosticLogsIntent(context)),
        )
        assertNull(resolveInternalRoute(Intent(Intent.ACTION_MAIN)))
        assertNull(resolveInternalRoute(null))

        val historyIntent =
            MainActivity.createDiagnosticLogsIntent(context).apply {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertNull(resolveInternalRoute(historyIntent))
    }

    @Test
    fun `MainActivity enqueues diagnostic logs route on create and onNewIntent and ignores recreated state`() {
        val coldIntent = MainActivity.createDiagnosticLogsIntent(context)
        val controller = Robolectric.buildActivity(MainActivity::class.java, coldIntent)
        controller.create()
        try {
            val holder = ViewModelProvider(controller.get())[ExportDraftHolderViewModel::class.java]
            val firstPending = holder.pendingTilePreferencesRoute.value
            assertNotNull("Expected pending diagnostic logs route on cold start", firstPending)
            assertEquals(DIAGNOSTIC_LOGS_ROUTE, firstPending!!.route)
            assertNull(coldIntent.action)

            assertEquals(DIAGNOSTIC_LOGS_ROUTE, holder.consumeTilePreferencesRoute(firstPending.requestId))
            assertNull(holder.pendingTilePreferencesRoute.value)

            val historyIntent =
                MainActivity.createDiagnosticLogsIntent(context).apply {
                    addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
                }
            controller.newIntent(historyIntent)
            assertNull(holder.pendingTilePreferencesRoute.value)

            val warmIntent = MainActivity.createDiagnosticLogsIntent(context)
            controller.newIntent(warmIntent)
            val secondPending = holder.pendingTilePreferencesRoute.value
            assertNotNull("Expected pending diagnostic logs route on warm start onNewIntent", secondPending)
            assertEquals(DIAGNOSTIC_LOGS_ROUTE, secondPending!!.route)
            assertTrue(secondPending.requestId > firstPending.requestId)
            assertNull(warmIntent.action)
        } finally {
            controller.destroy()
        }

        val recreatedIntent = MainActivity.createDiagnosticLogsIntent(context)
        val recreatedController = Robolectric.buildActivity(MainActivity::class.java, recreatedIntent)
        recreatedController.create(Bundle().apply { putBoolean("recreated", true) })
        try {
            val holder = ViewModelProvider(recreatedController.get())[ExportDraftHolderViewModel::class.java]
            assertNull(holder.pendingTilePreferencesRoute.value)
        } finally {
            recreatedController.destroy()
        }
    }

    private fun widgetNetworkIntent(networkId: String?): Intent =
        Intent(context, MainActivity::class.java).apply {
            if (networkId != null) {
                putExtra(MainActivity.EXTRA_WIDGET_NETWORK_ID, networkId)
            }
        }

    @Test
    fun `resolveWidgetNetworkRoute validates, encodes, and filters history or malformed extras`() {
        assertEquals("editor/net-123", resolveWidgetNetworkRoute(widgetNetworkIntent("net-123")))
        assertEquals("editor/net-123", resolveWidgetNetworkRoute(widgetNetworkIntent("  net-123  ")))
        assertEquals(
            "editor/net%2F..%3Ftab%3D1%26focus%3Dmagic",
            resolveWidgetNetworkRoute(widgetNetworkIntent("net/..?tab=1&focus=magic")),
        )
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent(null)))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent("")))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent("   ")))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent("new")))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent(" new ")))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent(".")))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent("..")))
        assertNull(resolveWidgetNetworkRoute(widgetNetworkIntent("bad\nid")))
        assertNull(resolveWidgetNetworkRoute(null))

        val historyIntent =
            widgetNetworkIntent("net-123").apply {
                addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
        assertNull(resolveWidgetNetworkRoute(historyIntent))
    }

    @Test
    fun `MainActivity enqueues widget network editor route on create and onNewIntent and consumes once`() {
        val coldIntent = widgetNetworkIntent("net-1")
        val controller = Robolectric.buildActivity(MainActivity::class.java, coldIntent)
        controller.create()
        try {
            val holder = ViewModelProvider(controller.get())[ExportDraftHolderViewModel::class.java]
            val firstPending = holder.pendingTilePreferencesRoute.value
            assertNotNull("Expected pending editor route on cold start from widget row", firstPending)
            assertEquals("editor/net-1", firstPending!!.route)
            assertFalse(coldIntent.hasExtra(MainActivity.EXTRA_WIDGET_NETWORK_ID))

            // Consume one-shot route
            assertEquals("editor/net-1", holder.consumeTilePreferencesRoute(firstPending.requestId))
            assertNull(holder.pendingTilePreferencesRoute.value)

            // History-flagged intent via onNewIntent is ignored
            val historyIntent =
                widgetNetworkIntent("net-2").apply {
                    addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
                }
            controller.newIntent(historyIntent)
            assertNull(holder.pendingTilePreferencesRoute.value)

            // Invalid "new" extra via onNewIntent is ignored
            controller.newIntent(widgetNetworkIntent("new"))
            assertNull(holder.pendingTilePreferencesRoute.value)

            // Warm start via onNewIntent enqueues a new requestId and clears extra
            val warmIntent = widgetNetworkIntent("net-2")
            controller.newIntent(warmIntent)
            val secondPending = holder.pendingTilePreferencesRoute.value
            assertNotNull("Expected pending editor route on warm start onNewIntent", secondPending)
            assertEquals("editor/net-2", secondPending!!.route)
            assertTrue(secondPending.requestId > firstPending.requestId)
            assertFalse(warmIntent.hasExtra(MainActivity.EXTRA_WIDGET_NETWORK_ID))
        } finally {
            controller.destroy()
        }

        // Configuration-change recreation (savedInstanceState != null) must not re-enqueue
        val recreatedIntent = widgetNetworkIntent("net-3")
        val recreatedController = Robolectric.buildActivity(MainActivity::class.java, recreatedIntent)
        recreatedController.create(Bundle().apply { putBoolean("recreated", true) })
        try {
            val holder = ViewModelProvider(recreatedController.get())[ExportDraftHolderViewModel::class.java]
            assertNull(holder.pendingTilePreferencesRoute.value)
        } finally {
            recreatedController.destroy()
        }
    }
}
