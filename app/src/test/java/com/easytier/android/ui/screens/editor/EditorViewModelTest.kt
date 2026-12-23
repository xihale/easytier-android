package com.easytier.android.ui.screens.editor

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
