package com.easytier.android.ui.screens.editor

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.SplitTunnelMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import java.security.SecureRandom

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun loadNullIsIdempotentAndPreservesUnsavedNewNetworkDraft() =
        runTest(mainDispatcher) {
            var createCount = 0
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = { null },
                    createNewNetwork = {
                        createCount++
                        SavedNetwork(
                            id = "new-draft-$createCount",
                            config = NetworkConfig(instanceId = "new-draft-$createCount"),
                        )
                    },
                )

            vm.load(null)
            advanceUntilIdle()

            val initial = vm.network.value
            assertNotNull(initial)
            assertEquals(1, createCount)
            assertEquals("new-draft-1", initial!!.id)

            vm.update { it.copy(networkName = "unsaved-new-mesh", networkSecret = "secret-123") }
            val edited = vm.network.value
            assertEquals("unsaved-new-mesh", edited?.config?.networkName)
            assertNotEquals(vm.original.value, edited)

            // Simulate re-entering NetworkEditorScreen after popping back from TomlIoScreen.
            vm.load(null)
            advanceUntilIdle()

            assertEquals(1, createCount)
            assertEquals("new-draft-1", vm.network.value?.id)
            assertEquals(
                "unsaved-new-mesh",
                vm.network.value
                    ?.config
                    ?.networkName,
            )
            assertEquals(
                "secret-123",
                vm.network.value
                    ?.config
                    ?.networkSecret,
            )
            assertEquals(initial, vm.original.value)
            assertNotEquals(vm.original.value, vm.network.value)
        }

    @Test
    fun loadExistingIdIsIdempotentAndPreservesUnsavedEdits() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "existing-net-1",
                    config =
                        NetworkConfig(
                            instanceId = "existing-net-1",
                            networkName = "saved-name",
                            networkSecret = "saved-secret",
                        ),
                )
            var loadCount = 0
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = { id ->
                        loadCount++
                        if (id == persisted.id) persisted else null
                    },
                )

            vm.load(persisted.id)
            advanceUntilIdle()

            assertEquals(1, loadCount)
            assertEquals(persisted, vm.network.value)
            assertEquals(persisted, vm.original.value)

            vm.update { it.copy(networkName = "edited-name", hostname = "my-phone") }
            val dirtyDraft = vm.network.value
            assertNotEquals(vm.original.value, dirtyDraft)

            // Simulate returning from TomlIoScreen where LaunchedEffect(networkId) re-runs.
            vm.load(persisted.id)
            advanceUntilIdle()

            assertEquals(1, loadCount)
            assertEquals(dirtyDraft, vm.network.value)
            assertEquals(
                "edited-name",
                vm.network.value
                    ?.config
                    ?.networkName,
            )
            assertEquals(
                "my-phone",
                vm.network.value
                    ?.config
                    ?.hostname,
            )
            assertEquals(persisted, vm.original.value)
        }

    @Test
    fun loadDifferentIdReplacesCurrentNetwork() =
        runTest(mainDispatcher) {
            val first =
                SavedNetwork(
                    id = "net-a",
                    config = NetworkConfig(instanceId = "net-a", networkName = "alpha"),
                )
            val second =
                SavedNetwork(
                    id = "net-b",
                    config = NetworkConfig(instanceId = "net-b", networkName = "beta"),
                )
            val storage = mapOf(first.id to first, second.id to second)
            var loadCount = 0
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = { id ->
                        loadCount++
                        storage[id]
                    },
                )

            vm.load(first.id)
            advanceUntilIdle()
            vm.update { it.copy(networkName = "alpha-dirty") }

            vm.load(second.id)
            advanceUntilIdle()

            assertEquals(2, loadCount)
            assertEquals(second, vm.network.value)
            assertEquals(second, vm.original.value)
        }

    @Test
    fun loadSkipsDuplicateInFlightRequestForSameId() =
        runTest(mainDispatcher) {
            val gate = CompletableDeferred<SavedNetwork?>()
            val persisted =
                SavedNetwork(
                    id = "slow-net",
                    config = NetworkConfig(instanceId = "slow-net", networkName = "slow-mesh"),
                )
            var loadCount = 0
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = {
                        loadCount++
                        gate.await()
                    },
                )

            vm.load(persisted.id)
            vm.load(persisted.id)
            gate.complete(persisted)
            advanceUntilIdle()

            assertEquals(1, loadCount)
            assertEquals(persisted, vm.network.value)
        }

    @Test
    fun updateSplitTunnelOverrideMarksDraftDirtyAndPersistsNormalizedOverride() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "work-net",
                    config =
                        NetworkConfig(
                            instanceId = "work-net",
                            networkName = "Work VPN",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                )
            var savedNetwork: SavedNetwork? = null
            val gateway =
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(false)

                    override suspend fun getNetwork(id: String): SavedNetwork? = if (id == persisted.id) persisted else null

                    override suspend fun allNetworks(): List<SavedNetwork> = listOf(persisted)

                    override suspend fun saveNetwork(network: SavedNetwork) {
                        savedNetwork = network
                    }

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) = Unit

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> = Result.success(Unit)
                }
            val vm =
                EditorViewModel(
                    gateway = gateway,
                    formatter =
                        object : EditorErrorFormatter {
                            override fun formatError(error: com.easytier.android.core.validation.ValidationError) = error.toString()

                            override fun formatFieldLabel(fieldKey: String) = fieldKey

                            override fun formatFieldSummary(
                                fieldKey: String,
                                errorMessage: String,
                            ) = "$fieldKey: $errorMessage"

                            override fun startFailedFallback() = "failed"
                        },
                )

            vm.load(persisted.id)
            advanceUntilIdle()
            assertEquals(null, vm.network.value?.splitTunnelOverride)

            vm.selectSplitTunnelMode(SplitTunnelMode.Include)
            vm.toggleSplitTunnelApp("  com.slack  ")
            vm.toggleSplitTunnelApp("")
            vm.toggleSplitTunnelApp("com.github.android")
            assertNotEquals(vm.original.value, vm.network.value)

            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertEquals("work-net", savedId)
            assertEquals(
                SplitTunnelOverride(
                    mode = SplitTunnelMode.Include,
                    apps = setOf("com.slack", "com.github.android"),
                ),
                savedNetwork?.splitTunnelOverride,
            )
            assertEquals(vm.original.value, vm.network.value)
        }

    @Test
    fun renameOnSaveAndApplyPreservesIdAndTriggersOnEnabledChanged() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "uuid-net-1",
                    config =
                        NetworkConfig(
                            instanceId = "uuid-net-1",
                            networkName = "alpha",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = true,
                )
            var savedNetwork: SavedNetwork? = null
            val enabledCalls = mutableListOf<Pair<SavedNetwork, Boolean>>()
            val gateway =
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(true)

                    override suspend fun getNetwork(id: String): SavedNetwork? = if (id == persisted.id) persisted else null

                    override suspend fun allNetworks(): List<SavedNetwork> = listOf(persisted)

                    override suspend fun saveNetwork(network: SavedNetwork) {
                        savedNetwork = network
                    }

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) {
                        enabledCalls.add(network to enabled)
                    }

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> = Result.success(Unit)
                }
            val vm =
                EditorViewModel(
                    gateway = gateway,
                    formatter =
                        object : EditorErrorFormatter {
                            override fun formatError(error: com.easytier.android.core.validation.ValidationError) = error.toString()

                            override fun formatFieldLabel(fieldKey: String) = fieldKey

                            override fun formatFieldSummary(
                                fieldKey: String,
                                errorMessage: String,
                            ) = "$fieldKey: $errorMessage"

                            override fun startFailedFallback() = "failed"
                        },
                )

            vm.load(persisted.id)
            advanceUntilIdle()
            vm.update { it.copy(networkName = "alpha-renamed") }

            var savedId: String? = null
            vm.save(startEnabled = true) { savedId = it }
            advanceUntilIdle()

            assertEquals("uuid-net-1", savedId)
            assertEquals("uuid-net-1", savedNetwork?.id)
            assertEquals("alpha-renamed", savedNetwork?.config?.networkName)
            assertEquals(1, enabledCalls.size)
            assertEquals("uuid-net-1", enabledCalls.single().first.id)
            assertEquals(
                "alpha-renamed",
                enabledCalls
                    .single()
                    .first.config.networkName,
            )
            assertEquals(true, enabledCalls.single().second)
        }

    @Test
    fun renameOnSaveWithoutApplyPreservesIdAndSkipsRestart() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "uuid-net-2",
                    config =
                        NetworkConfig(
                            instanceId = "uuid-net-2",
                            networkName = "beta",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = true,
                )
            var savedNetwork: SavedNetwork? = null
            var enabledCallCount = 0
            val gateway =
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(true)

                    override suspend fun getNetwork(id: String): SavedNetwork? = if (id == persisted.id) persisted else null

                    override suspend fun allNetworks(): List<SavedNetwork> = listOf(persisted)

                    override suspend fun saveNetwork(network: SavedNetwork) {
                        savedNetwork = network
                    }

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) {
                        enabledCallCount++
                    }

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> = Result.success(Unit)
                }
            val vm =
                EditorViewModel(
                    gateway = gateway,
                    formatter =
                        object : EditorErrorFormatter {
                            override fun formatError(error: com.easytier.android.core.validation.ValidationError) = error.toString()

                            override fun formatFieldLabel(fieldKey: String) = fieldKey

                            override fun formatFieldSummary(
                                fieldKey: String,
                                errorMessage: String,
                            ) = "$fieldKey: $errorMessage"

                            override fun startFailedFallback() = "failed"
                        },
                )

            vm.load(persisted.id)
            advanceUntilIdle()
            vm.update { it.copy(networkName = "beta-renamed") }

            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertEquals("uuid-net-2", savedId)
            assertEquals("uuid-net-2", savedNetwork?.id)
            assertEquals("beta-renamed", savedNetwork?.config?.networkName)
            assertEquals(0, enabledCallCount)
        }

    @Test
    fun saveAndEnableInProxyModeDisablesVpnSavesEditsAndStartsServiceBeforeCallback() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "uuid-net-proxy-1",
                    config =
                        NetworkConfig(
                            instanceId = "uuid-net-proxy-1",
                            networkName = "office-old",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = false,
                )
            val callOrder = mutableListOf<String>()
            var savedNetwork: SavedNetwork? = null
            var startedNetworks: List<SavedNetwork> = emptyList()
            val gateway =
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(false)

                    override suspend fun getNetwork(id: String): SavedNetwork? = if (id == persisted.id) persisted else null

                    override suspend fun allNetworks(): List<SavedNetwork> = listOf(persisted)

                    override suspend fun saveNetwork(network: SavedNetwork) {
                        callOrder += "saveNetwork"
                        savedNetwork = network
                    }

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) = Unit

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> {
                        callOrder += "startService"
                        startedNetworks = enabledNetworks
                        return Result.success(Unit)
                    }

                    override suspend fun disableVpnWithSocks5() {
                        callOrder += "disableVpnWithSocks5"
                    }
                }
            val vm =
                EditorViewModel(
                    gateway = gateway,
                    formatter =
                        object : EditorErrorFormatter {
                            override fun formatError(error: com.easytier.android.core.validation.ValidationError) = error.toString()

                            override fun formatFieldLabel(fieldKey: String) = fieldKey

                            override fun formatFieldSummary(
                                fieldKey: String,
                                errorMessage: String,
                            ) = "$fieldKey: $errorMessage"

                            override fun startFailedFallback() = "failed"
                        },
                )

            vm.load(persisted.id)
            advanceUntilIdle()
            vm.update { it.copy(networkName = "office-new", hostname = "pixel-9") }

            var savedId: String? = null
            vm.saveAndEnableInProxyMode { id ->
                callOrder += "onSaved"
                savedId = id
            }
            advanceUntilIdle()

            assertEquals(listOf("disableVpnWithSocks5", "saveNetwork", "startService", "onSaved"), callOrder)
            assertEquals("uuid-net-proxy-1", savedId)
            assertEquals("office-new", savedNetwork?.config?.networkName)
            assertEquals("pixel-9", savedNetwork?.config?.hostname)
            assertEquals(true, savedNetwork?.enabled)
            assertEquals(listOf("office-new"), startedNetworks.map { it.config.networkName })
            assertEquals(null, vm.saveError.value)
        }

    @Test
    fun saveAndEnableInProxyModeKeepsUserOnEditorAndSetsErrorWhenStartFails() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "uuid-net-proxy-2",
                    config =
                        NetworkConfig(
                            instanceId = "uuid-net-proxy-2",
                            networkName = "office-fail",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = false,
                )
            var disableVpnCalls = 0
            var savedNetwork: SavedNetwork? = null
            var onSavedCalls = 0
            val gateway =
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(false)

                    override suspend fun getNetwork(id: String): SavedNetwork? = if (id == persisted.id) persisted else null

                    override suspend fun allNetworks(): List<SavedNetwork> = listOf(persisted)

                    override suspend fun saveNetwork(network: SavedNetwork) {
                        savedNetwork = network
                    }

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) = Unit

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> =
                        Result.failure(IllegalStateException("no physical network"))

                    override suspend fun disableVpnWithSocks5() {
                        disableVpnCalls++
                    }
                }
            val vm =
                EditorViewModel(
                    gateway = gateway,
                    formatter =
                        object : EditorErrorFormatter {
                            override fun formatError(error: com.easytier.android.core.validation.ValidationError) = error.toString()

                            override fun formatFieldLabel(fieldKey: String) = fieldKey

                            override fun formatFieldSummary(
                                fieldKey: String,
                                errorMessage: String,
                            ) = "$fieldKey: $errorMessage"

                            override fun startFailedFallback() = "failed"
                        },
                )

            vm.load(persisted.id)
            advanceUntilIdle()
            vm.update { it.copy(networkName = "office-fail-edited") }

            vm.saveAndEnableInProxyMode { onSavedCalls++ }
            advanceUntilIdle()

            assertEquals(1, disableVpnCalls)
            assertEquals("office-fail-edited", savedNetwork?.config?.networkName)
            assertEquals(true, savedNetwork?.enabled)
            assertEquals(0, onSavedCalls)
            assertEquals("no physical network", vm.saveError.value)
        }

    @Test
    fun saveWithResultReportsDeferredOnlyWhenSavingRunningNetworkWithoutApply() =
        runTest(mainDispatcher) {
            val runningNet =
                SavedNetwork(
                    id = "running-net",
                    config =
                        NetworkConfig(
                            instanceId = "running-net",
                            networkName = "office",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = true,
                )
            val disabledNet =
                SavedNetwork(
                    id = "disabled-net",
                    config =
                        NetworkConfig(
                            instanceId = "disabled-net",
                            networkName = "lab",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = false,
                )
            val serviceState = MutableStateFlow(true)
            val storage = linkedMapOf(runningNet.id to runningNet, disabledNet.id to disabledNet)
            var enabledCalls = 0
            val gateway =
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = serviceState

                    override suspend fun getNetwork(id: String): SavedNetwork? = storage[id]

                    override suspend fun allNetworks(): List<SavedNetwork> = storage.values.toList()

                    override suspend fun saveNetwork(network: SavedNetwork) {
                        storage[network.id] = network
                    }

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) {
                        enabledCalls++
                    }

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> = Result.success(Unit)
                }
            val formatter =
                object : EditorErrorFormatter {
                    override fun formatError(error: com.easytier.android.core.validation.ValidationError) = error.toString()

                    override fun formatFieldLabel(fieldKey: String) = fieldKey

                    override fun formatFieldSummary(
                        fieldKey: String,
                        errorMessage: String,
                    ) = "$fieldKey: $errorMessage"

                    override fun startFailedFallback() = "failed"
                }

            val vm = EditorViewModel(gateway = gateway, formatter = formatter)
            vm.load(runningNet.id)
            advanceUntilIdle()

            // Save-only on running network -> deferredOnRunningNetwork = true, no live apply
            var result: EditorSaveResult? = null
            vm.saveWithResult(startEnabled = false) { result = it }
            advanceUntilIdle()
            assertEquals(EditorSaveResult("running-net", deferredOnRunningNetwork = true), result)
            assertEquals(0, enabledCalls)

            // Save & apply on running network -> deferredOnRunningNetwork = false, invokes live apply
            vm.saveWithResult(startEnabled = true) { result = it }
            advanceUntilIdle()
            assertEquals(EditorSaveResult("running-net", deferredOnRunningNetwork = false), result)
            assertEquals(1, enabledCalls)

            // Save-only on disabled network while service is running -> deferredOnRunningNetwork = false
            vm.load(disabledNet.id)
            advanceUntilIdle()
            vm.saveWithResult(startEnabled = false) { result = it }
            advanceUntilIdle()
            assertEquals(EditorSaveResult("disabled-net", deferredOnRunningNetwork = false), result)

            // Save-only on enabled network while service is stopped -> deferredOnRunningNetwork = false
            serviceState.value = false
            vm.load(runningNet.id)
            advanceUntilIdle()
            vm.saveWithResult(startEnabled = false) { result = it }
            advanceUntilIdle()
            assertEquals(EditorSaveResult("running-net", deferredOnRunningNetwork = false), result)
        }

    @Test
    fun selectSplitTunnelModePreservesDraftAppsAcrossOffAndGlobalDefault() =
        runTest(mainDispatcher) {
            val initialApps =
                setOf(
                    "com.app.one",
                    "com.app.two",
                    "com.app.three",
                    "com.app.four",
                    "com.app.five",
                )
            val persisted =
                SavedNetwork(
                    id = "split-net-1",
                    config = NetworkConfig(instanceId = "split-net-1", networkName = "Split Net"),
                    splitTunnelOverride = SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = initialApps),
                )
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = { id -> if (id == persisted.id) persisted else null },
                )

            vm.load(persisted.id)
            advanceUntilIdle()

            // Exclude -> Off -> Exclude restores exact 5 apps
            vm.selectSplitTunnelMode(SplitTunnelMode.Off)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Off, apps = emptySet()),
                vm.network.value?.splitTunnelOverride,
            )
            assertEquals(true, vm.hasUnsavedChanges)

            vm.selectSplitTunnelMode(SplitTunnelMode.Exclude)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = initialApps),
                vm.network.value?.splitTunnelOverride,
            )
            assertEquals(false, vm.hasUnsavedChanges)

            // Exclude -> Global default -> Include restores exact 5 apps
            vm.selectSplitTunnelMode(null)
            assertEquals(null, vm.network.value?.splitTunnelOverride)

            vm.selectSplitTunnelMode(SplitTunnelMode.Include)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = initialApps),
                vm.network.value?.splitTunnelOverride,
            )

            // Include -> Off -> Global default -> Exclude still restores exact 5 apps
            vm.selectSplitTunnelMode(SplitTunnelMode.Off)
            vm.selectSplitTunnelMode(null)
            vm.selectSplitTunnelMode(SplitTunnelMode.Exclude)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = initialApps),
                vm.network.value?.splitTunnelOverride,
            )
        }

    @Test
    fun toggleClearAndRestoreSplitTunnelAppsSynchronizeSessionCache() =
        runTest(mainDispatcher) {
            val persisted =
                SavedNetwork(
                    id = "split-net-2",
                    config = NetworkConfig(instanceId = "split-net-2", networkName = "Split Net 2"),
                )
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = { id -> if (id == persisted.id) persisted else null },
                )

            vm.load(persisted.id)
            advanceUntilIdle()

            vm.selectSplitTunnelMode(SplitTunnelMode.Exclude)
            vm.toggleSplitTunnelApp("com.alpha.app")
            vm.toggleSplitTunnelApp("com.beta.app")
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = setOf("com.alpha.app", "com.beta.app")),
                vm.network.value?.splitTunnelOverride,
            )

            // Toggling off an app updates the cache
            vm.toggleSplitTunnelApp("com.beta.app")
            vm.selectSplitTunnelMode(SplitTunnelMode.Off)
            vm.selectSplitTunnelMode(SplitTunnelMode.Include)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = setOf("com.alpha.app")),
                vm.network.value?.splitTunnelOverride,
            )

            // Clear empties both override and cache
            vm.clearSplitTunnelApps()
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = emptySet()),
                vm.network.value?.splitTunnelOverride,
            )
            vm.selectSplitTunnelMode(SplitTunnelMode.Off)
            vm.selectSplitTunnelMode(SplitTunnelMode.Include)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = emptySet()),
                vm.network.value?.splitTunnelOverride,
            )

            // Undo restores both override and cache
            vm.restoreSplitTunnelApps(setOf("com.alpha.app"))
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Include, apps = setOf("com.alpha.app")),
                vm.network.value?.splitTunnelOverride,
            )
            vm.selectSplitTunnelMode(null)
            vm.selectSplitTunnelMode(SplitTunnelMode.Exclude)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = setOf("com.alpha.app")),
                vm.network.value?.splitTunnelOverride,
            )

            // Manually untoggling the last app clears the cache as well
            vm.toggleSplitTunnelApp("com.alpha.app")
            vm.selectSplitTunnelMode(SplitTunnelMode.Off)
            vm.selectSplitTunnelMode(SplitTunnelMode.Exclude)
            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = emptySet()),
                vm.network.value?.splitTunnelOverride,
            )
        }

    @Test
    fun loadDifferentNetworkResetsSplitTunnelDraftCache() =
        runTest(mainDispatcher) {
            val first =
                SavedNetwork(
                    id = "split-a",
                    config = NetworkConfig(instanceId = "split-a", networkName = "alpha"),
                    splitTunnelOverride = SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = setOf("com.only.first")),
                )
            val second =
                SavedNetwork(
                    id = "split-b",
                    config = NetworkConfig(instanceId = "split-b", networkName = "beta"),
                )
            val storage = mapOf(first.id to first, second.id to second)
            val vm =
                EditorViewModel(
                    container = null,
                    loadNetwork = { id -> storage[id] },
                )

            vm.load(first.id)
            advanceUntilIdle()
            vm.selectSplitTunnelMode(SplitTunnelMode.Off)

            vm.load(second.id)
            advanceUntilIdle()
            vm.selectSplitTunnelMode(SplitTunnelMode.Exclude)

            assertEquals(
                SplitTunnelOverride(mode = SplitTunnelMode.Exclude, apps = emptySet()),
                vm.network.value?.splitTunnelOverride,
            )
        }

    @Test
    fun nextDefaultNetworkNameFormatsLowercaseHexAndPreservesLeadingZeros() {
        val fixedRandom =
            FixedBytesSecureRandom(
                listOf(byteArrayOf(0x00, 0x0a, 0x5f, 0xff.toByte())),
            )

        val generated = nextDefaultNetworkName(existingNames = emptyList(), random = fixedRandom)

        assertEquals("mesh-000a5fff", generated)
        assertEquals(1, fixedRandom.calls)
    }

    @Test
    fun nextDefaultNetworkNameRetriesCaseInsensitiveCollisions() {
        val fixedRandom =
            FixedBytesSecureRandom(
                listOf(
                    byteArrayOf(0x00, 0x0a, 0x5f, 0xff.toByte()),
                    byteArrayOf(0xde.toByte(), 0xad.toByte(), 0xbe.toByte(), 0xef.toByte()),
                    byteArrayOf(0x01, 0x23, 0x45, 0x67),
                ),
            )

        val generated =
            nextDefaultNetworkName(
                existingNames = listOf("  MESH-000A5FFF  ", "mesh-deadbeef"),
                random = fixedRandom,
            )

        assertEquals("mesh-01234567", generated)
        assertEquals(3, fixedRandom.calls)
    }

    private class FixedBytesSecureRandom(
        private val sequence: List<ByteArray>,
    ) : SecureRandom() {
        var calls: Int = 0
            private set

        override fun nextBytes(bytes: ByteArray) {
            val source = sequence[calls]
            calls++
            source.copyInto(bytes)
        }
    }
}
