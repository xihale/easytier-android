package com.easytier.android.ui.widget

import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.AndroidResourceImageProvider
import androidx.glance.BackgroundModifier
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.layout.HeightModifier
import androidx.glance.layout.WidthModifier
import androidx.glance.testing.GlanceNodeMatcher
import androidx.glance.testing.unit.MappedNode
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasStartActivityClickAction
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import androidx.glance.unit.Dimension
import com.easytier.android.MainActivity
import com.easytier.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EasyTierGlanceWidgetTest {
    private val sampleRunningSnapshot =
        WidgetSnapshot(
            serviceActive = true,
            status = WidgetStatus.RUNNING,
            activeNetworkCount = 2,
            totalNetworkCount = 3,
            networks =
                listOf(
                    WidgetNetworkItem(
                        id = "n1",
                        name = "Home Mesh",
                        enabled = true,
                        status = WidgetNetworkStatus.RUNNING,
                        virtualIp = "10.144.0.1",
                    ),
                    WidgetNetworkItem(
                        id = "n2",
                        name = "Office Lab",
                        enabled = true,
                        status = WidgetNetworkStatus.RUNNING,
                        virtualIp = "10.144.1.5",
                    ),
                    WidgetNetworkItem(
                        id = "n3",
                        name = "Backup NAS",
                        enabled = false,
                        status = WidgetNetworkStatus.OFF,
                        virtualIp = null,
                    ),
                ),
        )

    @Test
    fun compactLayoutRendersTitleStatusAndGlobalPowerButton() =
        runGlanceAppWidgetUnitTest {
            val context = RuntimeEnvironment.getApplication()
            setContext(context)
            setAppWidgetSize(DpSize(110.dp, 56.dp))

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = sampleRunningSnapshot)
                }
            }

            onNode(hasText(context.getString(R.string.widget_name))).assertExists()
            onNode(hasText(context.getString(R.string.widget_status_running))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_open_app))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_toggle_service_off))).assertExists()
        }

    @Test
    fun rowLayoutRendersNetworkCountSummaryAndGlobalPowerButton() =
        runGlanceAppWidgetUnitTest {
            val context = RuntimeEnvironment.getApplication()
            setContext(context)
            setAppWidgetSize(DpSize(250.dp, 56.dp))

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = sampleRunningSnapshot)
                }
            }

            val expectedSummary =
                context.resources.getQuantityString(
                    R.plurals.widget_summary_networks,
                    3,
                    context.getString(R.string.widget_status_running),
                    2,
                    3,
                )
            onNode(hasText(context.getString(R.string.widget_name))).assertExists()
            onNode(hasText(expectedSummary)).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_open_app))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_toggle_service_off))).assertExists()
        }

    @Test
    fun expandedCardRendersStatusPillAndPerNetworkRows() =
        runGlanceAppWidgetUnitTest {
            val context = RuntimeEnvironment.getApplication()
            setContext(context)
            setAppWidgetSize(DpSize(250.dp, 220.dp))

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = sampleRunningSnapshot)
                }
            }

            val running = context.getString(R.string.widget_status_running)
            onNode(hasTextEqualTo(context.getString(R.string.widget_name))).assertExists()
            onNode(hasTextEqualTo(running)).assertExists()
            onNode(hasTextEqualTo("Home Mesh")).assertExists()
            onNode(hasTextEqualTo(context.getString(R.string.widget_network_running_with_ip, running, "10.144.0.1"))).assertExists()
            onNode(hasTextEqualTo("Office Lab")).assertExists()
            onNode(hasTextEqualTo(context.getString(R.string.widget_network_running_with_ip, running, "10.144.1.5"))).assertExists()
            onNode(hasTextEqualTo("Backup NAS")).assertExists()
            onNode(hasTextEqualTo(context.getString(R.string.widget_status_off))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_open_app))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_toggle_network, "Home Mesh"))).assertExists()
        }

    @Test
    fun expandedCardRendersEmptyStateWhenNoSavedNetworks() =
        runGlanceAppWidgetUnitTest {
            val context = RuntimeEnvironment.getApplication()
            setContext(context)
            setAppWidgetSize(DpSize(250.dp, 220.dp))

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(
                        snapshot =
                            WidgetSnapshot(
                                serviceActive = false,
                                status = WidgetStatus.NO_NETWORK,
                                activeNetworkCount = 0,
                                totalNetworkCount = 0,
                                networks = emptyList(),
                            ),
                    )
                }
            }

            onNode(hasText(context.getString(R.string.widget_empty_title))).assertExists()
            onNode(hasText(context.getString(R.string.widget_empty_hint))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_toggle_service_on))).assertExists()
        }

    @Test
    fun widgetProviderInfoDeclaresLightAndDarkCompatiblePreviewResources() {
        val baseContext = RuntimeEnvironment.getApplication()
        var previewLayoutRes = 0
        var previewImageRes = 0

        baseContext.resources.getXml(R.xml.easytier_widget_info).use { parser ->
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
                    previewLayoutRes =
                        parser.getAttributeResourceValue(
                            "http://schemas.android.com/apk/res/android",
                            "previewLayout",
                            0,
                        )
                    previewImageRes =
                        parser.getAttributeResourceValue(
                            "http://schemas.android.com/apk/res/android",
                            "previewImage",
                            0,
                        )
                    break
                }
                eventType = parser.next()
            }
        }

        assertEquals(R.layout.widget_easytier_preview, previewLayoutRes)
        assertEquals(R.drawable.widget_easytier_preview, previewImageRes)

        val nightModes = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)
        for (nightMode in nightModes) {
            val config =
                Configuration(baseContext.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
                }
            val themedContext = baseContext.createConfigurationContext(config)

            val previewRoot = LayoutInflater.from(themedContext).inflate(previewLayoutRes, null, false)
            assertNotNull(previewRoot)
            assertAllViewsRemoteViewsCompatible(previewRoot)

            val previewDrawable = themedContext.getDrawable(previewImageRes)
            assertNotNull(previewDrawable)
            assertTrue(previewDrawable!!.intrinsicWidth > 0)
            assertTrue(previewDrawable.intrinsicHeight > 0)
        }
    }

    @Test
    fun globalPowerButtonMeetsMinimum48dpTouchTargetAcrossAllSizes() {
        val sizes =
            listOf(
                EasyTierGlanceWidget.COMPACT_SIZE,
                EasyTierGlanceWidget.ROW_SIZE,
                EasyTierGlanceWidget.EXPANDED_SIZE,
            )
        for (widgetSize in sizes) {
            runGlanceAppWidgetUnitTest {
                val context = RuntimeEnvironment.getApplication()
                setContext(context)
                setAppWidgetSize(widgetSize)

                provideComposable {
                    EasyTierGlanceTheme {
                        EasyTierWidgetContent(snapshot = sampleRunningSnapshot)
                    }
                }

                onNode(
                    hasContentDescription(context.getString(R.string.widget_cd_toggle_service_off)) and
                        hasMinDpSize(EasyTierGlanceWidget.MIN_TOUCH_TARGET_DP),
                ).assertExists()
            }
        }
    }

    @Test
    fun expandedCardUsesCircularShieldBadgeAndExposesNetworkOpenSemantics() =
        runGlanceAppWidgetUnitTest {
            val context = RuntimeEnvironment.getApplication()
            setContext(context)
            setAppWidgetSize(EasyTierGlanceWidget.EXPANDED_SIZE)

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = sampleRunningSnapshot)
                }
            }

            onAllNodes(hasBackgroundDrawable(R.drawable.widget_bg_circle) and hasExactDpSize(42)).assertCountEquals(2)
            onNode(hasBackgroundDrawable(R.drawable.widget_bg_row) and hasExactDpSize(42)).assertDoesNotExist()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_open_network, "Home Mesh"))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_open_network, "Office Lab"))).assertExists()
            onNode(hasContentDescription(context.getString(R.string.widget_cd_open_network, "Backup NAS"))).assertExists()
        }

    @Test
    fun expandedCardNetworkRowsLaunchMainActivityWithNetworkIdExtra() =
        runGlanceAppWidgetUnitTest {
            val context = RuntimeEnvironment.getApplication()
            setContext(context)
            setAppWidgetSize(EasyTierGlanceWidget.EXPANDED_SIZE)

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = sampleRunningSnapshot)
                }
            }

            onNode(
                hasContentDescription(context.getString(R.string.widget_cd_open_network, "Home Mesh")) and
                    hasStartActivityClickAction<MainActivity>(
                        parameters = actionParametersOf(EasyTierGlanceWidget.WIDGET_NETWORK_ID_PARAM_KEY to "n1"),
                    ),
            ).assertExists()
            onNode(
                hasContentDescription(context.getString(R.string.widget_cd_open_network, "Office Lab")) and
                    hasStartActivityClickAction<MainActivity>(
                        parameters = actionParametersOf(EasyTierGlanceWidget.WIDGET_NETWORK_ID_PARAM_KEY to "n2"),
                    ),
            ).assertExists()
            onNode(
                hasContentDescription(context.getString(R.string.widget_cd_open_network, "Backup NAS")) and
                    hasStartActivityClickAction<MainActivity>(
                        parameters = actionParametersOf(EasyTierGlanceWidget.WIDGET_NETWORK_ID_PARAM_KEY to "n3"),
                    ),
            ).assertExists()
        }

    @Test
    fun englishNoNetworkStatusShowsNoneSelectedWhenSavedNetworksExist() {
        val baseContext = RuntimeEnvironment.getApplication()
        val englishConfig =
            Configuration(baseContext.resources.configuration).apply {
                setLocale(Locale.ENGLISH)
            }
        val englishContext = baseContext.createConfigurationContext(englishConfig)
        val unselectedSnapshot =
            WidgetSnapshot(
                serviceActive = false,
                status = WidgetStatus.NO_NETWORK,
                activeNetworkCount = 0,
                totalNetworkCount = 2,
                networks =
                    listOf(
                        WidgetNetworkItem(
                            id = "n1",
                            name = "Home Mesh",
                            enabled = false,
                            status = WidgetNetworkStatus.OFF,
                        ),
                        WidgetNetworkItem(
                            id = "n2",
                            name = "Office Lab",
                            enabled = false,
                            status = WidgetNetworkStatus.OFF,
                        ),
                    ),
            )

        runGlanceAppWidgetUnitTest {
            setContext(englishContext)
            setAppWidgetSize(EasyTierGlanceWidget.ROW_SIZE)

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = unselectedSnapshot)
                }
            }

            onNode(hasTextEqualTo("None selected · 0/2 networks")).assertExists()
        }

        runGlanceAppWidgetUnitTest {
            setContext(englishContext)
            setAppWidgetSize(EasyTierGlanceWidget.EXPANDED_SIZE)

            provideComposable {
                EasyTierGlanceTheme {
                    EasyTierWidgetContent(snapshot = unselectedSnapshot)
                }
            }

            onNode(hasTextEqualTo("None selected")).assertExists()
            onNode(hasTextEqualTo("Home Mesh")).assertExists()
            onNode(hasTextEqualTo("Office Lab")).assertExists()
        }
    }

    private fun assertAllViewsRemoteViewsCompatible(view: View) {
        assertTrue(
            "View ${view.javaClass.name} must be annotated with @RemoteViews.RemoteView",
            view.javaClass.isAnnotationPresent(RemoteViews.RemoteView::class.java),
        )
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                assertAllViewsRemoteViewsCompatible(view.getChildAt(i))
            }
        }
    }

    private fun hasMinDpSize(minDp: Int): GlanceNodeMatcher<MappedNode> =
        GlanceNodeMatcher("has width and height >= ${minDp}dp") { node ->
            var widthDp: Float? = null
            var heightDp: Float? = null
            node.value.emittable.modifier.any { modifier ->
                if (modifier is WidthModifier) {
                    widthDp = (modifier.width as? Dimension.Dp)?.dp?.value
                }
                if (modifier is HeightModifier) {
                    heightDp = (modifier.height as? Dimension.Dp)?.dp?.value
                }
                false
            }
            (widthDp ?: 0f) >= minDp && (heightDp ?: 0f) >= minDp
        }

    private fun hasExactDpSize(expectedDp: Int): GlanceNodeMatcher<MappedNode> =
        GlanceNodeMatcher("has width and height == ${expectedDp}dp") { node ->
            var widthDp: Float? = null
            var heightDp: Float? = null
            node.value.emittable.modifier.any { modifier ->
                if (modifier is WidthModifier) {
                    widthDp = (modifier.width as? Dimension.Dp)?.dp?.value
                }
                if (modifier is HeightModifier) {
                    heightDp = (modifier.height as? Dimension.Dp)?.dp?.value
                }
                false
            }
            widthDp == expectedDp.toFloat() && heightDp == expectedDp.toFloat()
        }

    private fun hasBackgroundDrawable(resId: Int): GlanceNodeMatcher<MappedNode> =
        GlanceNodeMatcher("has background drawable $resId") { node ->
            node.value.emittable.modifier.any { modifier ->
                val bgImage = modifier as? BackgroundModifier.Image
                val provider = bgImage?.imageProvider as? AndroidResourceImageProvider
                provider?.resId == resId
            }
        }
}
