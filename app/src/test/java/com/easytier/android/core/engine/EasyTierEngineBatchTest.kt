package com.easytier.android.core.engine

import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class EasyTierEngineBatchTest {
    private class FakeNativeBridge(
        private val failingTomlSubstring: String? = null,
    ) : NativeEngineBridge {
        val runCalls = AtomicInteger(0)
        val retainCalls = AtomicInteger(0)
        val retainedSnapshots = CopyOnWriteArrayList<List<String>?>()
        val lastErrorMessage = "simulated start failure"

        override fun runNetworkInstance(config: String): Int {
            runCalls.incrementAndGet()
            return if (failingTomlSubstring != null && config.contains("instance_name = \"$failingTomlSubstring\"")) {
                -1
            } else {
                0
            }
        }

        override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
            retainCalls.incrementAndGet()
            retainedSnapshots.add(instanceNames?.toList())
            return 0
        }

        override fun collectNetworkInfos(maxLength: Int): String? = null

        override fun getLastError(): String = lastErrorMessage
    }

    private fun savedNetwork(name: String) =
        SavedNetwork(
            id = name,
            config = NetworkConfig(networkName = name),
            enabled = true,
        )

    @Test
    fun `startBatch syncs core once, runs all instances, and wakes poll once`() =
        runBlocking {
            val bridge = FakeNativeBridge()
            val pollWakes = AtomicInteger(0)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { 1_000L },
                )
            try {
                val entries = (1..4).map { i -> savedNetwork("net-$i") to "instance_name = \"net-$i\"" }
                val results = engine.startBatch(entries)

                assertEquals(4, results.size)
                assertTrue(results.values.all { it.isSuccess })
                assertEquals(1, bridge.retainCalls.get())
                assertEquals(4, bridge.runCalls.get())
                assertEquals(1, pollWakes.get())
                (1..4).forEach { i ->
                    assertTrue(engine.states.value["net-$i"] is InstanceState.Running)
                }
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `stopMany stops multiple instances in one retainNetworkInstance call`() =
        runBlocking {
            val bridge = FakeNativeBridge()
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { 1_000L },
                )
            try {
                val entries = (1..4).map { i -> savedNetwork("net-$i") to "instance_name = \"net-$i\"" }
                engine.startBatch(entries)
                bridge.retainCalls.set(0)
                bridge.retainedSnapshots.clear()

                engine.stopMany(listOf("net-1", "net-2"))

                assertEquals(1, bridge.retainCalls.get())
                assertEquals(setOf("net-3", "net-4"), bridge.retainedSnapshots.single()?.toSet())
                assertTrue(engine.states.value["net-1"] is InstanceState.Stopped)
                assertTrue(engine.states.value["net-2"] is InstanceState.Stopped)
                assertTrue(engine.states.value["net-3"] is InstanceState.Running)
                assertTrue(engine.states.value["net-4"] is InstanceState.Running)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `startBatch preserves partial failure and re-syncs orphans on subsequent retry`() =
        runBlocking {
            val bridge = FakeNativeBridge(failingTomlSubstring = "net-2")
            val pollWakes = AtomicInteger(0)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { 1_000L },
                )
            try {
                val entries = (1..4).map { i -> savedNetwork("net-$i") to "instance_name = \"net-$i\"" }
                val results = engine.startBatch(entries)

                assertTrue(results.getValue("net-1").isSuccess)
                assertTrue(results.getValue("net-2").isFailure)
                assertTrue(results.getValue("net-3").isSuccess)
                assertTrue(results.getValue("net-4").isSuccess)
                assertTrue(engine.states.value["net-2"] is InstanceState.Error)
                assertEquals(1, pollWakes.get())
                assertEquals(1, bridge.retainCalls.get())

                // Because net-2 failed, coreSynced was cleared; retrying must sync orphans once.
                engine.start(savedNetwork("net-2"), "instance_name = \"net-2-fixed\"")
                assertEquals(2, bridge.retainCalls.get())
                assertTrue(engine.states.value["net-2"] is InstanceState.Running)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `stopAll skips native teardown when shouldProceed returns false`() =
        runBlocking {
            val bridge = FakeNativeBridge()
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { 1_000L },
                )
            try {
                engine.start(savedNetwork("net-1"), "instance_name = \"net-1\"")
                bridge.retainCalls.set(0)

                engine.stopAll(shouldProceed = { false })

                assertEquals(0, bridge.retainCalls.get())
                assertTrue(engine.states.value["net-1"] is InstanceState.Running)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `failInstance skips native teardown and preserves Running state when shouldProceed returns false`() =
        runBlocking {
            val bridge = FakeNativeBridge()
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { 1_000L },
                )
            try {
                engine.start(savedNetwork("net-1"), "instance_name = \"net-1\"")
                bridge.retainCalls.set(0)

                engine.failInstance("net-1", "stale timeout", shouldProceed = { false })

                assertEquals(0, bridge.retainCalls.get())
                assertTrue(engine.states.value["net-1"] is InstanceState.Running)

                engine.failInstance("net-1", "real timeout")

                assertEquals(1, bridge.retainCalls.get())
                val finalState = engine.states.value["net-1"]
                assertTrue(finalState is InstanceState.Error)
                assertEquals("real timeout", (finalState as InstanceState.Error).message)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `keys states and native retain set by SavedNetwork id and logs human-readable networkName`() =
        runBlocking {
            val netId = "550e8400-e29b-41d4-a716-446655440010"
            val bridge = FakeNativeBridge()
            val logStore = DiagnosticLogStore()
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { 1_000L },
                    diagnosticLogStore = logStore,
                )
            try {
                val net =
                    SavedNetwork(
                        id = netId,
                        config = NetworkConfig(networkName = "Alpha Mesh"),
                        enabled = true,
                    )
                val result = engine.start(net, "instance_name = \"$netId\"")
                assertTrue(result.isSuccess)
                assertTrue(engine.states.value[netId] is InstanceState.Running)
                assertNull(engine.states.value["Alpha Mesh"])

                engine.updateDisplayName(netId, "Alpha Renamed")
                engine.stop(netId)

                assertTrue(engine.states.value[netId] is InstanceState.Stopped)
                assertNull(bridge.retainedSnapshots.last())

                val messages = logStore.entries.value.map { it.message }
                assertTrue("Expected initial display name in logs: $messages", messages.any { it.contains("Alpha Mesh") })
                assertTrue("Expected updated display name in logs: $messages", messages.any { it.contains("Alpha Renamed") })
                assertFalse("Logs must not leak raw UUID $netId: $messages", messages.any { it.contains(netId) })
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `start with resetIdleClock false preserves positive lastActiveTrafficAtMs and initializes when non-positive`() =
        runBlocking {
            val bridge = FakeNativeBridge()
            var nowMs = 5_000L
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { nowMs },
                )
            try {
                // Initially 0L: starting with resetIdleClock = false must initialize it so idle sleep is not stuck.
                assertEquals(0L, engine.lastActiveTrafficAtMs.value)
                engine.start(
                    network = savedNetwork("net-1"),
                    toml = "instance_name = \"net-1\"",
                    resetIdleClock = false,
                    enableFastBootstrap = false,
                )
                assertEquals(5_000L, engine.lastActiveTrafficAtMs.value)

                // Subsequent background recovery restart later must preserve the existing positive timestamp.
                nowMs = 315_000L
                engine.stop("net-1")
                engine.start(
                    network = savedNetwork("net-1"),
                    toml = "instance_name = \"net-1\"",
                    resetIdleClock = false,
                    enableFastBootstrap = false,
                )
                assertEquals(5_000L, engine.lastActiveTrafficAtMs.value)

                // Negative timestamp is also initialized when <= 0L.
                engine.markTrafficActiveNow(-10L)
                assertEquals(-10L, engine.lastActiveTrafficAtMs.value)
                nowMs = 400_000L
                engine.stop("net-1")
                engine.start(
                    network = savedNetwork("net-1"),
                    toml = "instance_name = \"net-1\"",
                    resetIdleClock = false,
                    enableFastBootstrap = false,
                )
                assertEquals(400_000L, engine.lastActiveTrafficAtMs.value)

                // Default resetIdleClock = true still refreshes lastActiveTrafficAtMs.
                nowMs = 500_000L
                engine.stop("net-1")
                engine.start(
                    network = savedNetwork("net-1"),
                    toml = "instance_name = \"net-1\"",
                )
                assertEquals(500_000L, engine.lastActiveTrafficAtMs.value)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `restart emits no Stopped state, retains running snapshot, and refreshes on next poll`() =
        runBlocking {
            val bridge = FakeNativeBridge()
            val pollWakes = AtomicInteger(0)
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    onPollWake = { pollWakes.incrementAndGet() },
                    clockMs = { 1_000L },
                )
            try {
                engine.setForeground(true)
                engine.setLiveTelemetryActive(true)
                val net = savedNetwork("net-1")
                assertTrue(engine.start(net, "instance_name = \"net-1\"").isSuccess)

                val initialInfo =
                    NetworkInstanceRunningInfo(
                        myNodeInfo =
                            MyNodeInfo(
                                virtualIpv4 = Ipv4Inet(address = Ipv4Addr(0x0A900002L), networkLength = 24),
                                hostname = "local-android",
                            ),
                        routes =
                            listOf(
                                Route(
                                    peerId = 2L,
                                    ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900005L), networkLength = 24),
                                    hostname = "old-exit-gw",
                                    proxyCidrs = listOf("0.0.0.0/0"),
                                ),
                            ),
                        running = true,
                    )
                engine.applyPolledInfos(mapOf("net-1" to initialInfo), nowElapsed = 2_000L)
                assertEquals(InstanceState.Running(initialInfo), engine.states.value["net-1"])

                val observedStates = CopyOnWriteArrayList<InstanceState?>()
                val observedTopology = CopyOnWriteArrayList<InstanceState?>()
                val stateJob =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        engine.states.collect { observedStates.add(it["net-1"]) }
                    }
                val topoJob =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        engine.topologyStates.collect { observedTopology.add(it["net-1"]) }
                    }

                val wakesBefore = pollWakes.get()
                val restartResult = engine.restart(net, "instance_name = \"net-1\"\nexit_nodes = [\"10.144.0.6\"]")
                assertTrue(restartResult.isSuccess)

                // Snapshot is preserved across atomic restart and neither Stopped nor Starting is emitted.
                assertEquals(InstanceState.Running(initialInfo), engine.states.value["net-1"])
                assertFalse(observedStates.any { it is InstanceState.Stopped || it is InstanceState.Starting })
                assertFalse(observedTopology.any { it is InstanceState.Stopped || it is InstanceState.Starting })
                assertTrue("Expected restart to wake polling", pollWakes.get() > wakesBefore)

                // Next poll refreshes live peer data seamlessly.
                val updatedInfo =
                    initialInfo.copy(
                        routes =
                            listOf(
                                Route(
                                    peerId = 3L,
                                    ipv4Addr = Ipv4Inet(address = Ipv4Addr(0x0A900006L), networkLength = 24),
                                    hostname = "new-exit-gw",
                                    proxyCidrs = listOf("0.0.0.0/0"),
                                ),
                            ),
                    )
                engine.applyPolledInfos(mapOf("net-1" to updatedInfo), nowElapsed = 3_000L)
                assertEquals(InstanceState.Running(updatedInfo), engine.states.value["net-1"])

                stateJob.cancel()
                topoJob.cancel()
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun `restart emits Error directly without Stopped when runNetworkInstance returns non-zero`() =
        runBlocking {
            val bridge = FakeNativeBridge(failingTomlSubstring = "net-1-bad")
            val engine =
                EasyTierEngine(
                    appContext = null,
                    nativeBridge = bridge,
                    ioDispatcher = Dispatchers.Default,
                    clockMs = { 1_000L },
                )
            try {
                val net = savedNetwork("net-1")
                assertTrue(engine.start(net, "instance_name = \"net-1\"").isSuccess)

                val observedStates = CopyOnWriteArrayList<InstanceState?>()
                val stateJob =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        engine.states.collect { observedStates.add(it["net-1"]) }
                    }

                val result = engine.restart(net, "instance_name = \"net-1-bad\"")
                assertTrue(result.isFailure)
                val finalState = engine.states.value["net-1"]
                assertTrue(finalState is InstanceState.Error)
                assertEquals(bridge.lastErrorMessage, (finalState as InstanceState.Error).message)
                assertFalse(observedStates.any { it is InstanceState.Stopped })

                stateJob.cancel()
            } finally {
                engine.shutdown()
            }
        }
}
