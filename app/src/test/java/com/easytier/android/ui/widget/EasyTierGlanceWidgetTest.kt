package com.easytier.android.ui.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import com.easytier.android.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
                context.getString(
                    R.string.widget_summary_networks,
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
}
