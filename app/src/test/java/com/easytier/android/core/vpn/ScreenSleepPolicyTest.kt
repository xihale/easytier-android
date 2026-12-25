package com.easytier.android.core.vpn

import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ScreenSleepPolicyTest {
    @Test
    fun scheduleMatchesOvernightAndDaytimeWindows() {
        // 23:00 -> 07:00
        assertTrue(isInSleepSchedule(23 * 60, 23 * 60, 7 * 60))
        assertTrue(isInSleepSchedule(2 * 60 + 30, 23 * 60, 7 * 60))
        assertFalse(isInSleepSchedule(7 * 60, 23 * 60, 7 * 60))
        assertFalse(isInSleepSchedule(12 * 60, 23 * 60, 7 * 60))

        // 12:30 -> 14:00
        assertTrue(isInSleepSchedule(12 * 60 + 30, 12 * 60 + 30, 14 * 60))
        assertTrue(isInSleepSchedule(13 * 60 + 59, 12 * 60 + 30, 14 * 60))
        assertFalse(isInSleepSchedule(14 * 60, 12 * 60 + 30, 14 * 60))
        assertFalse(isInSleepSchedule(12 * 60, 12 * 60 + 30, 14 * 60))

        // Empty window
        assertFalse(isInSleepSchedule(0, 8 * 60, 8 * 60))
    }

    @Test
    fun formatsMinutesOfDay() {
        assertEquals("00:00", formatMinutesOfDay(0))
        assertEquals("07:05", formatMinutesOfDay(7 * 60 + 5))
        assertEquals("23:30", formatMinutesOfDay(23 * 60 + 30))
    }

    @Test
    fun calculatesNextScheduleBoundary() {
        val utc = TimeZone.getTimeZone("UTC")
        assertNull(millisUntilNextScheduleBoundary(0L, 60, 60, utc))

        val cal =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.DECEMBER, 19, 22, 30, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val delta =
            millisUntilNextScheduleBoundary(
                nowMillis = cal.timeInMillis,
                startMinutes = 23 * 60,
                endMinutes = 7 * 60,
                zone = utc,
            )
        assertEquals(30 * 60_000L, delta)
    }

    @Test
    fun computeSleepDecisionAppliesIdleRuleOnlyWhenScreenOffAndInsideWindow() {
        // Screen on inside active window -> stays Awake
        assertEquals(
            SleepDecision.Awake,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = true,
                keepAwakeWhileCharging = true,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 999_999L,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 23 * 60 + 15,
            ),
        )

        // Screen off inside active window (23:15 in 23:00-07:00), recently active -> waits remaining duration
        assertEquals(
            SleepDecision.SleepAfter(10 * 60_000L - 1_000L),
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = true,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 2_000L,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 23 * 60 + 15,
            ),
        )

        // Screen off inside active window, idle elapsed -> SleepNow
        assertEquals(
            SleepDecision.SleepNow,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = true,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 1_000L + 10 * 60_000L,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 23 * 60 + 15,
            ),
        )

        // Outside active window (12:00) -> Awake
        assertEquals(
            SleepDecision.Awake,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = true,
                isCharging = false,
                idleSleepMinutes = 1,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 999_999L,
                sleepScheduleEnabled = true,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Charging overrides when keepAwakeWhileCharging is true
        assertEquals(
            SleepDecision.Awake,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = true,
                isCharging = true,
                idleSleepMinutes = 1,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 999_999L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Wireless debugging ignored by default when keepAwakeOnWirelessDebugging is omitted
        assertEquals(
            SleepDecision.SleepNow,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = true,
                isCharging = false,
                isWirelessDebugging = true,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 1_000L + 10 * 60_000L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Wireless debugging overrides when keepAwakeOnWirelessDebugging is true
        assertEquals(
            SleepDecision.Awake,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = false,
                isCharging = false,
                keepAwakeOnWirelessDebugging = true,
                isWirelessDebugging = true,
                idleSleepMinutes = 1,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 999_999L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Wireless debugging ignored when keepAwakeOnWirelessDebugging is false
        assertEquals(
            SleepDecision.SleepNow,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = false,
                isCharging = false,
                keepAwakeOnWirelessDebugging = false,
                isWirelessDebugging = true,
                idleSleepMinutes = 1,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 999_999L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // After keep-awake connection ends at T=20min, refreshing baseline waits full 10min instead of sleeping immediately
        val disconnectedAtMs = 1_000L + 20 * 60_000L
        val refreshedBaseline = maxOf(1_000L, disconnectedAtMs)
        assertEquals(
            SleepDecision.SleepAfter(10 * 60_000L),
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = true,
                isCharging = false,
                keepAwakeOnWirelessDebugging = true,
                isWirelessDebugging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = refreshedBaseline,
                nowElapsedMs = disconnectedAtMs,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Disabled (0 min) -> Awake
        assertEquals(
            SleepDecision.Awake,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                keepAwakeWhileCharging = false,
                isCharging = false,
                idleSleepMinutes = 0,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 999_999L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )
    }

    @Test
    fun computeSleepDecisionRequiresUnlockedInteractiveStateToStayAwake() {
        // Screen on while keyguard is locked during countdown -> continues countdown (SleepAfter)
        assertEquals(
            SleepDecision.SleepAfter(10 * 60_000L - 30_000L),
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = true,
                userUnlocked = false,
                keepAwakeWhileCharging = false,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 31_000L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Screen on while keyguard is locked after idle threshold elapsed -> SleepNow
        assertEquals(
            SleepDecision.SleepNow,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = true,
                userUnlocked = false,
                keepAwakeWhileCharging = false,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 1_000L + 10 * 60_000L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Screen on and unlocked (ACTION_USER_PRESENT or no keyguard) -> Awake
        assertEquals(
            SleepDecision.Awake,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = true,
                userUnlocked = true,
                keepAwakeWhileCharging = false,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 1_000L + 10 * 60_000L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        // Screen off with stale userUnlocked=true -> still evaluates sleep (not Awake)
        assertEquals(
            SleepDecision.SleepNow,
            computeSleepDecision(
                serviceRunning = true,
                screenInteractive = false,
                userUnlocked = true,
                keepAwakeWhileCharging = false,
                isCharging = false,
                idleSleepMinutes = 10,
                lastActiveTrafficAtMs = 1_000L,
                nowElapsedMs = 1_000L + 10 * 60_000L,
                sleepScheduleEnabled = false,
                sleepScheduleStartMinutes = 23 * 60,
                sleepScheduleEndMinutes = 7 * 60,
                minuteOfDay = 12 * 60,
            ),
        )

        assertTrue(
            ScreenSleepSnapshot(
                screenInteractive = true,
                userUnlocked = true,
                isCharging = false,
                isWirelessDebugging = false,
            ).isUserEngaged,
        )
        assertFalse(
            ScreenSleepSnapshot(
                screenInteractive = true,
                userUnlocked = false,
                isCharging = false,
                isWirelessDebugging = false,
            ).isUserEngaged,
        )
        assertFalse(
            ScreenSleepSnapshot(
                screenInteractive = false,
                userUnlocked = true,
                isCharging = false,
                isWirelessDebugging = false,
            ).isUserEngaged,
        )
    }

    @Test
    fun applyPolledInfosAggregatesTrafficAndIgnoresNonRunningInstances() {
        val engine = EasyTierEngine()
        try {
            val baselineMesh =
                NetworkInstanceRunningInfo(
                    running = true,
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 1,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "1200", txBytes = "800")),
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "500", txBytes = "500")),
                                    ),
                            ),
                            PeerInfo(
                                peerId = 2,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "300", txBytes = "700")),
                                    ),
                            ),
                            // Peer without active connections must not inflate active peer count
                            PeerInfo(peerId = 3, conns = emptyList()),
                        ),
                )
            engine.registerRunningInstance("mesh", baselineMesh)
            engine.registerRunningInstance("stopped", NetworkInstanceRunningInfo(running = true))

            // 1. Initial sample establishes baseline (4_000 bytes) without marking active traffic
            engine.applyPolledInfos(
                mapOf(
                    "mesh" to baselineMesh,
                    "stopped" to NetworkInstanceRunningInfo(running = true),
                ),
                nowElapsed = 1_000L,
            )
            assertEquals(0L, engine.lastActiveTrafficAtMs.value)

            // 2. Non-running and unregistered instances with huge traffic are ignored;
            //    small delta on running instance (+500 bytes over 1s < 2048) does not trigger activity.
            val smallTick =
                baselineMesh.copy(
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 1,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "1500", txBytes = "800")),
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "700", txBytes = "500")),
                                    ),
                            ),
                            PeerInfo(
                                peerId = 2,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "300", txBytes = "700")),
                                    ),
                            ),
                            PeerInfo(peerId = 3, conns = emptyList()),
                        ),
                )
            val stoppedWithHugeTraffic =
                NetworkInstanceRunningInfo(
                    running = false,
                    errorMsg = "stopped",
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 99,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "500000", txBytes = "500000")),
                                    ),
                            ),
                        ),
                )
            val untrackedWithHugeTraffic =
                NetworkInstanceRunningInfo(
                    running = true,
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 100,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "500000", txBytes = "500000")),
                                    ),
                            ),
                        ),
                )
            engine.applyPolledInfos(
                mapOf(
                    "mesh" to smallTick,
                    "stopped" to stoppedWithHugeTraffic,
                    "untracked" to untrackedWithHugeTraffic,
                ),
                nowElapsed = 2_000L,
            )
            assertEquals(0L, engine.lastActiveTrafficAtMs.value)
            assertEquals(InstanceState.Error("stopped"), engine.topologyStates.value["stopped"])

            // 3. Burst aggregated across multiple peers & conns (+1200 + 600 + 1400 = +3200 bytes over 2s):
            //    2 active peers -> threshold = (1024 + 2 * 256) * 2 = 3072 bytes; each individual conn delta < 3072,
            //    so only full aggregation across peers & conns triggers lastActiveTrafficAtMs.
            val burstTick =
                smallTick.copy(
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 1,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "2300", txBytes = "1200")),
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "1000", txBytes = "800")),
                                    ),
                            ),
                            PeerInfo(
                                peerId = 2,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "1000", txBytes = "1400")),
                                    ),
                            ),
                            PeerInfo(peerId = 3, conns = emptyList()),
                        ),
                )
            engine.applyPolledInfos(mapOf("mesh" to burstTick), nowElapsed = 4_000L)
            assertEquals(4_000L, engine.lastActiveTrafficAtMs.value)

            // 4. Noise budget scales with active peer count (2 active peers -> 1536 B/s -> 15360 B over 10s;
            //    0 peers would be 10240 B). A +12000 B delta over 10s stays below the 2-peer noise budget.
            val controlPlaneNoiseTick =
                burstTick.copy(
                    peers =
                        listOf(
                            PeerInfo(
                                peerId = 1,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "8300", txBytes = "4200")),
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "1000", txBytes = "800")),
                                    ),
                            ),
                            PeerInfo(
                                peerId = 2,
                                conns =
                                    listOf(
                                        PeerConnInfo(stats = PeerConnStats(rxBytes = "4000", txBytes = "1400")),
                                    ),
                            ),
                            PeerInfo(peerId = 3, conns = emptyList()),
                        ),
                )
            engine.applyPolledInfos(mapOf("mesh" to controlPlaneNoiseTick), nowElapsed = 14_000L)
            assertEquals(4_000L, engine.lastActiveTrafficAtMs.value)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun isActiveTrafficBurstFiltersControlPlaneNoiseAndDetectsRealTraffic() {
        // 12-peer mesh producing ~2.8 KB/s control-plane noise over a 60s background poll -> ignored
        assertFalse(
            EasyTierEngine.isActiveTrafficBurst(
                deltaBytes = 2_800L * 60L,
                deltaMs = 60_000L,
                peerCount = 12,
            ),
        )

        // 12-peer mesh with real data burst (~6 KB/s over 60s) -> active
        assertTrue(
            EasyTierEngine.isActiveTrafficBurst(
                deltaBytes = 6_000L * 60L,
                deltaMs = 60_000L,
                peerCount = 12,
            ),
        )

        // 1-peer mesh with tiny keepalive (< 2 KB minimum) -> ignored
        assertFalse(
            EasyTierEngine.isActiveTrafficBurst(
                deltaBytes = 1_500L,
                deltaMs = 2_000L,
                peerCount = 1,
            ),
        )

        // 1-peer mesh with real burst (10 KB over 2s) -> active
        assertTrue(
            EasyTierEngine.isActiveTrafficBurst(
                deltaBytes = 10_000L,
                deltaMs = 2_000L,
                peerCount = 1,
            ),
        )
    }
}
