package com.easytier.android.ui.widget

import android.content.Intent
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetActionHandlerTest {
    private class FakeDeps(
        networks: List<SavedNetwork> = emptyList(),
        override var isServiceActive: Boolean = false,
        var vpnEnabled: Boolean = true,
        var preconditionError: String? = null,
        var needsPermission: Boolean = false,
        var startServiceResult: Result<Unit> = Result.success(Unit),
        var blockQuickControl: Boolean = false,
    ) : WidgetActionDependencies {
        private val stored = networks.associateBy { it.id }.toMutableMap()

        override var isVpnControllerInitialized: Boolean = isServiceActive
        var stopServiceCalls = 0
        val startedServices = mutableListOf<List<SavedNetwork>>()
        val startedNetworks = mutableListOf<SavedNetwork>()
        val stoppedNetworks = mutableListOf<SavedNetwork>()
        val launchedTrampolineTargets = mutableListOf<String?>()
        var launchMainActivityCalls = 0
        val toasts = mutableListOf<String>()
        val toastLongDurations = mutableListOf<Boolean>()
        val events = mutableListOf<String>()
        var saveNetworkCalls = 0

        override suspend fun getSavedNetworks(): List<SavedNetwork> = stored.values.toList()

        override suspend fun getSavedNetwork(id: String): SavedNetwork? = stored[id]

        override suspend fun saveNetwork(network: SavedNetwork) {
            saveNetworkCalls++
            stored[network.id] = network
        }

        override suspend fun isVpnEnabled(): Boolean = vpnEnabled

        override suspend fun shouldBlockQuickControl(): Boolean = blockQuickControl

        override fun checkStartPreconditions(networks: List<SavedNetwork>): String? = preconditionError

        override fun needsVpnPermission(): Intent? = if (needsPermission) Intent("android.net.VpnService.PREPARE") else null

        override fun startService(networks: List<SavedNetwork>): Result<Unit> {
            startedServices += networks
            return startServiceResult
        }

        override fun stopService() {
            stopServiceCalls++
        }

        override fun startNetwork(network: SavedNetwork) {
            startedNetworks += network
        }

        override fun stopNetwork(network: SavedNetwork) {
            stoppedNetworks += network
        }

        override fun launchVpnPermissionTrampoline(targetNetworkName: String?) {
            launchedTrampolineTargets += targetNetworkName
        }

        override fun launchMainActivity() {
            launchMainActivityCalls++
            events += "launchMainActivity"
        }

        override fun showToast(
            message: String,
            longDuration: Boolean,
        ) {
            toasts += message
            toastLongDurations += longDuration
            events += "toast:$message"
        }

        override fun getString(resId: Int): String =
            when (resId) {
                R.string.tile_no_network -> "no_network"
                R.string.tile_need_vpn_permission -> "need_vpn_permission"
                R.string.editor_err_start_failed -> "start_failed"
                R.string.security_quick_control_locked_toast -> "quick_control_locked"
                else -> "res_$resId"
            }
    }

    private fun network(
        id: String,
        name: String,
        enabled: Boolean,
    ): SavedNetwork =
        SavedNetwork(
            id = id,
            enabled = enabled,
            config = NetworkConfig(instanceId = id, networkName = name),
        )

    @Test
    fun globalToggleStopsServiceWhenActive() =
        runBlocking {
            val deps = FakeDeps(isServiceActive = true)

            val mutated = WidgetActionHandler.handleGlobalToggle(deps)

            assertTrue(mutated)
            assertEquals(1, deps.stopServiceCalls)
            assertTrue(deps.startedServices.isEmpty())
        }

    @Test
    fun globalToggleShowsToastAndLaunchesMainActivityWhenNoEnabledNetworks() =
        runBlocking {
            val deps = FakeDeps(networks = listOf(network("n1", "Home", enabled = false)))

            val mutated = WidgetActionHandler.handleGlobalToggle(deps)

            assertFalse(mutated)
            assertEquals(listOf("no_network"), deps.toasts)
            assertEquals(1, deps.launchMainActivityCalls)
            assertEquals(listOf("toast:no_network", "launchMainActivity"), deps.events)
            assertTrue(deps.startedServices.isEmpty())
        }

    @Test
    fun globalToggleReturnsFalseAndShowsToastWhenPreconditionsFail() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home", enabled = true)),
                    preconditionError = "no_physical_network",
                )

            val mutated = WidgetActionHandler.handleGlobalToggle(deps)

            assertFalse(mutated)
            assertEquals(listOf("no_physical_network"), deps.toasts)
            assertEquals(listOf(true), deps.toastLongDurations)
            assertTrue(deps.startedServices.isEmpty())
            assertTrue(deps.launchedTrampolineTargets.isEmpty())
        }

    @Test
    fun globalToggleLaunchesTrampolineWhenVpnPermissionMissing() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home", enabled = true)),
                    vpnEnabled = true,
                    needsPermission = true,
                )

            val mutated = WidgetActionHandler.handleGlobalToggle(deps)

            assertFalse(mutated)
            assertEquals(1, deps.launchedTrampolineTargets.size)
            assertNull(deps.launchedTrampolineTargets.single())
            assertEquals(listOf("need_vpn_permission"), deps.toasts)
            assertTrue(deps.startedServices.isEmpty())
        }

    @Test
    fun globalToggleStartsServiceWhenPreconditionsAndPermissionPass() =
        runBlocking {
            val n1 = network("n1", "Home", enabled = true)
            val deps = FakeDeps(networks = listOf(n1), vpnEnabled = true, needsPermission = false)

            val mutated = WidgetActionHandler.handleGlobalToggle(deps)

            assertTrue(mutated)
            assertEquals(listOf(listOf(n1)), deps.startedServices)
        }

    @Test
    fun globalToggleReturnsFalseWhenStartServiceFails() =
        runBlocking {
            val n1 = network("n1", "Home", enabled = true)
            val deps =
                FakeDeps(
                    networks = listOf(n1),
                    vpnEnabled = true,
                    needsPermission = false,
                    startServiceResult = Result.failure(IllegalStateException("boom")),
                )

            val mutated = WidgetActionHandler.handleGlobalToggle(deps)

            assertFalse(mutated)
            assertEquals(listOf(listOf(n1)), deps.startedServices)
            assertEquals(listOf("boom"), deps.toasts)
            assertEquals(listOf(true), deps.toastLongDurations)
        }

    @Test
    fun perNetworkTogglePersistsEnabledWithoutStartingEngineWhenServiceStopped() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = false,
                )

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 1234L)

            assertTrue(mutated)
            val saved = deps.getSavedNetwork("n1")!!
            assertTrue(saved.enabled)
            assertEquals(1234L, saved.updatedAt)
            assertTrue(deps.startedNetworks.isEmpty())
            assertTrue(deps.stoppedNetworks.isEmpty())
        }

    @Test
    fun perNetworkToggleStartsNetworkWhenServiceActiveAndPermitted() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = true,
                    vpnEnabled = true,
                    needsPermission = false,
                )

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 5678L)

            assertTrue(mutated)
            assertTrue(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(1, deps.startedNetworks.size)
            assertEquals("n1", deps.startedNetworks.single().id)
            assertTrue(deps.startedNetworks.single().enabled)
        }

    @Test
    fun perNetworkToggleDoesNotPersistWhenPreconditionsFailWhileServiceActive() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = true,
                    vpnEnabled = true,
                    preconditionError = "no_physical_network",
                    needsPermission = true,
                )

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 9999L)

            assertFalse(mutated)
            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(0, deps.saveNetworkCalls)
            assertTrue(deps.startedNetworks.isEmpty())
            assertTrue(deps.launchedTrampolineTargets.isEmpty())
            assertEquals(listOf("no_physical_network"), deps.toasts)
            assertEquals(listOf(true), deps.toastLongDurations)
        }

    @Test
    fun perNetworkToggleLaunchesTrampolineWithNullTargetWhenPermissionMissing() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks =
                        listOf(
                            network("n1", "Home Mesh", enabled = true),
                            network("n2", "Office Lab", enabled = false),
                        ),
                    isServiceActive = true,
                    vpnEnabled = true,
                    needsPermission = true,
                )

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "n2")

            assertTrue(mutated)
            assertTrue(deps.getSavedNetwork("n1")!!.enabled)
            assertTrue(deps.getSavedNetwork("n2")!!.enabled)
            assertEquals(listOf<String?>(null), deps.launchedTrampolineTargets)
            assertTrue(deps.startedNetworks.isEmpty())
            assertEquals(listOf("need_vpn_permission"), deps.toasts)
        }

    @Test
    fun perNetworkToggleStopsNetworkWhenDisabledWhileServiceActive() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = true)),
                    isServiceActive = true,
                )

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "n1")

            assertTrue(mutated)
            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(1, deps.stoppedNetworks.size)
            assertEquals("n1", deps.stoppedNetworks.single().id)
            assertFalse(deps.stoppedNetworks.single().enabled)
        }

    @Test
    fun perNetworkToggleReturnsFalseWhenNetworkMissing() =
        runBlocking {
            val deps = FakeDeps(networks = emptyList(), isServiceActive = false)

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "missing")

            assertFalse(mutated)
            assertEquals(0, deps.saveNetworkCalls)
            assertTrue(deps.toasts.isEmpty())
        }

    @Test
    fun toggleNetworkActionRedrawsWidgetWithoutMutatingStateWhenPreconditionsFail() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = true,
                    preconditionError = "no_physical_network",
                )
            var redrawCalls = 0
            val skipInitialArgs = mutableListOf<Boolean>()

            val mutated =
                ToggleNetworkAction.execute(
                    deps = deps,
                    networkId = "n1",
                    isUpdaterReady = { false },
                    ensureUpdaterStarted = { skipInitialArgs += it },
                    redrawWidget = { redrawCalls++ },
                )

            assertFalse(mutated)
            assertEquals(0, deps.saveNetworkCalls)
            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(1, redrawCalls)
            assertEquals(listOf(true), skipInitialArgs)
        }

    @Test
    fun toggleNetworkActionSkipsDirectRedrawWhenToggleMutatesState() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = false,
                )
            var redrawCalls = 0
            val skipInitialArgs = mutableListOf<Boolean>()

            val mutated =
                ToggleNetworkAction.execute(
                    deps = deps,
                    networkId = "n1",
                    isUpdaterReady = { false },
                    ensureUpdaterStarted = { skipInitialArgs += it },
                    redrawWidget = { redrawCalls++ },
                )

            assertTrue(mutated)
            assertEquals(1, deps.saveNetworkCalls)
            assertTrue(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(0, redrawCalls)
            assertEquals(listOf(false), skipInitialArgs)
        }

    @Test
    fun toggleNetworkActionSwallowsTransientRedrawFailureAndStillStartsUpdater() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = true,
                    preconditionError = "no_physical_network",
                )
            val skipInitialArgs = mutableListOf<Boolean>()

            val mutated =
                ToggleNetworkAction.execute(
                    deps = deps,
                    networkId = "n1",
                    isUpdaterReady = { true },
                    ensureUpdaterStarted = { skipInitialArgs += it },
                    redrawWidget = { throw IllegalStateException("transient widget error") },
                )

            assertFalse(mutated)
            assertEquals(listOf(true), skipInitialArgs)
        }

    @Test
    fun toggleNetworkActionRethrowsCancellationExceptionFromRedraw() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = true,
                    preconditionError = "no_physical_network",
                )
            var thrown: Throwable? = null

            try {
                ToggleNetworkAction.execute(
                    deps = deps,
                    networkId = "n1",
                    isUpdaterReady = { true },
                    ensureUpdaterStarted = {},
                    redrawWidget = { throw CancellationException("cancelled") },
                )
            } catch (err: CancellationException) {
                thrown = err
            }

            assertTrue(thrown is CancellationException)
        }

    @Test
    fun globalToggleBlockedByAppLockShowsToastLaunchesMainActivityAndDoesNotMutate() =
        runBlocking {
            val activeDeps =
                FakeDeps(
                    networks = listOf(network("n1", "Home", enabled = true)),
                    isServiceActive = true,
                    blockQuickControl = true,
                )

            val activeMutated = WidgetActionHandler.handleGlobalToggle(activeDeps)

            assertFalse(activeMutated)
            assertEquals(0, activeDeps.stopServiceCalls)
            assertTrue(activeDeps.startedServices.isEmpty())
            assertEquals(listOf("quick_control_locked"), activeDeps.toasts)
            assertEquals(listOf(false), activeDeps.toastLongDurations)
            assertEquals(1, activeDeps.launchMainActivityCalls)
            assertEquals(listOf("toast:quick_control_locked", "launchMainActivity"), activeDeps.events)

            val stoppedDeps =
                FakeDeps(
                    networks = listOf(network("n1", "Home", enabled = true)),
                    isServiceActive = false,
                    blockQuickControl = true,
                )

            val stoppedMutated = WidgetActionHandler.handleGlobalToggle(stoppedDeps)

            assertFalse(stoppedMutated)
            assertEquals(0, stoppedDeps.stopServiceCalls)
            assertTrue(stoppedDeps.startedServices.isEmpty())
            assertEquals(listOf("quick_control_locked"), stoppedDeps.toasts)
            assertEquals(listOf(false), stoppedDeps.toastLongDurations)
            assertEquals(1, stoppedDeps.launchMainActivityCalls)
        }

    @Test
    fun perNetworkToggleBlockedByAppLockShowsToastLaunchesMainActivityAndDoesNotMutate() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = true,
                    blockQuickControl = true,
                )

            val mutated = WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 1234L)

            assertFalse(mutated)
            assertEquals(0, deps.saveNetworkCalls)
            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertTrue(deps.startedNetworks.isEmpty())
            assertTrue(deps.stoppedNetworks.isEmpty())
            assertEquals(listOf("quick_control_locked"), deps.toasts)
            assertEquals(listOf(false), deps.toastLongDurations)
            assertEquals(1, deps.launchMainActivityCalls)
            assertEquals(listOf("toast:quick_control_locked", "launchMainActivity"), deps.events)
        }

    @Test
    fun toggleNetworkActionRedrawsWidgetWhenBlockedByAppLock() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = false,
                    blockQuickControl = true,
                )
            var redrawCalls = 0
            val skipInitialArgs = mutableListOf<Boolean>()

            val mutated =
                ToggleNetworkAction.execute(
                    deps = deps,
                    networkId = "n1",
                    isUpdaterReady = { false },
                    ensureUpdaterStarted = { skipInitialArgs += it },
                    redrawWidget = { redrawCalls++ },
                )

            assertFalse(mutated)
            assertEquals(0, deps.saveNetworkCalls)
            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(1, redrawCalls)
            assertEquals(listOf(true), skipInitialArgs)
            assertEquals(listOf("quick_control_locked"), deps.toasts)
            assertEquals(1, deps.launchMainActivityCalls)
        }
}
