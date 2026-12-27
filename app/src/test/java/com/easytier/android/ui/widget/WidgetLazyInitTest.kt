package com.easytier.android.ui.widget

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import com.easytier.android.EasyTierApp
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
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
