package com.easytier.android.ui.screens.settings

import com.easytier.android.data.update.ReleaseInfo
import com.easytier.android.data.update.UpdateCheckResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        checkUpdateAction: suspend () -> UpdateCheckResult = { UpdateCheckResult.UpToDate },
        recordUpdateCheckAction: suspend (Long, ReleaseInfo?, Boolean) -> Unit = { _, _, _ -> },
        nowMillisProvider: () -> Long = { 123_456L },
        resetDnsServersAction: (suspend () -> Unit)? = null,
    ): SettingsViewModel =
        SettingsViewModel(
            repoProvider = { error("repoProvider not used in test") },
            apkUpdaterProvider = { error("apkUpdaterProvider not used in test") },
            checkUpdateAction = checkUpdateAction,
            recordUpdateCheckAction = recordUpdateCheckAction,
            nowMillisProvider = nowMillisProvider,
            resetDnsServersAction = resetDnsServersAction,
        )

    @Test
    fun `rapid checkUpdate calls invoke checker only once while Checking is active`() =
        runTest(testDispatcher) {
            val callCount = AtomicInteger(0)
            val pendingResult = CompletableDeferred<UpdateCheckResult>()
            val vm =
                createViewModel(
                    checkUpdateAction = {
                        callCount.incrementAndGet()
                        pendingResult.await()
                    },
                )

            // Rapidly invoke checkUpdate() multiple times before and during coroutine execution.
            vm.checkUpdate()
            assertEquals(UpdateCheckResult.Checking, vm.updateCheckResult.value)
            repeat(5) { vm.checkUpdate() }

            advanceUntilIdle()
            assertEquals(1, callCount.get())
            assertEquals(UpdateCheckResult.Checking, vm.updateCheckResult.value)

            // More taps while still suspended in-flight must still be ignored.
            repeat(3) { vm.checkUpdate() }
            advanceUntilIdle()
            assertEquals(1, callCount.get())

            // Complete the in-flight check.
            pendingResult.complete(UpdateCheckResult.UpToDate)
            advanceUntilIdle()

            assertEquals(UpdateCheckResult.UpToDate, vm.updateCheckResult.value)
            assertEquals(SettingsViewModel.UpdateUiEvent.UpToDate, vm.updateEvents.first())
        }

    @Test
    fun `checkUpdate allows a fresh check after previous check completes`() =
        runTest(testDispatcher) {
            val callCount = AtomicInteger(0)
            val recordedCalls = mutableListOf<Triple<Long, ReleaseInfo?, Boolean>>()
            val newerRelease =
                ReleaseInfo(
                    version = "0.4.0",
                    url = "https://github.com/xihale/easytier-android/releases/tag/v0.4.0",
                    notes = "Release notes",
                )
            val vm =
                createViewModel(
                    checkUpdateAction = {
                        if (callCount.incrementAndGet() == 1) {
                            UpdateCheckResult.Error
                        } else {
                            UpdateCheckResult.Newer(newerRelease)
                        }
                    },
                    recordUpdateCheckAction = { checkedAt, pending, clear ->
                        recordedCalls.add(Triple(checkedAt, pending, clear))
                    },
                )

            vm.checkUpdate()
            advanceUntilIdle()
            assertEquals(1, callCount.get())
            assertEquals(UpdateCheckResult.Error, vm.updateCheckResult.value)
            assertEquals(SettingsViewModel.UpdateUiEvent.Failed, vm.updateEvents.first())

            vm.checkUpdate()
            advanceUntilIdle()
            assertEquals(2, callCount.get())
            assertTrue(vm.updateCheckResult.value is UpdateCheckResult.Newer)
            assertEquals(SettingsViewModel.UpdateUiEvent.Newer(newerRelease), vm.updateEvents.first())
            assertEquals(
                listOf(
                    Triple(123_456L, null, false),
                    Triple(123_456L, newerRelease, false),
                ),
                recordedCalls,
            )
        }

    @Test
    fun `resetDnsServers invokes repository reset action`() =
        runTest(testDispatcher) {
            val resetCount = AtomicInteger(0)
            val vm =
                createViewModel(
                    resetDnsServersAction = { resetCount.incrementAndGet() },
                )

            vm.resetDnsServers()
            advanceUntilIdle()

            assertEquals(1, resetCount.get())
        }
}
