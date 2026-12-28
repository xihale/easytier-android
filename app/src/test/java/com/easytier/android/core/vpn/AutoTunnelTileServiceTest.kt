package com.easytier.android.core.vpn

import android.content.ComponentName
import android.content.pm.PackageManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ControllableShadowTileService::class])
class AutoTunnelTileServiceTest {
    private lateinit var app: EasyTierApp
    private lateinit var service: AutoTunnelTileService
    private lateinit var shadowTileService: ControllableShadowTileService

    @Before
    fun setUp() =
        runBlocking {
            app = RuntimeEnvironment.getApplication() as EasyTierApp
            val repo = app.container.settingsRepository
            repo.setAutoTunnelEnabled(false)
            repo.setAutoTunnelTileAdded(false)
            withTimeout(5_000) {
                repo.settings.first { !it.autoTunnelEnabled && !it.autoTunnelTileAdded }
            }
            service = Robolectric.buildService(AutoTunnelTileService::class.java).create().get()
            shadowTileService = Shadow.extract(service)
        }

    @After
    fun tearDown() =
        runBlocking {
            service.onStopListening()
            val repo = app.container.settingsRepository
            repo.setAutoTunnelEnabled(false)
            repo.setAutoTunnelTileAdded(false)
            withTimeout(5_000) {
                repo.settings.first { !it.autoTunnelEnabled && !it.autoTunnelTileAdded }
            }
            Unit
        }

    @Test
    fun manifestDeclaresToggleableTileMetadataWithoutActiveTileMode() {
        val component = ComponentName(app, AutoTunnelTileService::class.java)
        val serviceInfo =
            app.packageManager.getServiceInfo(
                component,
                PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        val metaData = serviceInfo.metaData
        assertNotNull("Expected AutoTunnelTileService manifest metadata", metaData)
        assertTrue(metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE, false))
        assertFalse(metaData.getBoolean(TileService.META_DATA_ACTIVE_TILE, false))
    }

    @Test
    fun `tile reflects auto tunnel state and toggles setting on click`() =
        runBlocking {
            val repo = app.container.settingsRepository
            service.onStartListening()
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_inactive)
            }
            assertEquals(app.getString(R.string.auto_tunnel_tile_label), service.qsTile.label)
            val syncedAdded = withTimeout(5_000) { repo.settings.first { it.autoTunnelTileAdded } }
            assertTrue(syncedAdded.autoTunnelTileAdded)

            shadowTileService.setLocked(false)
            service.onClick()
            val enabled = withTimeout(5_000) { repo.settings.first { it.autoTunnelEnabled } }
            assertTrue(enabled.autoTunnelEnabled)
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_ACTIVE &&
                    service.qsTile.subtitle == app.getString(R.string.auto_tunnel_tile_subtitle_active)
            }

            service.onClick()
            val disabled = withTimeout(5_000) { repo.settings.first { !it.autoTunnelEnabled } }
            assertFalse(disabled.autoTunnelEnabled)
            awaitCondition {
                ShadowLooper.idleMainLooper()
                service.qsTile.state == Tile.STATE_INACTIVE
            }
        }

    @Test
    fun `onTileAdded and onTileRemoved persist autoTunnelTileAdded flag`() =
        runBlocking {
            val repo = app.container.settingsRepository
            service.onTileAdded()
            val added = withTimeout(5_000) { repo.settings.first { it.autoTunnelTileAdded } }
            assertTrue(added.autoTunnelTileAdded)

            service.onTileRemoved()
            val removed = withTimeout(5_000) { repo.settings.first { !it.autoTunnelTileAdded } }
            assertFalse(removed.autoTunnelTileAdded)
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(15)
            }
        }
    }
}
