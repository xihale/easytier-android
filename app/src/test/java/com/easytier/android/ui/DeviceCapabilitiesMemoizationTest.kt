package com.easytier.android.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.screens.networks.AddNetworkSheet
import com.easytier.android.ui.screens.networks.NetworkRow
import com.easytier.android.ui.screens.networks.NetworkRowStatus
import com.easytier.android.ui.screens.networks.NetworksListState
import com.easytier.android.ui.screens.networks.NetworksScreenContent
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.rememberIsTelevisionDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager

@Implements(className = "android.app.ApplicationPackageManager")
class CountingPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation
    override fun hasSystemFeature(name: String): Boolean {
        val isDeviceCapabilitiesCall =
            Throwable().stackTrace.any { frame ->
                frame.className.startsWith("com.easytier.android.util.DeviceCapabilities")
            }
        if (isDeviceCapabilitiesCall) {
            appFeatureCalls[name] = (appFeatureCalls[name] ?: 0) + 1
        }
        return super.hasSystemFeature(name)
    }

    companion object {
        private val appFeatureCalls = mutableMapOf<String, Int>()

        fun reset() {
            appFeatureCalls.clear()
        }

        fun countFor(feature: String): Int = appFeatureCalls[feature] ?: 0
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    qualifiers = "w411dp-h915dp",
    shadows = [CountingPackageManagerShadow::class],
)
class DeviceCapabilitiesMemoizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val pm = Shadows.shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        pm.setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        pm.setSystemFeature(PackageManager.FEATURE_CAMERA_EXTERNAL, false)
        val uiModeManager = context.getSystemService(UiModeManager::class.java)
        Shadows.shadowOf(uiModeManager).currentModeType = Configuration.UI_MODE_TYPE_NORMAL
        context.resources.configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL
        CountingPackageManagerShadow.reset()
    }

    private fun sampleNetwork(
        id: String,
        name: String,
    ) = SavedNetwork(
        id = id,
        config = NetworkConfig(networkName = name),
        enabled = true,
    )

    @Test
    fun recomposingNetworkRowQueriesLeanbackFeatureOnlyOnce() {
        var status by mutableStateOf<NetworkRowStatus>(NetworkRowStatus.Stopped)
        val network = sampleNetwork(id = "net-1", name = "office")

        CountingPackageManagerShadow.reset()
        composeRule.setContent {
            EasyTierTheme {
                NetworkRow(
                    network = network,
                    status = status,
                    onToggleEnabled = {},
                    onEdit = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_LEANBACK))

        composeRule.runOnIdle {
            status = NetworkRowStatus.Connecting
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            status = NetworkRowStatus.Running(virtualIp = "10.144.144.2")
        }
        composeRule.waitForIdle()

        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_LEANBACK))
    }

    @Test
    fun networksScreenContentHoistsTelevisionCheckAcrossRowsAndRecompositions() {
        val networks =
            listOf(
                sampleNetwork(id = "net-1", name = "alpha"),
                sampleNetwork(id = "net-2", name = "beta"),
                sampleNetwork(id = "net-3", name = "gamma"),
            )
        var statuses by mutableStateOf<Map<String, NetworkRowStatus>>(emptyMap())

        CountingPackageManagerShadow.reset()
        composeRule.setContent {
            EasyTierTheme {
                NetworksScreenContent(
                    networksState = NetworksListState.Loaded(networks),
                    rowStatuses = statuses,
                    snackbar = SnackbarHostState(),
                    heroContent = {},
                    onOpenAddSheet = {},
                    onToggleEnabled = { _, _ -> },
                    onEditNetwork = {},
                    onRequestDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_LEANBACK))

        composeRule.runOnIdle {
            statuses =
                mapOf(
                    "net-1" to NetworkRowStatus.Connecting,
                    "net-2" to NetworkRowStatus.Running(virtualIp = "10.144.144.2"),
                )
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            statuses =
                mapOf(
                    "net-1" to NetworkRowStatus.Running(virtualIp = "10.144.144.3"),
                    "net-2" to NetworkRowStatus.Stopped,
                )
        }
        composeRule.waitForIdle()

        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_LEANBACK))
    }

    @Test
    fun recomposingAddNetworkSheetQueriesCameraFeaturesOnlyOnce() {
        var recompositionTrigger by mutableIntStateOf(0)

        CountingPackageManagerShadow.reset()
        composeRule.setContent {
            val trigger = recompositionTrigger
            EasyTierTheme {
                AddNetworkSheet(
                    onDismiss = { check(trigger >= 0) },
                    onScanQr = {},
                    onImportFile = {},
                    onCreateManual = {},
                    onPasteToml = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_CAMERA_ANY))
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_CAMERA_EXTERNAL))

        composeRule.runOnIdle {
            recompositionTrigger = 1
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            recompositionTrigger = 2
        }
        composeRule.waitForIdle()

        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_CAMERA_ANY))
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_CAMERA_EXTERNAL))
    }

    @Test
    fun rememberIsTelevisionDeviceIgnoresNightModeChangesAndUpdatesOnUiModeTypeChange() {
        var config by mutableStateOf(
            Configuration(context.resources.configuration).apply {
                uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
            },
        )
        var detectedTv = false

        CountingPackageManagerShadow.reset()
        composeRule.setContent {
            CompositionLocalProvider(LocalConfiguration provides config) {
                detectedTv = rememberIsTelevisionDevice()
            }
        }
        composeRule.waitForIdle()
        assertFalse(detectedTv)
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_LEANBACK))

        composeRule.runOnIdle {
            config =
                Configuration(config).apply {
                    uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
                }
        }
        composeRule.waitForIdle()
        assertFalse(detectedTv)
        assertEquals(1, CountingPackageManagerShadow.countFor(PackageManager.FEATURE_LEANBACK))

        composeRule.runOnIdle {
            context.resources.configuration.uiMode =
                Configuration.UI_MODE_TYPE_TELEVISION or Configuration.UI_MODE_NIGHT_YES
            config =
                Configuration(config).apply {
                    uiMode = Configuration.UI_MODE_TYPE_TELEVISION or Configuration.UI_MODE_NIGHT_YES
                }
        }
        composeRule.waitForIdle()
        assertTrue(detectedTv)
    }
}
