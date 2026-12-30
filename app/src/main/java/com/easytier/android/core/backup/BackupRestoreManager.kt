package com.easytier.android.core.backup

import android.content.Context
import com.easytier.android.BuildConfig
import com.easytier.android.core.vpn.AutoTunnelService
import com.easytier.android.core.vpn.AutomationComponents
import com.easytier.android.core.vpn.BootCompletedReceiver
import com.easytier.android.core.vpn.VpnController
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID

/**
 * Storage and lifecycle ports used by [BackupRestoreManager], injectable for unit tests.
 */
internal interface BackupNetworksPort {
    suspend fun getAll(): List<SavedNetwork>

    suspend fun replaceAll(networks: List<SavedNetwork>)
}

internal interface BackupSettingsPort {
    suspend fun getCurrentSettings(): AppSettings

    suspend fun restorePortableSettings(portable: PortableAppSettings)
}

internal interface BackupServiceLifecyclePort {
    suspend fun stopActiveServices()

    fun syncComponentsAfterRestore(settings: PortableAppSettings)
}

/**
 * Coordinates full-app backup creation and atomic staged restore with rollback.
 *
 * Restore guarantees:
 * 1. Decryption, authentication, ZIP safety checks, and schema validation run completely
 *    before any service is stopped or any DataStore mutation occurs.
 * 2. Active VPN and auto-tunnel services stop cleanly before writes begin.
 * 3. Current networks and settings are snapshotted in memory; if any write fails, both
 *    repositories are rolled back to the snapshot while services remain cleanly stopped.
 * 4. On success, `BootCompletedReceiver`, `AutoTunnelService`, and `AutomationComponents`
 *    are re-synced to match the restored preferences.
 */
class BackupRestoreManager internal constructor(
    private val networksPort: BackupNetworksPort,
    private val settingsPort: BackupSettingsPort,
    private val lifecyclePort: BackupServiceLifecyclePort,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillisProvider: () -> Long = System::currentTimeMillis,
    private val appVersionProvider: () -> String = { BuildConfig.VERSION_NAME },
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val kdfIterations: Int = BackupArchiveCodec.DEFAULT_KDF_ITERATIONS,
) {
    constructor(
        context: Context,
        networksRepository: NetworksRepository,
        settingsRepository: SettingsRepository,
        vpnControllerProvider: () -> VpnController,
        isVpnControllerInitialized: () -> Boolean = { true },
    ) : this(
        networksPort =
            object : BackupNetworksPort {
                override suspend fun getAll(): List<SavedNetwork> = networksRepository.getAll()

                override suspend fun replaceAll(networks: List<SavedNetwork>) = networksRepository.replaceAll(networks)
            },
        settingsPort =
            object : BackupSettingsPort {
                override suspend fun getCurrentSettings(): AppSettings = settingsRepository.getCurrentSettings()

                override suspend fun restorePortableSettings(portable: PortableAppSettings) =
                    settingsRepository.restorePortableSettings(portable)
            },
        lifecyclePort =
            object : BackupServiceLifecyclePort {
                private val appContext = context.applicationContext

                override suspend fun stopActiveServices() {
                    AutoTunnelService.stop(appContext)
                    if (isVpnControllerInitialized()) {
                        vpnControllerProvider().stopServiceAndAwait()
                    }
                }

                override fun syncComponentsAfterRestore(settings: PortableAppSettings) {
                    BootCompletedReceiver.syncEnabled(
                        context = appContext,
                        autoStartOnBoot = settings.autoStartOnBoot,
                        autoTunnelEnabled = settings.autoTunnelEnabled,
                    )
                    AutoTunnelService.syncServiceState(appContext, settings.autoTunnelEnabled)
                    AutomationComponents.setEnabled(appContext, settings.allowAutomationIntents)
                }
            },
    )

    /**
     * Serializes all saved networks (without local `instanceId`) and portable settings
     * into a `.etbackup` archive.
     */
    suspend fun createBackup(passphrase: CharArray?): Result<ByteArray> =
        withContext(ioDispatcher) {
            runCatching {
                val networks = networksPort.getAll()
                val settings = settingsPort.getCurrentSettings()
                val payload =
                    BackupPayload(
                        schemaVersion = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
                        createdAt = nowMillisProvider(),
                        appVersion = appVersionProvider(),
                        networks = networks.map(BackupNetworkEntry::fromSavedNetwork),
                        settings = PortableAppSettings.fromAppSettings(settings),
                    )
                BackupArchiveCodec.encode(
                    payload = payload,
                    passphrase = passphrase,
                    kdfIterations = kdfIterations,
                )
            }
        }

    /**
     * Reads and inspects a `.etbackup` stream without mutating any local state or stopping services.
     */
    suspend fun inspectBackup(inputStream: InputStream): Result<BackupInspection> =
        withContext(ioDispatcher) {
            runCatching {
                val bytes = BackupArchiveCodec.readBoundedArchiveBytes(inputStream)
                BackupArchiveCodec.inspect(bytes).getOrThrow()
            }
        }

    /**
     * Decrypts and validates an inspected backup archive without touching storage or services.
     */
    suspend fun prepareRestore(
        archiveBytes: ByteArray,
        passphrase: CharArray? = null,
    ): Result<PreparedBackupRestore> =
        withContext(ioDispatcher) {
            BackupArchiveCodec.decode(archiveBytes, passphrase).map { (header, payload) ->
                PreparedBackupRestore(
                    header = header,
                    payload = payload,
                    summary = BackupSummary.fromPayload(payload),
                )
            }
        }

    /**
     * Atomically applies a validated [PreparedBackupRestore] with service teardown,
     * in-memory snapshot rollback on failure, and post-restore component re-sync.
     */
    suspend fun commitRestore(prepared: PreparedBackupRestore): Result<BackupSummary> =
        withContext(ioDispatcher) {
            runCatching {
                // 1. Stop active VPN and auto-tunnel services before mutating DataStore.
                lifecyclePort.stopActiveServices()

                // 2. Snapshot current state in memory for rollback.
                val snapshotNetworks = networksPort.getAll()
                val snapshotSettings = PortableAppSettings.fromAppSettings(settingsPort.getCurrentSettings())

                val idMap = mutableMapOf<String, String>()
                val restoredNetworks =
                    prepared.payload.networks.map { entry ->
                        val restored = entry.toRestoredSavedNetwork(idProvider = idProvider)
                        val refId = entry.backupRefId?.trim()?.takeIf { it.isNotEmpty() }
                        if (refId != null) {
                            idMap.putIfAbsent(refId, restored.id)
                        }
                        restored
                    }
                val restoredSettings = prepared.payload.settings.remapNetworkReferences(idMap)

                // 3. Apply writes; roll back both stores if any write throws.
                try {
                    networksPort.replaceAll(restoredNetworks)
                    settingsPort.restorePortableSettings(restoredSettings)
                } catch (writeError: Throwable) {
                    runCatching { networksPort.replaceAll(snapshotNetworks) }
                        .onFailure { writeError.addSuppressed(it) }
                    runCatching { settingsPort.restorePortableSettings(snapshotSettings) }
                        .onFailure { writeError.addSuppressed(it) }
                    throw writeError
                }

                // 4. Re-sync Android components to match the restored preferences.
                lifecyclePort.syncComponentsAfterRestore(restoredSettings)

                prepared.summary
            }
        }
}
