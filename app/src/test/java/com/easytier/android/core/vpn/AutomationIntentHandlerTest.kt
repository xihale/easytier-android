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
}
