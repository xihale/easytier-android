package com.easytier.android.ui.screens.editor

import com.easytier.android.core.validation.ConfigValidator
import com.easytier.android.core.validation.ValidationError
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.PortForwardEntry
import com.easytier.android.data.model.SavedNetwork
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelValidationTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeEditorGateway(
        initialNetworks: List<SavedNetwork> = emptyList(),
    ) : EditorGateway {
        private val store =
            LinkedHashMap<String, SavedNetwork>().apply {
                initialNetworks.forEach { put(it.id, it) }
            }
        val savedCalls = mutableListOf<SavedNetwork>()
        override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun getNetwork(id: String): SavedNetwork? = store[id]

        override suspend fun allNetworks(): List<SavedNetwork> = store.values.toList()

        override suspend fun saveNetwork(network: SavedNetwork) {
            store[network.id] = network
            savedCalls.add(network)
        }

        override suspend fun onEnabledChanged(
            network: SavedNetwork,
            enabled: Boolean,
        ) = Unit

        override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> = Result.success(Unit)
    }

    private object TestErrorFormatter : EditorErrorFormatter {
        override fun formatError(error: ValidationError): String = error.toString()

        override fun formatFieldLabel(fieldKey: String): String = fieldKey

        override fun formatFieldSummary(
            fieldKey: String,
            errorMessage: String,
        ): String = "Fix $fieldKey: $errorMessage"

        override fun startFailedFallback(): String = "start_failed"
    }

    @Test
    fun `save rejects when live numeric field error is active and focuses its tab`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            vm.onRawFieldTextChange(ConfigValidator.MTU, "9999")
            vm.onFieldErrorChange(ConfigValidator.MTU, "Must be between 400 - 1380")

            var savedCallbackCalled = false
            vm.save(startEnabled = false) { savedCallbackCalled = true }
            advanceUntilIdle()

            assertFalse("save() must not call onSaved when MTU has a live error", savedCallbackCalled)
            assertTrue("save() must not persist to repository", gateway.savedCalls.isEmpty())
            assertEquals(1, vm.focusTab.value)
            assertTrue(
                vm.saveError.value
                    .orEmpty()
                    .contains(ConfigValidator.MTU),
            )
            assertEquals("9999", vm.rawFieldTexts.value[ConfigValidator.MTU])
            assertEquals("Must be between 400 - 1380", vm.fieldErrors.value[ConfigValidator.MTU])
        }

    @Test
    fun `save rejects blank or malformed static virtualIpv4 and clears when dhcp toggled on`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            vm.update { it.copy(dhcp = false, virtualIpv4 = "") }
            vm.onFieldErrorChange(ConfigValidator.NETWORK_LENGTH, "Must be between 0 - 32")
            vm.onRawFieldTextChange(ConfigValidator.NETWORK_LENGTH, "99")

            var savedCallbackCalled = false
            vm.save(startEnabled = false) { savedCallbackCalled = true }
            advanceUntilIdle()

            assertFalse(savedCallbackCalled)
            assertTrue(gateway.savedCalls.isEmpty())
            assertEquals(0, vm.focusTab.value)
            assertNotNull(vm.fieldErrors.value[ConfigValidator.VIRTUAL_IPV4])
            assertNotNull(vm.fieldErrors.value[ConfigValidator.NETWORK_LENGTH])

            // Toggling DHCP on must clear stale VIRTUAL_IPV4 and NETWORK_LENGTH errors + raw texts
            vm.update { it.copy(dhcp = true) }
            assertNull(vm.fieldErrors.value[ConfigValidator.VIRTUAL_IPV4])
            assertNull(vm.fieldErrors.value[ConfigValidator.NETWORK_LENGTH])
            assertNull(vm.rawFieldTexts.value[ConfigValidator.NETWORK_LENGTH])

            vm.save(startEnabled = false) { savedCallbackCalled = true }
            advanceUntilIdle()

            assertTrue("save() should succeed after DHCP is toggled on", savedCallbackCalled)
            assertEquals(1, gateway.savedCalls.size)
        }

    @Test
    fun `save rejects incomplete PortForwardEntry and deleting row clears and shifts errors`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            vm.update {
                it.copy(
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 0, dstIp = "", dstPort = 0),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8080, dstIp = "10.126.126.2", dstPort = 0),
                        ),
                )
            }
            vm.onRawFieldTextChange(ConfigValidator.pfDstPort(1), "abc")
            vm.onFieldErrorChange(ConfigValidator.pfDstPort(1), "Enter a number")

            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            assertTrue(gateway.savedCalls.isEmpty())
            assertEquals(2, vm.focusTab.value)
            assertNotNull(vm.fieldErrors.value[ConfigValidator.pfBindPort(0)])
            assertNotNull(vm.fieldErrors.value[ConfigValidator.pfDstIp(0)])
            assertNotNull(vm.fieldErrors.value[ConfigValidator.pfDstPort(0)])
            assertEquals("Enter a number", vm.fieldErrors.value[ConfigValidator.pfDstPort(1)])

            // Deleting row 0 removes pf.0.* errors and shifts pf.1.dst_port -> pf.0.dst_port
            vm.deletePortForward(0)
            assertNull(vm.fieldErrors.value[ConfigValidator.pfBindPort(0)])
            assertNull(vm.fieldErrors.value[ConfigValidator.pfDstIp(0)])
            assertEquals("Enter a number", vm.fieldErrors.value[ConfigValidator.pfDstPort(0)])
            assertEquals("abc", vm.rawFieldTexts.value[ConfigValidator.pfDstPort(0)])
            assertNull(vm.fieldErrors.value[ConfigValidator.pfDstPort(1)])

            // Fixing remaining row allows save to succeed
            vm.onFieldErrorChange(ConfigValidator.pfDstPort(0), null)
            vm.update { c ->
                c.copy(portForwards = listOf(c.portForwards[0].copy(dstPort = 80)))
            }
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNotNull(savedId)
            assertEquals(1, gateway.savedCalls.size)
            assertTrue(vm.fieldErrors.value.isEmpty())
        }

    @Test
    fun `valid config with empty optional mtu and recv bps limit saves cleanly`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            vm.update { it.copy(networkName = "clean-net", mtu = null, instanceRecvBpsLimit = null) }

            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNotNull(savedId)
            assertEquals(1, gateway.savedCalls.size)
            assertEquals(
                "clean-net",
                gateway.savedCalls
                    .first()
                    .config.networkName,
            )
            assertNull(vm.saveError.value)
            assertNull(vm.focusTab.value)
        }
}
