package com.easytier.android.core.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundStartGateTest {
    @Test
    fun normalStartAllowsImmediateStopAfterForegroundEntered() {
        val gate = ForegroundStartGate()
        var startCalls = 0
        var stopCalls = 0

        gate.startForegroundService { startCalls++ }
        assertEquals(1, startCalls)
        assertTrue(gate.hasPendingStart())

        gate.markStartForegroundCalled()
        assertFalse(gate.hasPendingStart())
        assertFalse(gate.consumePendingStop())

        gate.stopOrDefer { stopCalls++ }
        assertEquals(1, stopCalls)
        assertFalse(gate.consumePendingStop())
    }

    @Test
    fun stopWhileStartIsPendingDefersUntilConsumed() {
        val gate = ForegroundStartGate()
        var stopCalls = 0

        gate.startForegroundService {}
        gate.stopOrDefer { stopCalls++ }

        assertEquals(0, stopCalls)
        assertTrue(gate.consumePendingStop())
        // Consuming once resets both pendingStartForeground and stopRequested
        assertFalse(gate.consumePendingStop())

        // Subsequent stop executes immediately
        gate.stopOrDefer { stopCalls++ }
        assertEquals(1, stopCalls)
    }

    @Test
    fun startFailureResetsPendingStateAndNotifiesCallback() {
        val gate = ForegroundStartGate()
        val expectedError = IllegalStateException("background start restricted")
        var capturedError: Throwable? = null
        var stopCalls = 0

        gate.startForegroundService(onFailure = { capturedError = it }) {
            throw expectedError
        }

        assertSame(expectedError, capturedError)
        assertFalse(gate.consumePendingStop())

        gate.stopOrDefer { stopCalls++ }
        assertEquals(1, stopCalls)
    }

    @Test
    fun stopWhenIdleExecutesImmediatelyAndForwardsFailure() {
        val gate = ForegroundStartGate()
        var stopCalls = 0

        gate.stopOrDefer { stopCalls++ }
        assertEquals(1, stopCalls)
        assertFalse(gate.consumePendingStop())

        val expectedError = SecurityException("stop failed")
        var capturedError: Throwable? = null
        gate.stopOrDefer(onFailure = { capturedError = it }) {
            throw expectedError
        }
        assertSame(expectedError, capturedError)
    }

    @Test
    fun clearPendingStartDropsDeferredStop() {
        val gate = ForegroundStartGate()
        var stopCalls = 0

        gate.startForegroundService {}
        gate.stopOrDefer { stopCalls++ }
        assertEquals(0, stopCalls)

        gate.clearPendingStart()
        assertFalse(gate.consumePendingStop())

        gate.stopOrDefer { stopCalls++ }
        assertEquals(1, stopCalls)
    }

    @Test
    fun restartAfterDeferredStopClearsPreviousStopRequest() {
        val gate = ForegroundStartGate()
        var stopCalls = 0

        gate.startForegroundService {}
        gate.stopOrDefer { stopCalls++ }
        assertEquals(0, stopCalls)

        gate.startForegroundService {}
        assertFalse(gate.consumePendingStop())
    }

    @Test
    fun separateGatesMaintainIndependentState() {
        val foregroundGate = ForegroundStartGate()
        val vpnGate = ForegroundStartGate()
        var vpnStops = 0

        foregroundGate.startForegroundService {}
        vpnGate.stopOrDefer { vpnStops++ }

        assertEquals(1, vpnStops)
        // Stopping vpnGate did not affect foregroundGate's pending start
        var foregroundStops = 0
        foregroundGate.stopOrDefer { foregroundStops++ }
        assertEquals(0, foregroundStops)
        assertTrue(foregroundGate.consumePendingStop())
        assertFalse(vpnGate.consumePendingStop())
    }
}
