package com.easytier.android.ui.widget

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import com.easytier.android.EasyTierApp
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetLazyInitTest {
    @After
    fun tearDown() {
        EasyTierWidgetUpdater.stop()
    }

    @Test
    fun passiveSnapshotReadDoesNotInitializeVpnControllerOrEngine(): Unit =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val network =
                SavedNetwork(
                    id = "widget-lazy-net",
                    enabled = true,
                    config = NetworkConfig(instanceId = "widget-lazy-net", networkName = "Home Mesh"),
                )
            try {
                freshApp.container.networksRepository.save(network)

                val snapshot = readWidgetSnapshot(freshApp)

                assertFalse(snapshot.serviceActive)
                assertEquals(WidgetStatus.OFF, snapshot.status)
                assertTrue(snapshot.networks.any { it.id == "widget-lazy-net" && it.name == "Home Mesh" })
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)
            } finally {
                freshApp.container.networksRepository.delete(network.id)
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun widgetUpdaterObservesNetworksWithoutInitializingVpnController(): Unit =
        runBlocking {
            val freshApp = EasyTierApp()
            val baseApp = RuntimeEnvironment.getApplication()
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(freshApp, baseApp)
            freshApp.onCreate()

            val updateCount = AtomicInteger(0)
            val network =
                SavedNetwork(
                    id = "widget-updater-net",
                    enabled = true,
                    config = NetworkConfig(instanceId = "widget-updater-net", networkName = "Office Lab"),
                )
            try {
                EasyTierWidgetUpdater.ensureStarted(
                    context = freshApp,
                    onUpdate = { updateCount.incrementAndGet() },
                )
                // Let initial subscription settle (first emission is dropped)
                delay(150)
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)

                freshApp.container.networksRepository.save(network)

                withTimeout(5_000) {
                    while (updateCount.get() == 0) {
                        delay(20)
                    }
                }
                assertTrue(updateCount.get() >= 1)
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)
            } finally {
                EasyTierWidgetUpdater.stop()
                freshApp.container.networksRepository.delete(network.id)
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun widgetUpdaterCachesSnapshotsAndClearsCacheOnStop(): Unit =
        runBlocking {
            val freshApp = createFreshApp()
            val updateCount = AtomicInteger(0)
            val network =
                SavedNetwork(
                    id = "widget-cache-net",
                    enabled = true,
                    config = NetworkConfig(instanceId = "widget-cache-net", networkName = "Cached Mesh"),
                )
            try {
                freshApp.container.networksRepository.save(network)
                assertNull(EasyTierWidgetUpdater.cachedSnapshot())

                EasyTierWidgetUpdater.ensureStarted(
                    context = freshApp,
                    onUpdate = { updateCount.incrementAndGet() },
                )

                withTimeout(5_000) {
                    while (EasyTierWidgetUpdater.cachedSnapshot() == null) {
                        delay(20)
                    }
                }
                val cached = EasyTierWidgetUpdater.cachedSnapshot()
                assertNotNull(cached)
                assertEquals(0, updateCount.get())
                assertTrue(cached!!.networks.any { it.id == "widget-cache-net" && it.name == "Cached Mesh" })
                assertSame(cached, loadWidgetSnapshot(freshApp))
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)

                EasyTierWidgetUpdater.stop()
                assertNull(EasyTierWidgetUpdater.cachedSnapshot())

                val fallback = loadWidgetSnapshot(freshApp)
                assertTrue(fallback.networks.any { it.id == "widget-cache-net" && it.name == "Cached Mesh" })
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)
            } finally {
                EasyTierWidgetUpdater.stop()
                freshApp.container.networksRepository.delete(network.id)
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun widgetUpdaterCoalescesRapidBurstWithCollectLatest(): Unit =
        runBlocking {
            val freshApp = createFreshApp()
            val firstUpdateStarted = CompletableDeferred<Unit>()
            val allowFirstToFinish = CompletableDeferred<Unit>()
            val cancelledCount = AtomicInteger(0)
            val completedSnapshots = CopyOnWriteArrayList<WidgetSnapshot>()
            val firstCall = AtomicInteger(0)

            val n1 =
                SavedNetwork(
                    id = "burst-net-1",
                    enabled = true,
                    config = NetworkConfig(instanceId = "burst-net-1", networkName = "Burst 1"),
                )
            val n2 =
                SavedNetwork(
                    id = "burst-net-2",
                    enabled = true,
                    config = NetworkConfig(instanceId = "burst-net-2", networkName = "Burst 2"),
                )
            val n3 =
                SavedNetwork(
                    id = "burst-net-3",
                    enabled = true,
                    config = NetworkConfig(instanceId = "burst-net-3", networkName = "Burst 3"),
                )
            try {
                EasyTierWidgetUpdater.ensureStarted(
                    context = freshApp,
                    onUpdate = {
                        if (firstCall.incrementAndGet() == 1) {
                            firstUpdateStarted.complete(Unit)
                            try {
                                allowFirstToFinish.await()
                            } finally {
                                if (!allowFirstToFinish.isCompleted) {
                                    cancelledCount.incrementAndGet()
                                }
                            }
                        } else {
                            EasyTierWidgetUpdater.cachedSnapshot()?.let { completedSnapshots.add(it) }
                        }
                    },
                )

                withTimeout(5_000) {
                    while (EasyTierWidgetUpdater.cachedSnapshot() == null) {
                        delay(20)
                    }
                }

                freshApp.container.networksRepository.save(n1)
                withTimeout(5_000) { firstUpdateStarted.await() }

                freshApp.container.networksRepository.save(n2)
                freshApp.container.networksRepository.save(n3)

                withTimeout(5_000) {
                    while (completedSnapshots.none { snap ->
                            snap.networks.any { it.id == "burst-net-3" }
                        }
                    ) {
                        delay(20)
                    }
                }

                assertEquals(1, cancelledCount.get())
                assertTrue(completedSnapshots.last().networks.any { it.id == "burst-net-1" })
                assertTrue(completedSnapshots.last().networks.any { it.id == "burst-net-2" })
                assertTrue(completedSnapshots.last().networks.any { it.id == "burst-net-3" })
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)
            } finally {
                allowFirstToFinish.complete(Unit)
                EasyTierWidgetUpdater.stop()
                freshApp.container.networksRepository.deleteAll(listOf(n1.id, n2.id, n3.id))
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun widgetUpdaterColdStartDeliversFirstEmissionWhenSkipInitialDisabled(): Unit =
        runBlocking {
            val freshApp = createFreshApp()
            val updateCount = AtomicInteger(0)
            val network =
                SavedNetwork(
                    id = "cold-start-net",
                    enabled = true,
                    config = NetworkConfig(instanceId = "cold-start-net", networkName = "Cold Mesh"),
                )
            try {
                freshApp.container.networksRepository.save(network)

                EasyTierWidgetUpdater.ensureStarted(
                    context = freshApp,
                    skipInitialEmission = false,
                    onUpdate = { updateCount.incrementAndGet() },
                )

                withTimeout(5_000) {
                    while (updateCount.get() == 0) {
                        delay(20)
                    }
                }

                assertEquals(1, updateCount.get())
                val cached = EasyTierWidgetUpdater.cachedSnapshot()
                assertNotNull(cached)
                assertTrue(cached!!.networks.any { it.id == "cold-start-net" })
                assertFalse(freshApp.container.isVpnControllerInitialized)
                assertFalse(freshApp.container.isEngineInitialized)
            } finally {
                EasyTierWidgetUpdater.stop()
                freshApp.container.networksRepository.delete(network.id)
                freshApp.applicationScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    private fun createFreshApp(): EasyTierApp {
        val freshApp = EasyTierApp()
        val baseApp = RuntimeEnvironment.getApplication()
        val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attachMethod.isAccessible = true
        attachMethod.invoke(freshApp, baseApp)
        freshApp.onCreate()
        return freshApp
    }

    @Test
    fun widgetReceiverIsRegisteredAndGlanceActionReceiverIsNotExported() {
        val context = RuntimeEnvironment.getApplication()
        val pm = context.packageManager

        val widgetReceiverInfo =
            pm.getReceiverInfo(
                ComponentName(context, EasyTierWidgetReceiver::class.java),
                PackageManager.GET_META_DATA,
            )
        assertTrue(widgetReceiverInfo.exported)
        assertNotNull(widgetReceiverInfo.metaData?.getInt("android.appwidget.provider"))

        val glanceActionReceiver =
            pm.getReceiverInfo(
                ComponentName(context, "androidx.glance.appwidget.action.ActionCallbackBroadcastReceiver"),
                0,
            )
        assertFalse(glanceActionReceiver.exported)
    }
}
