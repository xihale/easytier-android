package com.easytier.android.core.backup

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.data.store.SplitTunnelMode
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class BackupRestoreManagerTest {
    private class FakeNetworksPort(
        initial: List<SavedNetwork> = emptyList(),
    ) : BackupNetworksPort {
        var networks: List<SavedNetwork> = initial
        var writeCount: Int = 0
        var failNextWrite: Boolean = false
        val events = mutableListOf<String>()

        override suspend fun getAll(): List<SavedNetwork> = networks

        override suspend fun replaceAll(networks: List<SavedNetwork>) {
            writeCount++
            events.add("networks.replaceAll(${networks.size})")
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("Simulated networks disk failure")
            }
            this.networks = networks
        }
    }

    private class FakeSettingsPort(
        initial: AppSettings = AppSettings(),
    ) : BackupSettingsPort {
        var settings: AppSettings = initial
        var writeCount: Int = 0
        var failNextWrite: Boolean = false
        val events = mutableListOf<String>()

        override suspend fun getCurrentSettings(): AppSettings = settings

        override suspend fun restorePortableSettings(portable: PortableAppSettings) {
            writeCount++
            events.add("settings.restorePortableSettings")
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("Simulated settings disk failure")
            }
            val n = portable.normalized()
            // Preserve transient / device-local fields while updating portable fields
            settings =
                settings.copy(
                    themeMode = n.themeMode,
                    networksSortMode = NetworkSortMode.fromWireValue(n.networksSortMode),
                    enableVpn = n.enableVpn,
                    splitTunnelMode = n.splitTunnelMode,
                    splitTunnelApps = n.splitTunnelApps,
                    pinnedPeers = n.pinnedPeers,
                    allowLanAccess = n.allowLanAccess,
                    autoStartOnBoot = n.autoStartOnBoot,
                    allowAutomationIntents = n.allowAutomationIntents,
                    autoTunnelEnabled = n.autoTunnelEnabled,
                    trustedWifiSsids = n.trustedWifiSsids,
                    autoTunnelUseWildcards = n.autoTunnelUseWildcards,
                    autoTunnelOnUntrustedWifi = n.autoTunnelOnUntrustedWifi,
                    autoTunnelOnMobileData = n.autoTunnelOnMobileData,
                    autoTunnelOnEthernet = n.autoTunnelOnEthernet,
                    autoTunnelStopOnNoInternet = n.autoTunnelStopOnNoInternet,
                    autoTunnelPauseOnCaptivePortal = n.autoTunnelPauseOnCaptivePortal,
                    autoTunnelWifiStopDelaySec = n.autoTunnelWifiStopDelaySec,
                    idleSleepMinutes = n.idleSleepMinutes,
                    sleepScheduleEnabled = n.sleepScheduleEnabled,
                    sleepScheduleStartMinutes = n.sleepScheduleStartMinutes,
                    sleepScheduleEndMinutes = n.sleepScheduleEndMinutes,
                    keepAwakeWhileCharging = n.keepAwakeWhileCharging,
                    keepAwakeOnWirelessDebugging = n.keepAwakeOnWirelessDebugging,
                    enableSocks5 = n.enableSocks5,
                    socks5Port = n.socks5Port,
                    dnsServers = n.dnsServers,
                    customHosts = n.customHosts,
                    updateCheckInterval = n.updateCheckInterval,
                )
        }
    }

    private class FakeLifecyclePort : BackupServiceLifecyclePort {
        var stopCount: Int = 0
        var syncedSettings: PortableAppSettings? = null
        val events = mutableListOf<String>()

        override suspend fun stopActiveServices() {
            stopCount++
            events.add("lifecycle.stopActiveServices")
        }

        override fun syncComponentsAfterRestore(settings: PortableAppSettings) {
            syncedSettings = settings
            events.add("lifecycle.syncComponentsAfterRestore")
        }
    }

    @Test
    fun `export and restore on clean install restores all portable data with fresh instanceIds and syncs components`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sourceNetwork =
                SavedNetwork(
                    id = "orig-id-1",
                    config =
                        NetworkConfig(
                            instanceId = "orig-id-1",
                            networkName = "prod-mesh",
                            networkSecret = "top-secret-key",
                        ),
                    enabled = true,
                    isPinned = true,
                    sortOrder = 2,
                )
            val sourceSettings =
                AppSettings(
                    themeMode = "dark",
                    networksSortMode = NetworkSortMode.Custom,
                    trustedWifiSsids = setOf("HomeWiFi", "StudioWiFi"),
                    autoTunnelUseWildcards = true,
                    splitTunnelMode = SplitTunnelMode.Exclude,
                    splitTunnelApps = setOf("com.app.one", "com.app.two"),
                    dnsServers = listOf("tls://9.9.9.9"),
                    customHosts = listOf("10.144.0.5 home.lan"),
                    pinnedPeers = setOf("peer-1"),
                    enableSocks5 = true,
                    socks5Port = 2080,
                    idleSleepMinutes = 15,
                    sleepScheduleEnabled = true,
                    autoStartOnBoot = true,
                    autoTunnelEnabled = true,
                    allowAutomationIntents = true,
                    // Transient device-local fields that must NOT be restored
                    serviceDesiredRunning = true,
                    notificationPermissionPrompted = true,
                    batteryOptimizationPrompted = true,
                    quickTileAdded = true,
                    autoTunnelTileAdded = true,
                    lastUpdateCheckAt = 999_999L,
                    pendingUpdateVersion = "9.9.9",
                    updateCheckEtag = "etag-abc",
                    updateCheckCachedVersion = "9.9.9",
                )

            val sourceManager =
                BackupRestoreManager(
                    networksPort = FakeNetworksPort(listOf(sourceNetwork)),
                    settingsPort = FakeSettingsPort(sourceSettings),
                    lifecyclePort = FakeLifecyclePort(),
                    ioDispatcher = dispatcher,
                    appVersionProvider = { "1.0.0" },
                    kdfIterations = 2_000,
                )

            val archiveBytes = sourceManager.createBackup("my-pass".toCharArray()).getOrThrow()

            // Restore into a clean target device with its own device-local state
            val targetNetworks = FakeNetworksPort(emptyList())
            val targetSettings =
                FakeSettingsPort(
                    AppSettings(
                        quickTileAdded = false,
                        notificationPermissionPrompted = false,
                        pendingUpdateVersion = "",
                    ),
                )
            val targetLifecycle = FakeLifecyclePort()
            val idSeq = AtomicInteger(1)
            val targetManager =
                BackupRestoreManager(
                    networksPort = targetNetworks,
                    settingsPort = targetSettings,
                    lifecyclePort = targetLifecycle,
                    ioDispatcher = dispatcher,
                    idProvider = { "fresh-uuid-${idSeq.getAndIncrement()}" },
                    kdfIterations = 2_000,
                )

            val prepared = targetManager.prepareRestore(archiveBytes, "my-pass".toCharArray()).getOrThrow()
            // prepareRestore must NOT touch storage or stop services
            assertEquals(0, targetLifecycle.stopCount)
            assertEquals(0, targetNetworks.writeCount)
            assertEquals(0, targetSettings.writeCount)

            val summary = targetManager.commitRestore(prepared).getOrThrow()
            assertEquals(1, summary.networkCount)
            assertEquals(1, targetLifecycle.stopCount)
            assertEquals(1, targetNetworks.networks.size)

            val restoredNet = targetNetworks.networks.single()
            assertEquals("fresh-uuid-1", restoredNet.id)
            assertEquals("fresh-uuid-1", restoredNet.config.instanceId)
            assertNotEquals("orig-id-1", restoredNet.id)
            assertEquals("top-secret-key", restoredNet.config.networkSecret)
            assertTrue(restoredNet.enabled)
            assertTrue(restoredNet.isPinned)
            assertEquals(2, restoredNet.sortOrder)

            // Verify portable settings restored
            assertEquals("dark", targetSettings.settings.themeMode)
            assertEquals(NetworkSortMode.Custom, targetSettings.settings.networksSortMode)
            assertEquals(setOf("HomeWiFi", "StudioWiFi"), targetSettings.settings.trustedWifiSsids)
            assertTrue(targetSettings.settings.autoTunnelUseWildcards)
            assertEquals(setOf("com.app.one", "com.app.two"), targetSettings.settings.splitTunnelApps)
            assertEquals(listOf("tls://9.9.9.9"), targetSettings.settings.dnsServers)
            assertEquals(listOf("10.144.0.5 home.lan"), targetSettings.settings.customHosts)
            assertEquals(setOf("peer-1"), targetSettings.settings.pinnedPeers)
            assertEquals(2080, targetSettings.settings.socks5Port)
            assertEquals(15, targetSettings.settings.idleSleepMinutes)
            assertTrue(targetSettings.settings.sleepScheduleEnabled)

            // Verify transient fields were NOT copied from source
            assertFalse(targetSettings.settings.serviceDesiredRunning)
            assertFalse(targetSettings.settings.quickTileAdded)
            assertEquals("", targetSettings.settings.pendingUpdateVersion)

            // Verify component re-sync ran with restored flags
            val synced = targetLifecycle.syncedSettings!!
            assertTrue(synced.autoStartOnBoot)
            assertTrue(synced.autoTunnelEnabled)
            assertTrue(synced.allowAutomationIntents)
        }

    @Test
    fun `wrong passphrase leaves repositories untouched and does not stop active services`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val existingNet =
                SavedNetwork(
                    id = "keep-me",
                    config = NetworkConfig(instanceId = "keep-me", networkName = "existing"),
                )
            val networksPort = FakeNetworksPort(listOf(existingNet))
            val settingsPort = FakeSettingsPort(AppSettings(socks5Port = 4321))
            val lifecyclePort = FakeLifecyclePort()
            val manager =
                BackupRestoreManager(
                    networksPort = networksPort,
                    settingsPort = settingsPort,
                    lifecyclePort = lifecyclePort,
                    ioDispatcher = dispatcher,
                    kdfIterations = 2_000,
                )

            val archive = manager.createBackup("secret123".toCharArray()).getOrThrow()
            val result = manager.prepareRestore(archive, "wrong-password".toCharArray())

            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is BackupAuthFailedException)
            assertEquals(0, lifecyclePort.stopCount)
            assertEquals(0, networksPort.writeCount)
            assertEquals(0, settingsPort.writeCount)
            assertEquals("keep-me", networksPort.networks.single().id)
            assertEquals(4321, settingsPort.settings.socks5Port)
        }

    @Test
    fun `rollback restores networks and settings snapshots and leaves services stopped when settings write fails`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val originalNet =
                SavedNetwork(
                    id = "original-id",
                    config = NetworkConfig(instanceId = "original-id", networkName = "original-net"),
                )
            val originalSettings = AppSettings(themeMode = "light", socks5Port = 1111)
            val networksPort = FakeNetworksPort(listOf(originalNet))
            val settingsPort = FakeSettingsPort(originalSettings)
            val lifecyclePort = FakeLifecyclePort()

            val backupNet =
                SavedNetwork(
                    id = "backup-id",
                    config = NetworkConfig(instanceId = "backup-id", networkName = "backup-net"),
                )
            val payload =
                BackupPayload(
                    networks = listOf(BackupNetworkEntry.fromSavedNetwork(backupNet)),
                    settings = PortableAppSettings(themeMode = "dark", socks5Port = 9999),
                )
            val prepared =
                PreparedBackupRestore(
                    header = BackupEnvelopeHeader(encrypted = false),
                    payload = payload,
                    summary = BackupSummary.fromPayload(payload),
                )

            // Inject failure on settings write (after networks write succeeds)
            settingsPort.failNextWrite = true

            val manager =
                BackupRestoreManager(
                    networksPort = networksPort,
                    settingsPort = settingsPort,
                    lifecyclePort = lifecyclePort,
                    ioDispatcher = dispatcher,
                )

            val result = manager.commitRestore(prepared)
            assertTrue(result.isFailure)

            // Services were stopped before writes and NOT re-synced after rollback
            assertEquals(1, lifecyclePort.stopCount)
            assertEquals(null, lifecyclePort.syncedSettings)

            // Both networks and settings rolled back to original snapshot
            assertEquals(1, networksPort.networks.size)
            assertEquals("original-id", networksPort.networks.single().id)
            assertEquals("light", settingsPort.settings.themeMode)
            assertEquals(1111, settingsPort.settings.socks5Port)
        }
}
