package com.easytier.android.ui.screens.settings

import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.os.Build
import com.easytier.android.R
import com.easytier.android.data.update.ReleaseInfo
import com.easytier.android.data.update.UpdateCheckResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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
        repoProvider: () -> com.easytier.android.data.store.SettingsRepository = {
            error("repoProvider not used in test")
        },
        checkUpdateAction: suspend () -> UpdateCheckResult = { UpdateCheckResult.UpToDate },
        recordUpdateCheckAction: suspend (Long, ReleaseInfo?, Boolean) -> Unit = { _, _, _ -> },
        nowMillisProvider: () -> Long = { 123_456L },
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        resetDnsServersAction: (suspend () -> Unit)? = null,
    ): SettingsViewModel =
        SettingsViewModel(
            repoProvider = repoProvider,
            apkUpdaterProvider = { error("apkUpdaterProvider not used in test") },
            checkUpdateAction = checkUpdateAction,
            recordUpdateCheckAction = recordUpdateCheckAction,
            nowMillisProvider = nowMillisProvider,
            ioDispatcher = ioDispatcher,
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
    fun `launchIO dispatches on injected ioDispatcher instead of Dispatchers Main`() {
        val ioScheduler = TestCoroutineScheduler()
        val dedicatedIoDispatcher = StandardTestDispatcher(ioScheduler)
        val invoked = AtomicBoolean(false)
        val vm =
            createViewModel(
                repoProvider = {
                    invoked.set(true)
                    throw CancellationException("stop after recording dispatch")
                },
                ioDispatcher = dedicatedIoDispatcher,
            )

        vm.setTheme("dark")

        // Advancing Dispatchers.Main must NOT execute launchIO work.
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse("launchIO must not run on Dispatchers.Main", invoked.get())

        // Advancing the dedicated ioDispatcher executes the launchIO block.
        ioScheduler.advanceUntilIdle()
        assertTrue("launchIO must run on injected ioDispatcher", invoked.get())
    }

    @Test
    fun `launchIO runs off the main thread on background dispatcher`() {
        val threadName = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "settings-vm-io-test") }
        val backgroundDispatcher = executor.asCoroutineDispatcher()
        try {
            val vm =
                createViewModel(
                    repoProvider = {
                        threadName.set(Thread.currentThread().name)
                        latch.countDown()
                        throw CancellationException("stop after recording thread")
                    },
                    ioDispatcher = backgroundDispatcher,
                )

            vm.setVpnEnabled(true)

            assertTrue("Timed out waiting for launchIO execution", latch.await(5, TimeUnit.SECONDS))
            val actualThread = threadName.get().orEmpty()
            assertTrue(
                "Expected launchIO on settings-vm-io-test thread, got $actualThread",
                actualThread.startsWith("settings-vm-io-test"),
            )
        } finally {
            backgroundDispatcher.close()
            executor.shutdownNow()
        }
    }

    @SuppressLint("InlinedApi")
    @Test
    fun `resolveQuickTileAddResult maps all StatusBarManager result codes`() {
        val added = resolveQuickTileAddResult(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED)
        assertTrue(added.markTileAdded)
        assertEquals(R.string.settings_quick_tile_added, added.messageRes)

        val alreadyAdded = resolveQuickTileAddResult(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED)
        assertTrue(alreadyAdded.markTileAdded)
        assertEquals(R.string.settings_quick_tile_already_added, alreadyAdded.messageRes)

        val notAdded = resolveQuickTileAddResult(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED)
        assertFalse(notAdded.markTileAdded)
        assertEquals(R.string.settings_quick_tile_not_added, notAdded.messageRes)

        val errorNoService = resolveQuickTileAddResult(StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE)
        assertFalse(errorNoService.markTileAdded)
        assertEquals(R.string.settings_quick_tile_failed, errorNoService.messageRes)

        val errorInProgress = resolveQuickTileAddResult(StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS)
        assertFalse(errorInProgress.markTileAdded)
        assertEquals(R.string.settings_quick_tile_failed, errorInProgress.messageRes)

        val unknownError = resolveQuickTileAddResult(-99)
        assertFalse(unknownError.markTileAdded)
        assertEquals(R.string.settings_quick_tile_failed, unknownError.messageRes)
    }

    @Test
    fun `shouldShowQuickSettingsTilePrompt requires Android 13 and unadded tile`() {
        assertFalse(shouldShowQuickSettingsTilePrompt(sdkInt = Build.VERSION_CODES.S_V2, quickTileAdded = false))
        assertFalse(shouldShowQuickSettingsTilePrompt(sdkInt = Build.VERSION_CODES.S_V2, quickTileAdded = true))
        assertTrue(shouldShowQuickSettingsTilePrompt(sdkInt = Build.VERSION_CODES.TIRAMISU, quickTileAdded = false))
        assertFalse(shouldShowQuickSettingsTilePrompt(sdkInt = Build.VERSION_CODES.TIRAMISU, quickTileAdded = true))
        assertTrue(shouldShowQuickSettingsTilePrompt(sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, quickTileAdded = false))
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
