package com.easytier.android.core.vpn

import android.content.Intent
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutomationIntentHandlerTest {
    private val officeNetwork =
        SavedNetwork(
            id = "id-office",
            config = NetworkConfig(networkName = "office-mesh"),
            enabled = true,
        )
    private val homeNetwork =
        SavedNetwork(
            id = "id-home",
            config = NetworkConfig(networkName = "home-lab"),
            enabled = false,
        )

    private class Harness(
        var settings: AppSettings = AppSettings(allowAutomationIntents = true, enableVpn = true),
        var networks: List<SavedNetwork> = emptyList(),
        var serviceRunning: Boolean = false,
        var runningNetworkNames: Set<String> = emptySet(),
        var needsVpnPermission: Boolean = false,
    ) {
        val startedBatches = mutableListOf<List<SavedNetwork>>()
        var stopCount = 0
        val launchedGrantTargets = mutableListOf<String?>()
        val notifiedGrantTargets = mutableListOf<String?>()
        val savedNetworks = mutableListOf<SavedNetwork>()
        val reloadedNetworks = mutableListOf<SavedNetwork>()
        val allowLanAccessUpdates = mutableListOf<Boolean>()
        val warnings = mutableListOf<String>()

        val handler =
            AutomationIntentHandler(
                readSettings = { settings },
                readSavedNetworks = { networks },
                isServiceRunning = { serviceRunning },
                isNetworkRunning = { name -> serviceRunning && name in runningNetworkNames },
                needsVpnPermission = { needsVpnPermission },
                startServiceAndAwait = { targets ->
                    startedBatches.add(targets)
                    serviceRunning = true
                    runningNetworkNames = targets.map { it.config.networkName }.toSet()
                    Result.success(Unit)
                },
                stopServiceAndAwait = {
                    stopCount++
                    serviceRunning = false
                    runningNetworkNames = emptySet()
                },
                launchVpnGrantActivity = { target -> launchedGrantTargets.add(target) },
                postVpnGrantNotification = { target -> notifiedGrantTargets.add(target) },
                saveNetwork = { updated ->
                    savedNetworks.add(updated)
                    networks = networks.map { if (it.id == updated.id) updated else it }
                },
                reloadNetwork = { updated -> reloadedNetworks.add(updated) },
                setAllowLanAccess = { enabled ->
                    allowLanAccessUpdates.add(enabled)
                    settings = settings.copy(allowLanAccess = enabled)
                },
                warnLog = { msg -> warnings.add(msg) },
            )
    }

    @Test
    fun `rejects intents when allowAutomationIntents is false`() =
        runTest {
            val harness =
                Harness(
                    settings = AppSettings(allowAutomationIntents = false),
                    networks = listOf(officeNetwork),
                )

            val outcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_CONNECT),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.RejectedDisabled, outcome)
            assertTrue(harness.startedBatches.isEmpty())
            assertEquals(0, harness.stopCount)
            assertTrue(harness.warnings.isNotEmpty())
        }

    @Test
    fun `connect without network extra starts all enabled saved networks`() =
        runTest {
            val harness = Harness(networks = listOf(officeNetwork, homeNetwork))

            val outcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_CONNECT),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.Connected, outcome)
            assertEquals(listOf(listOf(officeNetwork)), harness.startedBatches)
        }

    @Test
    fun `connect with valid network extra starts only that saved network even if disabled`() =
        runTest {
            val harness = Harness(networks = listOf(officeNetwork, homeNetwork))

            val outcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_CONNECT)
                            .putExtra(AutomationContract.EXTRA_NETWORK, "home-lab"),
                    fromActivity = true,
                )

            assertEquals(AutomationOutcome.Connected, outcome)
            assertEquals(listOf(listOf(homeNetwork)), harness.startedBatches)
        }

    @Test
    fun `rejects blank oversized unknown or non-string network extra without altering state`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val badIntents =
                listOf(
                    Intent(AutomationContract.ACTION_CONNECT).putExtra(AutomationContract.EXTRA_NETWORK, ""),
                    Intent(AutomationContract.ACTION_CONNECT).putExtra(AutomationContract.EXTRA_NETWORK, "   "),
                    Intent(AutomationContract.ACTION_CONNECT).putExtra(
                        AutomationContract.EXTRA_NETWORK,
                        "a".repeat(AutomationContract.MAX_NETWORK_NAME_LENGTH + 1),
                    ),
                    Intent(AutomationContract.ACTION_CONNECT).putExtra(AutomationContract.EXTRA_NETWORK, "unknown-net"),
                    Intent(AutomationContract.ACTION_CONNECT).putExtra(AutomationContract.EXTRA_NETWORK, "office-mesh\n"),
                    Intent(AutomationContract.ACTION_DISCONNECT).putExtra(AutomationContract.EXTRA_NETWORK, 12345),
                )

            for (intent in badIntents) {
                val outcome = harness.handler.handleIntent(intent, fromActivity = false)
                assertEquals(AutomationOutcome.RejectedInvalidNetwork, outcome)
            }

            assertTrue(harness.startedBatches.isEmpty())
            assertEquals(0, harness.stopCount)
            assertEquals(badIntents.size, harness.warnings.size)
        }

    @Test
    fun `disconnect stops running service`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val outcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_DISCONNECT),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.Disconnected, outcome)
            assertEquals(1, harness.stopCount)
        }

    @Test
    fun `toggle connects when stopped and disconnects when running`() =
        runTest {
            val harness = Harness(networks = listOf(officeNetwork))

            val firstOutcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_TOGGLE),
                    fromActivity = true,
                )
            assertEquals(AutomationOutcome.Connected, firstOutcome)
            assertEquals(1, harness.startedBatches.size)

            val secondOutcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_TOGGLE),
                    fromActivity = true,
                )
            assertEquals(AutomationOutcome.Disconnected, secondOutcome)
            assertEquals(1, harness.stopCount)
        }

    @Test
    fun `missing vpn consent hands off to grant activity when launched from trampoline`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork, homeNetwork),
                    needsVpnPermission = true,
                )

            val outcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_CONNECT)
                            .putExtra(AutomationContract.EXTRA_NETWORK, "home-lab"),
                    fromActivity = true,
                )

            assertEquals(AutomationOutcome.RequestedVpnGrantActivity, outcome)
            assertEquals(listOf("home-lab"), harness.launchedGrantTargets)
            assertTrue(harness.notifiedGrantTargets.isEmpty())
            assertTrue(harness.startedBatches.isEmpty())
        }

    @Test
    fun `missing vpn consent posts notification when launched from broadcast receiver`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork),
                    needsVpnPermission = true,
                )

            val outcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_CONNECT),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.PostedVpnGrantNotification, outcome)
            assertEquals(1, harness.notifiedGrantTargets.size)
            assertNull(harness.notifiedGrantTargets.single())
            assertTrue(harness.launchedGrantTargets.isEmpty())
            assertTrue(harness.startedBatches.isEmpty())
        }

    @Test
    fun `engine only mode starts even when vpn permission is missing`() =
        runTest {
            val harness =
                Harness(
                    settings = AppSettings(allowAutomationIntents = true, enableVpn = false),
                    networks = listOf(officeNetwork),
                    needsVpnPermission = true,
                )

            val outcome =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_CONNECT),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.Connected, outcome)
            assertEquals(listOf(listOf(officeNetwork)), harness.startedBatches)
            assertTrue(harness.notifiedGrantTargets.isEmpty())
        }

    @Test
    fun `use exit node sets ipv4 persists and reloads when target network is running`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork, homeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val outcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_NETWORK, "office-mesh")
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, " 10.126.126.1 "),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.UpdatedExitNode, outcome)
            assertEquals(1, harness.savedNetworks.size)
            assertEquals(
                listOf("10.126.126.1"),
                harness.savedNetworks
                    .single()
                    .config.exitNodes,
            )
            assertEquals(1, harness.reloadedNetworks.size)
            assertEquals(
                "office-mesh",
                harness.reloadedNetworks
                    .single()
                    .config.networkName,
            )
            assertTrue(harness.allowLanAccessUpdates.isEmpty())
            assertTrue(harness.startedBatches.isEmpty())
        }

    @Test
    fun `use exit node persists without starting vpn when target network is stopped`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork, homeNetwork),
                    serviceRunning = false,
                )

            val outcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_NETWORK, "home-lab")
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.2"),
                    fromActivity = true,
                )

            assertEquals(AutomationOutcome.UpdatedExitNode, outcome)
            assertEquals(1, harness.savedNetworks.size)
            assertEquals(
                "home-lab",
                harness.savedNetworks
                    .single()
                    .config.networkName,
            )
            assertEquals(
                listOf("10.126.126.2"),
                harness.savedNetworks
                    .single()
                    .config.exitNodes,
            )
            assertTrue(harness.reloadedNetworks.isEmpty())
            assertTrue(harness.startedBatches.isEmpty())
        }

    @Test
    fun `use exit node clears exit nodes when extra is absent or empty`() =
        runTest {
            val officeWithExit =
                officeNetwork.copy(
                    config = officeNetwork.config.copy(exitNodes = listOf("10.126.126.1")),
                )
            val harness =
                Harness(
                    networks = listOf(officeWithExit),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val clearAbsent =
                harness.handler.handleIntent(
                    intent = Intent(AutomationContract.ACTION_USE_EXIT_NODE),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.ClearedExitNode, clearAbsent)
            assertEquals(1, harness.savedNetworks.size)
            assertNull(
                harness.savedNetworks
                    .single()
                    .config.exitNodes,
            )
            assertEquals(1, harness.reloadedNetworks.size)

            harness.networks = listOf(officeWithExit)
            val clearEmpty =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "   "),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.ClearedExitNode, clearEmpty)
            assertEquals(2, harness.savedNetworks.size)
            assertNull(
                harness.savedNetworks
                    .last()
                    .config.exitNodes,
            )
            assertEquals(2, harness.reloadedNetworks.size)
        }

    @Test
    fun `use exit node updates allowLanAccess when extra is provided`() =
        runTest {
            val harness =
                Harness(
                    settings = AppSettings(allowAutomationIntents = true, allowLanAccess = false),
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val enableOutcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, true),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.UpdatedExitNode, enableOutcome)
            assertEquals(listOf(true), harness.allowLanAccessUpdates)
            assertTrue(harness.settings.allowLanAccess)

            val disableOutcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, false),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.ClearedExitNode, disableOutcome)
            assertEquals(listOf(true, false), harness.allowLanAccessUpdates)
            assertEquals(false, harness.settings.allowLanAccess)
        }

    @Test
    fun `use exit node rejects invalid ipv4 or non-string exit node extra without altering state`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val badIntents =
                listOf(
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "0.0.0.0")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, true),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "not-an-ip"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.0.0.1/24"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.0.0.1\n"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, 12345),
                )

            for (intent in badIntents) {
                val outcome = harness.handler.handleIntent(intent, fromActivity = false)
                assertEquals(AutomationOutcome.RejectedInvalidExitNode, outcome)
            }

            assertTrue(harness.savedNetworks.isEmpty())
            assertTrue(harness.reloadedNetworks.isEmpty())
            assertTrue(harness.allowLanAccessUpdates.isEmpty())
            assertEquals(badIntents.size, harness.warnings.size)
        }

    @Test
    fun `use exit node accepts trimmed case-insensitive boolean strings for allowLanAccess`() =
        runTest {
            val harness =
                Harness(
                    settings = AppSettings(allowAutomationIntents = true, allowLanAccess = false),
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val trueOutcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "true"),
                    fromActivity = false,
                )
            assertEquals(AutomationOutcome.UpdatedExitNode, trueOutcome)
            assertTrue(harness.settings.allowLanAccess)

            val falseUpperOutcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "FALSE"),
                    fromActivity = false,
                )
            assertEquals(AutomationOutcome.ClearedExitNode, falseUpperOutcome)
            assertEquals(false, harness.settings.allowLanAccess)

            val trimmedTrueOutcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.2")
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, " true "),
                    fromActivity = false,
                )
            assertEquals(AutomationOutcome.UpdatedExitNode, trimmedTrueOutcome)
            assertTrue(harness.settings.allowLanAccess)
            assertEquals(listOf(true, false, true), harness.allowLanAccessUpdates)
        }

    @Test
    fun `use exit node rejects invalid allowLanAccess extra without altering state`() =
        runTest {
            val harness =
                Harness(
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val badIntents =
                listOf(
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "yes"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "1"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, ""),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "   "),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "true\n"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, "false\t"),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, 1),
                    Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                        .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                        .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, null as String?),
                )

            for (intent in badIntents) {
                val outcome = harness.handler.handleIntent(intent, fromActivity = false)
                assertEquals(AutomationOutcome.RejectedInvalidAllowLanAccess, outcome)
            }

            assertTrue(harness.savedNetworks.isEmpty())
            assertTrue(harness.reloadedNetworks.isEmpty())
            assertTrue(harness.allowLanAccessUpdates.isEmpty())
            assertEquals(badIntents.size, harness.warnings.size)
        }

    @Test
    fun `use exit node rejects manual route networks without altering state`() =
        runTest {
            val manualRouteNetwork =
                officeNetwork.copy(
                    config =
                        officeNetwork.config.copy(
                            enableManualRoutes = true,
                            routes = listOf("10.0.0.0/8"),
                        ),
                )
            val harness =
                Harness(
                    networks = listOf(manualRouteNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val outcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, true),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.RejectedManualRoutes, outcome)
            assertTrue(harness.savedNetworks.isEmpty())
            assertTrue(harness.reloadedNetworks.isEmpty())
            assertTrue(harness.allowLanAccessUpdates.isEmpty())
            assertTrue(harness.warnings.isNotEmpty())
        }

    @Test
    fun `use exit node rejects ambiguous target when network extra is omitted`() =
        runTest {
            val secondEnabled = homeNetwork.copy(enabled = true)
            val runningHarness =
                Harness(
                    networks = listOf(officeNetwork, secondEnabled),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh", "home-lab"),
                )

            val runningOutcome =
                runningHarness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1"),
                    fromActivity = false,
                )
            assertEquals(AutomationOutcome.RejectedAmbiguousNetwork, runningOutcome)
            assertTrue(runningHarness.savedNetworks.isEmpty())
            assertTrue(runningHarness.reloadedNetworks.isEmpty())

            val stoppedHarness =
                Harness(
                    networks = listOf(officeNetwork, secondEnabled),
                    serviceRunning = false,
                )
            val stoppedOutcome =
                stoppedHarness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1"),
                    fromActivity = false,
                )
            assertEquals(AutomationOutcome.RejectedAmbiguousNetwork, stoppedOutcome)
            assertTrue(stoppedHarness.savedNetworks.isEmpty())
            assertTrue(stoppedHarness.reloadedNetworks.isEmpty())
        }

    @Test
    fun `use exit node respects allowAutomationIntents setting`() =
        runTest {
            val harness =
                Harness(
                    settings = AppSettings(allowAutomationIntents = false),
                    networks = listOf(officeNetwork),
                    serviceRunning = true,
                    runningNetworkNames = setOf("office-mesh"),
                )

            val outcome =
                harness.handler.handleIntent(
                    intent =
                        Intent(AutomationContract.ACTION_USE_EXIT_NODE)
                            .putExtra(AutomationContract.EXTRA_EXIT_NODE, "10.126.126.1")
                            .putExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS, true),
                    fromActivity = false,
                )

            assertEquals(AutomationOutcome.RejectedDisabled, outcome)
            assertTrue(harness.savedNetworks.isEmpty())
            assertTrue(harness.reloadedNetworks.isEmpty())
            assertTrue(harness.allowLanAccessUpdates.isEmpty())
        }
}
