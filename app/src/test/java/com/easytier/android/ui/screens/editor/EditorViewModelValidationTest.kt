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
        val startedWithNetworks = mutableListOf<List<SavedNetwork>>()
        var allNetworksCalls: Int = 0
        var startServiceResult: Result<Unit> = Result.success(Unit)
        override val serviceRunning: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun getNetwork(id: String): SavedNetwork? = store[id]

        override suspend fun allNetworks(): List<SavedNetwork> {
            allNetworksCalls += 1
            return store.values.sortedBy { it.createdAt }
        }

        override suspend fun saveNetwork(network: SavedNetwork) {
            store[network.id] = network
            savedCalls.add(network)
        }

        override suspend fun onEnabledChanged(
            network: SavedNetwork,
            enabled: Boolean,
        ) = Unit

        override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> {
            startedWithNetworks.add(enabledNetworks)
            return startServiceResult
        }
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
            assertEquals(1, vm.focusRequest.value?.tabIndex)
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
            assertEquals(0, vm.focusRequest.value?.tabIndex)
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
            assertEquals(2, vm.focusRequest.value?.tabIndex)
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
            assertNull(vm.focusRequest.value)
        }

    @Test
    fun `save with startEnabled calls allNetworks once and passes createdAt-sorted enabled list to startService`() =
        runTest(testDispatcher) {
            val existingLate =
                SavedNetwork(
                    id = "net-late",
                    config =
                        NetworkConfig(
                            instanceId = "net-late",
                            networkName = "late-enabled",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = true,
                    createdAt = 300L,
                    updatedAt = 300L,
                )
            val existingDisabled =
                SavedNetwork(
                    id = "net-disabled",
                    config =
                        NetworkConfig(
                            instanceId = "net-disabled",
                            networkName = "disabled-net",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = false,
                    createdAt = 200L,
                    updatedAt = 200L,
                )
            val existingTarget =
                SavedNetwork(
                    id = "net-target",
                    config =
                        NetworkConfig(
                            instanceId = "net-target",
                            networkName = "target-net",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = false,
                    createdAt = 100L,
                    updatedAt = 100L,
                )

            val gateway = FakeEditorGateway(listOf(existingLate, existingDisabled, existingTarget))
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(existingTarget.id)
            advanceUntilIdle()
            assertEquals("load(id) should use getNetwork without calling allNetworks", 0, gateway.allNetworksCalls)

            vm.update { it.copy(networkName = "target-net-renamed") }

            var savedId: String? = null
            vm.save(startEnabled = true) { savedId = it }
            advanceUntilIdle()

            assertEquals(existingTarget.id, savedId)
            assertEquals("save(startEnabled = true) must call allNetworks exactly once", 1, gateway.allNetworksCalls)
            assertEquals(1, gateway.startedWithNetworks.size)
            val started = gateway.startedWithNetworks.single()
            assertEquals(listOf("net-target", "net-late"), started.map { it.id })
            assertTrue(started.all { it.enabled })
            assertEquals("target-net-renamed", started.first().config.networkName)
        }

    @Test
    fun `save new network with startEnabled calls allNetworks once and surfaces startService failure`() =
        runTest(testDispatcher) {
            val existingEnabled =
                SavedNetwork(
                    id = "net-1",
                    config =
                        NetworkConfig(
                            instanceId = "net-1",
                            networkName = "existing-enabled",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = true,
                    createdAt = 10L,
                    updatedAt = 10L,
                )
            val gateway = FakeEditorGateway(listOf(existingEnabled))
            gateway.startServiceResult = Result.failure(IllegalStateException("vpn busy"))

            val newDraft =
                SavedNetwork(
                    id = "net-new",
                    config =
                        NetworkConfig(
                            instanceId = "net-new",
                            networkName = "brand-new",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                        ),
                    enabled = false,
                    createdAt = 20L,
                    updatedAt = 20L,
                )
            val vm = EditorViewModel(gateway, TestErrorFormatter, createNewNetwork = { newDraft })
            vm.load(null)
            advanceUntilIdle()
            assertEquals(0, gateway.allNetworksCalls)

            var onSavedCalled = false
            vm.save(startEnabled = true) { onSavedCalled = true }
            advanceUntilIdle()

            assertEquals(1, gateway.allNetworksCalls)
            assertEquals(1, gateway.savedCalls.size)
            assertEquals(listOf("net-1", "net-new"), gateway.startedWithNetworks.single().map { it.id })
            assertFalse("onSaved must not fire when startService fails", onSavedCalled)
            assertEquals("vpn busy", vm.saveError.value)
        }

    @Test
    fun `validateForSave rejects standalone with dhcp enabled and preserves dhcp toggle when switching modes`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            // Switching to Standalone preserves dhcp = true
            vm.update { it.copy(networkingMethod = com.easytier.android.data.model.NetworkingMethod.Standalone) }
            assertTrue(
                vm.network.value!!
                    .config.dhcp,
            )

            assertFalse(vm.validateForSave())
            assertEquals(0, vm.focusRequest.value?.tabIndex)
            assertTrue(
                vm.saveError.value
                    .orEmpty()
                    .contains(ConfigValidator.DHCP),
            )
            assertNotNull(vm.fieldErrors.value[ConfigValidator.DHCP])

            // Fixing by disabling DHCP and providing static IPv4 clears error and passes validateForSave
            vm.update { it.copy(dhcp = false, virtualIpv4 = "10.126.126.1") }
            assertNull(vm.fieldErrors.value[ConfigValidator.DHCP])
            assertTrue(vm.validateForSave())
            assertNull(vm.saveError.value)
        }

    @Test
    fun `validateForSave merges rawFieldTexts errors and hasUnsavedChanges tracks raw numeric edits`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            assertFalse(vm.hasUnsavedChanges)

            // Typing invalid raw text without changing the committed model still marks draft dirty and blocks save
            vm.onRawFieldTextChange(ConfigValidator.MTU, "not-a-number")
            assertTrue(vm.hasUnsavedChanges)
            assertFalse(vm.validateForSave())
            assertEquals(1, vm.focusRequest.value?.tabIndex)
            assertTrue(
                vm.saveError.value
                    .orEmpty()
                    .contains(ConfigValidator.MTU),
            )

            // Clearing raw text restores clean state and allows validation to pass
            vm.onRawFieldTextChange(ConfigValidator.MTU, null)
            assertFalse(vm.hasUnsavedChanges)
            assertTrue(vm.validateForSave())
            assertNull(vm.saveError.value)
        }

    @Test
    fun `portForwardIds stays aligned across load add edit delete and shrink without reusing deleted IDs`() =
        runTest(testDispatcher) {
            val saved =
                SavedNetwork(
                    id = "net-pf",
                    config =
                        NetworkConfig(
                            instanceId = "net-pf",
                            networkName = "pf-net",
                            publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                            portForwards =
                                listOf(
                                    PortForwardEntry(bindPort = 8000, dstIp = "10.0.0.1", dstPort = 80),
                                    PortForwardEntry(bindPort = 8001, dstIp = "10.0.0.2", dstPort = 81),
                                ),
                        ),
                )
            val gateway = FakeEditorGateway(listOf(saved))
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(saved.id)
            advanceUntilIdle()

            val initialIds = vm.portForwardIds.value
            assertEquals(2, initialIds.size)
            assertTrue("Loaded row IDs must be strictly increasing", initialIds[0] < initialIds[1])

            // Adding a row appends a new monotonic ID while preserving existing IDs
            vm.update { c ->
                c.copy(
                    portForwards =
                        c.portForwards + PortForwardEntry(bindPort = 8002, dstIp = "10.0.0.3", dstPort = 82),
                )
            }
            val afterAddIds = vm.portForwardIds.value
            assertEquals(3, afterAddIds.size)
            assertEquals(initialIds, afterAddIds.take(2))
            assertTrue(afterAddIds[2] > afterAddIds[1])

            // Editing an existing row keeps all row IDs unchanged
            vm.update { c ->
                c.copy(
                    portForwards =
                        c.portForwards.mapIndexed { idx, pf ->
                            if (idx == 1) pf.copy(dstPort = 8081) else pf
                        },
                )
            }
            assertEquals(afterAddIds, vm.portForwardIds.value)

            // Deleting row 0 removes only its ID and preserves surviving IDs
            vm.deletePortForward(0)
            val afterDeleteIds = vm.portForwardIds.value
            assertEquals(listOf(afterAddIds[1], afterAddIds[2]), afterDeleteIds)

            // Out-of-bounds delete is a no-op
            vm.deletePortForward(99)
            assertEquals(afterDeleteIds, vm.portForwardIds.value)

            // Adding another row allocates a new monotonic ID without reusing deleted IDs
            vm.update { c ->
                c.copy(
                    portForwards =
                        c.portForwards + PortForwardEntry(bindPort = 8003, dstIp = "10.0.0.4", dstPort = 83),
                )
            }
            val afterSecondAddIds = vm.portForwardIds.value
            assertEquals(3, afterSecondAddIds.size)
            assertEquals(afterDeleteIds, afterSecondAddIds.take(2))
            assertTrue(afterSecondAddIds[2] > afterAddIds[2])

            // Shrinking via update trims trailing IDs so list lengths never diverge
            vm.update { c -> c.copy(portForwards = c.portForwards.take(1)) }
            assertEquals(listOf(afterDeleteIds[0]), vm.portForwardIds.value)

            // Loading a missing network resets portForwardIds to empty
            vm.load("missing-network")
            advanceUntilIdle()
            assertTrue(vm.portForwardIds.value.isEmpty())
        }

    @Test
    fun `save rejects invalid excludedPeerSubnets and normalizes valid entries on save`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            // Default route in excludedPeerSubnets blocks save and focuses Advanced tab (1)
            vm.update { it.copy(excludedPeerSubnets = listOf("0.0.0.0/0")) }
            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            assertTrue(gateway.savedCalls.isEmpty())
            assertEquals(1, vm.focusRequest.value?.tabIndex)
            assertTrue(ConfigValidator.EXCLUDED_PEER_SUBNETS in vm.fieldErrors.value)

            // Valid entries with host bits, duplicates, and unsorted order normalize on save
            vm.update {
                it.copy(
                    acceptPeerSubnets = false,
                    excludedPeerSubnets = listOf("192.168.1.42/24", "10.50.0.99/16", "192.168.1.1/24"),
                )
            }
            assertFalse(ConfigValidator.EXCLUDED_PEER_SUBNETS in vm.fieldErrors.value)

            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertEquals(1, gateway.savedCalls.size)
            val savedConfig = gateway.savedCalls.single().config
            assertFalse(savedConfig.acceptPeerSubnets)
            assertEquals(listOf("10.50.0.0/16", "192.168.1.0/24"), savedConfig.excludedPeerSubnets)
        }

    @Test
    fun `save rejects zero IPv4 and IPv6 exitNodes, focuses Advanced tab, and succeeds when fixed`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            vm.update { it.copy(exitNodes = listOf("0.0.0.0")) }
            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            assertTrue(gateway.savedCalls.isEmpty())
            val firstReq = vm.focusRequest.value
            assertNotNull(firstReq)
            assertEquals(1, firstReq!!.tabIndex)
            assertTrue(ConfigValidator.EXIT_NODES in vm.fieldErrors.value)

            vm.update { it.copy(exitNodes = listOf("2001:db8::1")) }
            vm.consumeFocusTarget()
            assertNull(vm.focusRequest.value)
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            val secondReq = vm.focusRequest.value
            assertNotNull(secondReq)
            assertEquals(1, secondReq!!.tabIndex)
            assertTrue(secondReq.requestId > firstReq.requestId)
            assertTrue(ConfigValidator.EXIT_NODES in vm.fieldErrors.value)

            vm.update { it.copy(exitNodes = listOf("10.126.126.1")) }
            assertFalse(ConfigValidator.EXIT_NODES in vm.fieldErrors.value)

            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNotNull(savedId)
            assertEquals(1, gateway.savedCalls.size)
            assertEquals(
                listOf("10.126.126.1"),
                gateway.savedCalls
                    .single()
                    .config.exitNodes,
            )
        }

    @Test
    fun `save rejects conflicting local and remote exit nodes and clears error once resolved`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            vm.update { it.copy(enableExitNode = true, exitNodes = listOf("10.126.126.1")) }
            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            assertTrue(gateway.savedCalls.isEmpty())
            assertEquals(0, vm.focusRequest.value?.tabIndex)
            assertTrue(ConfigValidator.ENABLE_EXIT_NODE in vm.fieldErrors.value)

            // Clearing remote exit nodes resolves the conflict immediately
            vm.update { it.copy(exitNodes = emptyList()) }
            assertFalse(ConfigValidator.ENABLE_EXIT_NODE in vm.fieldErrors.value)

            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNotNull(savedId)
            assertEquals(1, gateway.savedCalls.size)
            assertEquals(
                true,
                gateway.savedCalls
                    .single()
                    .config.enableExitNode,
            )
            assertTrue(
                gateway.savedCalls
                    .single()
                    .config.exitNodes
                    .orEmpty()
                    .isEmpty(),
            )
        }

    @Test
    fun `save emits focusRequest for lower AdvancedTab and PortForwardTab errors and clears on consume or valid save`() =
        runTest(testDispatcher) {
            val gateway = FakeEditorGateway()
            val vm = EditorViewModel(gateway, TestErrorFormatter)
            vm.load(null)
            advanceUntilIdle()

            // Lower AdvancedTab field: PROXY_CIDRS
            vm.update { it.copy(proxyCidrs = listOf("not-a-cidr")) }
            var savedId: String? = null
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            val firstReq = vm.focusRequest.value
            assertNotNull(firstReq)
            assertEquals(1, firstReq!!.tabIndex)
            assertEquals(ConfigValidator.PROXY_CIDRS, firstReq.fieldKey)

            // Repeated failed save increments requestId so UI re-triggers auto-scroll
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()
            val secondReq = vm.focusRequest.value
            assertNotNull(secondReq)
            assertTrue(secondReq!!.requestId > firstReq.requestId)

            vm.consumeFocusTarget()
            assertNull(vm.focusRequest.value)

            // Fix AdvancedTab error and introduce a lower PortForwardTab error
            vm.update {
                it.copy(
                    proxyCidrs = emptyList(),
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8080, dstIp = "10.0.0.1", dstPort = 80),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8081, dstIp = "10.0.0.2", dstPort = 0),
                        ),
                )
            }
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNull(savedId)
            assertEquals(2, vm.focusRequest.value?.tabIndex)
            assertEquals(ConfigValidator.pfDstPort(1), vm.focusRequest.value?.fieldKey)

            // Fixing the error and saving clears focus state
            vm.update { c ->
                c.copy(
                    portForwards =
                        c.portForwards.mapIndexed { idx, pf ->
                            if (idx == 1) pf.copy(dstPort = 443) else pf
                        },
                )
            }
            vm.save(startEnabled = false) { savedId = it }
            advanceUntilIdle()

            assertNotNull(savedId)
            assertNull(vm.focusRequest.value)
        }

    @Test
    fun `countErrorsByTab aggregates active fieldErrors per tab using ConfigValidator mapping`() {
        assertTrue(countErrorsByTab(emptyMap()).isEmpty())

        val errors =
            mapOf(
                ConfigValidator.VIRTUAL_IPV4 to "bad ip",
                ConfigValidator.NETWORK_LENGTH to "bad prefix",
                ConfigValidator.PROXY_CIDRS to "bad cidr",
                ConfigValidator.EXIT_NODES to "bad exit",
                ConfigValidator.RECV_BPS_LIMIT to "bad bps",
                ConfigValidator.pfDstIp(0) to "empty dst ip",
                ConfigValidator.pfDstPort(1) to "bad port",
            )
        val counts = countErrorsByTab(errors)
        assertEquals(2, counts[0])
        assertEquals(3, counts[1])
        assertEquals(2, counts[2])
    }
}
