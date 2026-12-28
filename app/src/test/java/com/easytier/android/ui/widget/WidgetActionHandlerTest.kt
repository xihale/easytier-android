package com.easytier.android.ui.widget

import android.content.Intent
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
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
        var refreshCalls = 0

        override suspend fun getSavedNetworks(): List<SavedNetwork> = stored.values.toList()

        override suspend fun getSavedNetwork(id: String): SavedNetwork? = stored[id]

        override suspend fun saveNetwork(network: SavedNetwork) {
            saveNetworkCalls++
            stored[network.id] = network
        }

        override suspend fun isVpnEnabled(): Boolean = vpnEnabled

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
                else -> "res_$resId"
            }

        override suspend fun refreshWidgets() {
            refreshCalls++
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

            WidgetActionHandler.handleGlobalToggle(deps)

            assertEquals(1, deps.stopServiceCalls)
            assertEquals(1, deps.refreshCalls)
            assertTrue(deps.startedServices.isEmpty())
        }

    @Test
    fun globalToggleShowsToastAndLaunchesMainActivityWhenNoEnabledNetworks() =
        runBlocking {
            val deps = FakeDeps(networks = listOf(network("n1", "Home", enabled = false)))

            WidgetActionHandler.handleGlobalToggle(deps)

            assertEquals(listOf("no_network"), deps.toasts)
            assertEquals(1, deps.launchMainActivityCalls)
            assertEquals(listOf("toast:no_network", "launchMainActivity"), deps.events)
            assertTrue(deps.startedServices.isEmpty())
            assertEquals(1, deps.refreshCalls)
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

            WidgetActionHandler.handleGlobalToggle(deps)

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

            WidgetActionHandler.handleGlobalToggle(deps)

            assertEquals(listOf(listOf(n1)), deps.startedServices)
            assertEquals(1, deps.refreshCalls)
        }

    @Test
    fun perNetworkTogglePersistsEnabledWithoutStartingEngineWhenServiceStopped() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = false)),
                    isServiceActive = false,
                )

            WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 1234L)

            val saved = deps.getSavedNetwork("n1")!!
            assertTrue(saved.enabled)
            assertEquals(1234L, saved.updatedAt)
            assertTrue(deps.startedNetworks.isEmpty())
            assertTrue(deps.stoppedNetworks.isEmpty())
            assertEquals(1, deps.refreshCalls)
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

            WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 5678L)

            assertTrue(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(1, deps.startedNetworks.size)
            assertEquals("n1", deps.startedNetworks.single().id)
            assertTrue(deps.startedNetworks.single().enabled)
            assertEquals(1, deps.refreshCalls)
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

            WidgetActionHandler.handleNetworkToggle(deps, "n1", nowMs = 9999L)

            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(0, deps.saveNetworkCalls)
            assertTrue(deps.startedNetworks.isEmpty())
            assertTrue(deps.launchedTrampolineTargets.isEmpty())
            assertEquals(listOf("no_physical_network"), deps.toasts)
            assertEquals(listOf(true), deps.toastLongDurations)
            assertEquals(1, deps.refreshCalls)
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

            WidgetActionHandler.handleNetworkToggle(deps, "n2")

            assertTrue(deps.getSavedNetwork("n1")!!.enabled)
            assertTrue(deps.getSavedNetwork("n2")!!.enabled)
            assertEquals(listOf<String?>(null), deps.launchedTrampolineTargets)
            assertTrue(deps.startedNetworks.isEmpty())
            assertEquals(listOf("need_vpn_permission"), deps.toasts)
            assertEquals(1, deps.refreshCalls)
        }

    @Test
    fun perNetworkToggleStopsNetworkWhenDisabledWhileServiceActive() =
        runBlocking {
            val deps =
                FakeDeps(
                    networks = listOf(network("n1", "Home Mesh", enabled = true)),
                    isServiceActive = true,
                )

            WidgetActionHandler.handleNetworkToggle(deps, "n1")

            assertFalse(deps.getSavedNetwork("n1")!!.enabled)
            assertEquals(1, deps.stoppedNetworks.size)
            assertEquals("n1", deps.stoppedNetworks.single().id)
            assertFalse(deps.stoppedNetworks.single().enabled)
            assertEquals(1, deps.refreshCalls)
        }
}
