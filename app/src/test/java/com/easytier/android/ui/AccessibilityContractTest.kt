package com.easytier.android.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelectable
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.Ipv4Addr
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.LatencyTier
import com.easytier.android.data.model.MyNodeInfo
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerLatencyBadge
import com.easytier.android.ui.components.CollapsibleCardSection
import com.easytier.android.ui.components.InlineSearchBar
import com.easytier.android.ui.components.RadioChoiceDialog
import com.easytier.android.ui.components.RateChart
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.components.StringListEditor
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.appSecondaryIconTint
import com.easytier.android.ui.components.appSnackbarActionColor
import com.easytier.android.ui.components.appSwitchColors
import com.easytier.android.ui.screens.networks.RoundCheckbox
import com.easytier.android.ui.screens.settings.AppSearchField
import com.easytier.android.ui.screens.settings.ServerRow
import com.easytier.android.ui.screens.settings.YamlCodePanel
import com.easytier.android.ui.screens.status.ExitNodeOptionRow
import com.easytier.android.ui.screens.status.ExitNodePickerSheet
import com.easytier.android.ui.screens.status.LocalNodeListUiModel
import com.easytier.android.ui.screens.status.LocalNodeUiModel
import com.easytier.android.ui.screens.status.NetworkExitNodeUiModel
import com.easytier.android.ui.screens.status.NetworkSubnetRoutesUiModel
import com.easytier.android.ui.screens.status.NodeInfoCard
import com.easytier.android.ui.screens.status.PeerFilterType
import com.easytier.android.ui.screens.status.PeerRowUiModel
import com.easytier.android.ui.screens.status.RemoteSubnetRouteUiModel
import com.easytier.android.ui.screens.status.StatusScreenContent
import com.easytier.android.ui.screens.status.StatusUiState
import com.easytier.android.ui.screens.status.SubnetRoutesSheet
import com.easytier.android.ui.screens.status.projectLocalNodes
import com.easytier.android.ui.screens.toml.DarkTomlPalette
import com.easytier.android.ui.screens.toml.LightTomlPalette
import com.easytier.android.ui.theme.Background
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.ui.theme.OnPrimary
import com.easytier.android.ui.theme.OnPrimaryContainer
import com.easytier.android.ui.theme.OnPrimaryContainerDark
import com.easytier.android.ui.theme.OnTertiary
import com.easytier.android.ui.theme.Primary
import com.easytier.android.ui.theme.PrimaryContainer
import com.easytier.android.ui.theme.PrimaryContainerDark
import com.easytier.android.ui.theme.PrimaryDark
import com.easytier.android.ui.theme.Secondary
import com.easytier.android.ui.theme.StatusSuccess
import com.easytier.android.ui.theme.StatusSuccessDark
import com.easytier.android.ui.theme.StatusWarning
import com.easytier.android.ui.theme.StatusWarningDark
import com.easytier.android.ui.theme.Surface
import com.easytier.android.ui.theme.SurfaceContainerLow
import com.easytier.android.ui.theme.SurfaceContainerLowDark
import com.easytier.android.ui.theme.SurfaceDark
import com.easytier.android.ui.theme.Tertiary
import com.easytier.android.ui.theme.TertiaryDark
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xhdpi")
class AccessibilityContractTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun switchRow_exposesToggleableStateAndFiresOncePerClick() {
        var checked by mutableStateOf(false)
        var calls = 0

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                SwitchRow(
                    title = "Auto start",
                    subtitle = "Launch on boot",
                    checked = checked,
                    onCheckedChange = { next ->
                        calls++
                        checked = next
                    },
                )
            }
        }

        val row = composeRule.onNodeWithText("Auto start")
        row
            .assertIsToggleable()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        row.performClick()
        composeRule.waitForIdle()

        assertEquals(1, calls)
        assertTrue(checked)
        row
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun collapsibleCardSection_exposesButtonRoleAndLocalizedStateDescription_en() {
        var expanded by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                CollapsibleCardSection(
                    title = "Advanced options",
                    expanded = expanded,
                    onToggle = { expanded = !expanded },
                ) {
                    Text("Body content")
                }
            }
        }

        val header = composeRule.onNodeWithText("Advanced options")
        header
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        header.performClick()
        composeRule.waitForIdle()

        assertTrue(expanded)
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
    fun collapsibleCardSection_exposesLocalizedStateDescription_zh() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                CollapsibleCardSection(
                    title = "高级选项",
                    expanded = expanded,
                    onToggle = { expanded = !expanded },
                ) {
                    Text("内容")
                }
            }
        }

        val header = composeRule.onNodeWithText("高级选项")
        header
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))

        header.performClick()
        composeRule.waitForIdle()

        assertEquals(false, expanded)
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已收起"))
    }

    @Test
    fun lightThemeForegroundTokens_meetWcagAaContrast_andPreserveDarkTokens() {
        val lightTokens =
            listOf(
                "Primary" to Primary,
                "Secondary" to Secondary,
                "Tertiary" to Tertiary,
                "StatusSuccess" to StatusSuccess,
                "StatusWarning" to StatusWarning,
            )

        for ((name, color) in lightTokens) {
            val onSurface = contrastRatio(color, Surface)
            val onBackground = contrastRatio(color, Background)
            assertTrue("$name on Surface (#FFFFFF) contrast $onSurface < 4.5", onSurface >= 4.5)
            assertTrue("$name on Background (#F5F6F8) contrast $onBackground < 4.5", onBackground >= 4.5)
        }

        assertTrue("OnPrimary on Primary contrast < 4.5", contrastRatio(OnPrimary, Primary) >= 4.5)
        assertTrue("OnTertiary on Tertiary contrast < 4.5", contrastRatio(OnTertiary, Tertiary) >= 4.5)

        // Preserve dark theme tokens unchanged
        assertEquals(Color(0xFF5B9BFF), PrimaryDark)
        assertEquals(Color(0xFF2DD4BF), TertiaryDark)
        assertEquals(Color(0xFF34D399), StatusSuccessDark)
        assertEquals(Color(0xFFFBBF24), StatusWarningDark)
    }

    @Test
    fun tomlPalettes_meetWcagAaContrast_inLightAndDark() {
        val palettes =
            listOf(
                Triple("LightTomlPalette", LightTomlPalette, Surface),
                Triple("DarkTomlPalette", DarkTomlPalette, SurfaceDark),
            )

        for ((name, palette, cardSurface) in palettes) {
            val pairs =
                listOf(
                    "codeFg on codeBg" to (palette.codeFg to palette.codeBg),
                    "codeMuted on codeBg" to (palette.codeMuted to palette.codeBg),
                    "lineNumberFg on codeBg" to (palette.lineNumberFg to palette.codeBg),
                    "sectionFg on codeBg" to (palette.sectionFg to palette.codeBg),
                    "stringFg on codeBg" to (palette.stringFg to palette.codeBg),
                    "numberFg on codeBg" to (palette.numberFg to palette.codeBg),
                    "boolFg on codeBg" to (palette.boolFg to palette.codeBg),
                    "validFg on validBg" to (palette.validFg to palette.validBg),
                    "warningFg on warningBg" to (palette.warningFg to palette.warningBg),
                    "errorFg on errorBg" to (palette.errorFg to palette.errorBg),
                    "validFg on secondaryButtonBg" to (palette.validFg to palette.secondaryButtonBg),
                    "errorFg on cardSurface" to (palette.errorFg to cardSurface),
                    "warningFg on cardSurface" to (palette.warningFg to cardSurface),
                    "codeMuted on cardSurface" to (palette.codeMuted to cardSurface),
                )

            for ((label, colors) in pairs) {
                val ratio = contrastRatio(colors.first, colors.second)
                assertTrue("$name $label contrast $ratio < 4.5", ratio >= 4.5)
            }
        }
    }

    @Test
    fun inlineSearchBarAndStringListEditor_meet48dpTouchTargets() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                InlineSearchBar(
                    query = "10.0.0.1",
                    onQueryChange = {},
                    onClose = {},
                    placeholder = "Search",
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Clear")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun stringListEditor_addRowAndDeleteButton_meet48dpTouchTargets() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                StringListEditor(
                    label = "Routes",
                    items = listOf("10.0.0.0/24"),
                    onChange = {},
                    addButtonText = "Add route",
                )
            }
        }

        composeRule
            .onNodeWithText("Add route")
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithContentDescription("Delete 10.0.0.0/24")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun switchTracksSnackbarActionsBadgesAndDnsIcons_meetWcagAaContrast_inLightAndDark() {
        var lightSwitchColors: SwitchColors? = null
        var darkSwitchColors: SwitchColors? = null
        var lightSnackbarBg = Color.Unspecified
        var lightSnackbarAction = Color.Unspecified
        var darkSnackbarBg = Color.Unspecified
        var darkSnackbarAction = Color.Unspecified
        var lightIconTint = Color.Unspecified
        var darkIconTint = Color.Unspecified

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                lightSwitchColors = appSwitchColors()
                lightSnackbarBg = MaterialTheme.colorScheme.surfaceContainerHighest
                lightSnackbarAction = appSnackbarActionColor()
                lightIconTint = appSecondaryIconTint()
            }
            EasyTierTheme(darkTheme = true) {
                darkSwitchColors = appSwitchColors()
                darkSnackbarBg = MaterialTheme.colorScheme.surfaceContainerHighest
                darkSnackbarAction = appSnackbarActionColor()
                darkIconTint = appSecondaryIconTint()
            }
        }
        composeRule.waitForIdle()

        val lightSwitch = requireNotNull(lightSwitchColors)
        val darkSwitch = requireNotNull(darkSwitchColors)

        // Unchecked switch tracks >= 3.0:1 against card/container surfaces and thumb
        assertTrue(
            "Light unchecked switch track on Surface < 3.0",
            contrastRatio(lightSwitch.uncheckedTrackColor, Surface) >= 3.0,
        )
        assertTrue(
            "Light unchecked switch track on SurfaceContainerLow < 3.0",
            contrastRatio(lightSwitch.uncheckedTrackColor, SurfaceContainerLow) >= 3.0,
        )
        assertTrue(
            "Light unchecked switch thumb on track < 3.0",
            contrastRatio(lightSwitch.uncheckedThumbColor, lightSwitch.uncheckedTrackColor) >= 3.0,
        )
        assertTrue(
            "Dark unchecked switch track on SurfaceDark < 3.0",
            contrastRatio(darkSwitch.uncheckedTrackColor, SurfaceDark) >= 3.0,
        )
        assertTrue(
            "Dark unchecked switch track on SurfaceContainerLowDark < 3.0",
            contrastRatio(darkSwitch.uncheckedTrackColor, SurfaceContainerLowDark) >= 3.0,
        )
        assertTrue(
            "Dark unchecked switch thumb on track < 3.0",
            contrastRatio(darkSwitch.uncheckedThumbColor, darkSwitch.uncheckedTrackColor) >= 3.0,
        )

        // Snackbar actions >= 4.5:1 in light and dark themes
        assertTrue(
            "Light snackbar action contrast < 4.5",
            contrastRatio(lightSnackbarAction, lightSnackbarBg) >= 4.5,
        )
        assertTrue(
            "Dark snackbar action contrast < 4.5",
            contrastRatio(darkSnackbarAction, darkSnackbarBg) >= 4.5,
        )

        // Primary PillBadge (ClashHelpScreen) >= 4.5:1 in light and dark themes
        assertTrue(
            "Light primary PillBadge contrast < 4.5",
            contrastRatio(OnPrimaryContainer, PrimaryContainer) >= 4.5,
        )
        assertTrue(
            "Dark primary PillBadge contrast < 4.5",
            contrastRatio(OnPrimaryContainerDark, PrimaryContainerDark) >= 4.5,
        )

        // DNS row secondary icons >= 3.0:1 in light and dark themes
        assertTrue(
            "Light DNS icon tint on Surface < 3.0",
            contrastRatio(lightIconTint, Surface) >= 3.0,
        )
        assertTrue(
            "Dark DNS icon tint on SurfaceDark < 3.0",
            contrastRatio(darkIconTint, SurfaceDark) >= 3.0,
        )
    }

    @Test
    fun radioChoiceDialogAppSearchFieldAndYamlCopy_meet48dpTouchTargets() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                RadioChoiceDialog(
                    title = "Choose mode",
                    options = listOf("a" to R.string.common_copy, "b" to R.string.common_clear),
                    selected = "a",
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
        composeRule
            .onNodeWithText("Copy")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun appSearchFieldClearButton_meets48dpTouchTarget() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                AppSearchField(
                    query = "easytier",
                    onQueryChange = {},
                )
            }
        }
        composeRule
            .onNodeWithContentDescription("Clear")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun yamlCodePanelCopyButton_meets48dpTouchTarget() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                YamlCodePanel(
                    header = "direct rules",
                    code = "- IP-CIDR,10.0.0.0/8,DIRECT",
                    onCopy = {},
                )
            }
        }
        composeRule
            .onNodeWithText("Copy")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun statusScreenPeerSearchNodeInfoCardAndExitNodeClose_meet48dpTouchTargets() {
        val nodeInfo =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr((10L shl 24) or 1L)),
                        hostname = "pixel-phone",
                        peerId = 42L,
                    ),
                running = true,
            )
        val peer =
            PeerRowUiModel(
                key = "mesh:100",
                network = "mesh",
                peerId = 100L,
                hostname = "home-server",
                ip = "10.0.0.2",
                isDirect = true,
                isPublicServer = false,
                cost = 1L,
                protoLabel = "UDP",
                latencyBadge = PeerLatencyBadge(connecting = false, latencyMs = 12L, tier = LatencyTier.GOOD),
                showNetworkName = false,
            )

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                StatusScreenContent(
                    uiState =
                        StatusUiState(
                            runningNetworks = listOf("mesh"),
                            localNodes =
                                projectLocalNodes(
                                    mapOf(
                                        "mesh" to
                                            com.easytier.android.core.engine.InstanceState
                                                .Running(nodeInfo),
                                    ),
                                ),
                            peers = listOf(peer),
                            filteredPeers = listOf(peer),
                        ),
                    serviceRunning = true,
                    isNetworkAvailable = true,
                    rxRateHistory = MutableStateFlow(listOf(0L, 1024L)),
                    txRateHistory = MutableStateFlow(listOf(0L, 512L)),
                    snackbarHostState = SnackbarHostState(),
                    onSelectExitNode = { _, _, _ -> },
                    allowLanAccess = false,
                    onToggleAllowLanAccess = {},
                    onToggleAcceptPeerSubnets = { _, _, _ -> },
                    onToggleRemoteSubnet = { _, _, _, _ -> },
                    lifecycleState = ServiceLifecycleState.Running,
                    searchQuery = "",
                    onSearchQueryChange = {},
                    selectedFilter = PeerFilterType.ALL,
                    onFilterChange = {},
                    onResetFilters = {},
                    onOpenLogs = {},
                    onRetry = {},
                    onOpenNetworks = {},
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Search")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithText("Details")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithText("10.0.0.1")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun nodeInfoCardMultiNetworkIpCopyRows_meet48dpTouchTargets() {
        val localNodes =
            LocalNodeListUiModel(
                items =
                    listOf(
                        LocalNodeUiModel(
                            network = "office",
                            virtualIpv4 = "10.0.0.1",
                            hostname = "phone-a",
                            peerId = 1L,
                        ),
                        LocalNodeUiModel(
                            network = "home",
                            virtualIpv4 = "10.0.0.2",
                            hostname = "phone-b",
                            peerId = 2L,
                        ),
                    ),
            )

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                NodeInfoCard(
                    localNodes = localNodes,
                    onCopyIp = {},
                )
            }
        }

        composeRule
            .onNodeWithText("10.0.0.1")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText("10.0.0.2")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun exitNodePickerSheetCloseButton_meets48dpTouchTarget() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                ExitNodePickerSheet(
                    exitNodes =
                        listOf(
                            NetworkExitNodeUiModel(
                                network = "mesh",
                                savedNetworkId = "id-1",
                                activePeerHostname = null,
                                activePeerIp = null,
                                configuredExitNodes = emptyList(),
                                manualRoutesActive = false,
                                candidates = emptyList(),
                            ),
                        ),
                    allowLanAccess = false,
                    onToggleAllowLanAccess = {},
                    onSelect = { _, _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Close")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun rateChart_exposesLocalizedContentDescription() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                RateChart(
                    rxHistory = listOf(1024L, 2048L),
                    txHistory = listOf(512L, 1024L),
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Traffic rate chart, download", substring = true)
            .assertExists()
    }

    @Test
    fun rateChart_exposesEmptyContentDescription() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                RateChart(
                    rxHistory = emptyList(),
                    txHistory = emptyList(),
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Traffic rate chart, no data yet")
            .assertExists()
    }

    @Test
    fun serviceHeroCard_exposesTxAndRxDirectionDescriptions() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                ServiceHeroCard(
                    lifecycleState = ServiceLifecycleState.Running,
                    statusText = "Running",
                    headline = "10.0.0.1",
                    stats = listOf("3 nodes", "1.2 MB", "4.5 MB"),
                    onToggle = {},
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Upload", substring = true)
            .assertExists()
        composeRule
            .onNodeWithContentDescription("Download", substring = true)
            .assertExists()
    }

    @Test
    fun exitNodeOptionRow_exposesRadioButtonRoleAndSelectedState() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                ExitNodeOptionRow(
                    title = "Exit A",
                    subtitle = "10.0.0.2",
                    selected = true,
                    enabled = true,
                    monospaceSubtitle = true,
                    onClick = {},
                )
                ExitNodeOptionRow(
                    title = "Exit B",
                    subtitle = "10.0.0.3",
                    selected = false,
                    enabled = true,
                    monospaceSubtitle = true,
                    onClick = {},
                )
            }
        }

        composeRule
            .onNodeWithText("Exit A")
            .assertIsSelectable()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithText("Exit B")
            .assertIsSelectable()
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun roundCheckbox_whenReadOnly_exposesCheckboxRoleAndToggleableState() {
        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                RoundCheckbox(
                    checked = true,
                    onCheckedChange = null,
                    modifier = Modifier.testTag("ro_checked"),
                )
                RoundCheckbox(
                    checked = false,
                    onCheckedChange = null,
                    modifier = Modifier.testTag("ro_unchecked"),
                )
            }
        }

        composeRule
            .onNodeWithTag("ro_checked")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule
            .onNodeWithTag("ro_unchecked")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    }

    @Test
    fun dnsServerRow_exposesTalkBackReorderCustomActions() {
        var movedUp = 0
        var movedDown = 0

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                ServerRow(
                    server = "udp://8.8.8.8:53",
                    isDragging = false,
                    dragOffsetY = 0f,
                    dragHandleModifier = Modifier,
                    onMeasured = {},
                    onEdit = {},
                    onDelete = {},
                    onMoveUp = { movedUp++ },
                    onMoveDown = { movedDown++ },
                )
            }
        }

        val node = composeRule.onNodeWithText("udp://8.8.8.8:53").fetchSemanticsNode()
        val actions = node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
        assertNotNull("Expected custom reorder actions on DNS ServerRow", actions)

        val moveUpAction = actions!!.firstOrNull { it.label == "Move up" }
        val moveDownAction = actions.firstOrNull { it.label == "Move down" }
        assertNotNull("Expected 'Move up' custom action", moveUpAction)
        assertNotNull("Expected 'Move down' custom action", moveDownAction)

        assertTrue(moveUpAction!!.action())
        assertTrue(moveDownAction!!.action())
        assertEquals(1, movedUp)
        assertEquals(1, movedDown)
    }

    @Test
    fun switchRow_whenDisabled_blocksToggleCallback() {
        var calls = 0

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                SwitchRow(
                    title = "Accept peer subnets",
                    subtitle = "Disabled by manual routes",
                    checked = true,
                    enabled = false,
                    onCheckedChange = { calls++ },
                )
            }
        }

        val row = composeRule.onNodeWithText("Accept peer subnets")
        row
            .assertIsToggleable()
            .assertIsOn()
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        row.performClick()
        composeRule.waitForIdle()

        assertEquals(0, calls)
    }

    @Test
    fun subnetRoutesSheet_exposesSwitchRoleAndFullRowToggling() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val masterTitle = ctx.getString(R.string.status_subnet_routes_accept_title)
        val masterToggles = mutableListOf<Pair<String, Boolean>>()
        val routeToggles = mutableListOf<Triple<String, String, Boolean>>()

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                SubnetRoutesSheet(
                    subnetRoutes =
                        listOf(
                            NetworkSubnetRoutesUiModel(
                                network = "office",
                                savedNetworkId = "id-1",
                                acceptPeerSubnets = true,
                                manualRoutesActive = false,
                                routes =
                                    listOf(
                                        RemoteSubnetRouteUiModel(
                                            key = "office:192.168.10.0/24",
                                            network = "office",
                                            cidr = "192.168.10.0/24",
                                            advertisingPeers = listOf("gw-office"),
                                            isExcluded = false,
                                        ),
                                        RemoteSubnetRouteUiModel(
                                            key = "office:10.20.0.0/16",
                                            network = "office",
                                            cidr = "10.20.0.0/16",
                                            advertisingPeers = listOf("gw-lab"),
                                            isExcluded = true,
                                        ),
                                    ),
                            ),
                        ),
                    onToggleAcceptPeerSubnets = { _, network, accept ->
                        masterToggles += network to accept
                    },
                    onToggleRemoteSubnet = { _, network, cidr, included ->
                        routeToggles += Triple(network, cidr, included)
                    },
                    onDismiss = {},
                )
            }
        }

        val masterRow = composeRule.onNodeWithText(masterTitle)
        masterRow
            .assertIsToggleable()
            .assertIsEnabled()
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        val includedRow = composeRule.onNodeWithText("192.168.10.0/24")
        includedRow
            .assertIsToggleable()
            .assertIsEnabled()
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        val excludedRow = composeRule.onNodeWithText("10.20.0.0/16")
        excludedRow
            .assertIsToggleable()
            .assertIsEnabled()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        masterRow.performClick()
        includedRow.performClick()
        excludedRow.performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("office" to false), masterToggles)
        assertEquals(
            listOf(
                Triple("office", "192.168.10.0/24", false),
                Triple("office", "10.20.0.0/16", true),
            ),
            routeToggles,
        )
    }

    @Test
    fun subnetRoutesSheet_disabledStates_blockPerCidrAndManualRouteToggles() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val masterTitle = ctx.getString(R.string.status_subnet_routes_accept_title)
        var manualRoutesActive by mutableStateOf(false)
        var acceptPeerSubnets by mutableStateOf(false)
        var masterCalls = 0
        var routeCalls = 0

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                SubnetRoutesSheet(
                    subnetRoutes =
                        listOf(
                            NetworkSubnetRoutesUiModel(
                                network = "office",
                                savedNetworkId = "id-1",
                                acceptPeerSubnets = acceptPeerSubnets,
                                manualRoutesActive = manualRoutesActive,
                                routes =
                                    listOf(
                                        RemoteSubnetRouteUiModel(
                                            key = "office:192.168.10.0/24",
                                            network = "office",
                                            cidr = "192.168.10.0/24",
                                            advertisingPeers = listOf("gw-office"),
                                            isExcluded = false,
                                        ),
                                    ),
                            ),
                        ),
                    onToggleAcceptPeerSubnets = { _, _, _ -> masterCalls++ },
                    onToggleRemoteSubnet = { _, _, _, _ -> routeCalls++ },
                    onDismiss = {},
                )
            }
        }

        // When acceptPeerSubnets is false, master row stays enabled while per-CIDR rows are disabled.
        val masterRow = composeRule.onNodeWithText(masterTitle)
        val cidrRow = composeRule.onNodeWithText("192.168.10.0/24")
        masterRow.assertIsEnabled().assertIsOff()
        cidrRow.assertIsNotEnabled()

        cidrRow.performClick()
        masterRow.performClick()
        composeRule.waitForIdle()
        assertEquals(1, masterCalls)
        assertEquals(0, routeCalls)

        // When manualRoutesActive is true, both master and per-CIDR rows are disabled and ignore clicks.
        manualRoutesActive = true
        acceptPeerSubnets = true
        composeRule.waitForIdle()

        masterRow.assertIsNotEnabled()
        cidrRow.assertIsNotEnabled()
        masterRow.performClick()
        cidrRow.performClick()
        composeRule.waitForIdle()
        assertEquals(1, masterCalls)
        assertEquals(0, routeCalls)
    }

    @Test
    fun statusSummaryCards_announceClickActionWithoutDuplicatedContentDescription() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val pickExitNodeLabel = ctx.getString(R.string.status_a11y_pick_exit_node)
        val openSubnetRoutesLabel = ctx.getString(R.string.status_subnet_routes_a11y_open)
        val nodeInfo =
            NetworkInstanceRunningInfo(
                myNodeInfo =
                    MyNodeInfo(
                        virtualIpv4 = Ipv4Inet(address = Ipv4Addr((10L shl 24) or 1L)),
                        hostname = "pixel-phone",
                        peerId = 42L,
                    ),
                running = true,
            )

        composeRule.setContent {
            EasyTierTheme(darkTheme = false) {
                StatusScreenContent(
                    uiState =
                        StatusUiState(
                            runningNetworks = listOf("mesh"),
                            localNodes =
                                projectLocalNodes(
                                    mapOf(
                                        "mesh" to
                                            com.easytier.android.core.engine.InstanceState
                                                .Running(nodeInfo),
                                    ),
                                ),
                            exitNodes =
                                listOf(
                                    NetworkExitNodeUiModel(
                                        network = "mesh",
                                        savedNetworkId = "id-1",
                                        activePeerHostname = "gw-tokyo",
                                        activePeerIp = "10.0.0.5",
                                        configuredExitNodes = listOf("10.0.0.5"),
                                        manualRoutesActive = false,
                                        candidates = emptyList(),
                                    ),
                                ),
                            subnetRoutes =
                                listOf(
                                    NetworkSubnetRoutesUiModel(
                                        network = "mesh",
                                        savedNetworkId = "id-1",
                                        acceptPeerSubnets = true,
                                        manualRoutesActive = false,
                                        routes =
                                            listOf(
                                                RemoteSubnetRouteUiModel(
                                                    key = "mesh:192.168.1.0/24",
                                                    network = "mesh",
                                                    cidr = "192.168.1.0/24",
                                                    advertisingPeers = listOf("gw-tokyo"),
                                                    isExcluded = false,
                                                ),
                                            ),
                                    ),
                                ),
                        ),
                    serviceRunning = true,
                    isNetworkAvailable = true,
                    rxRateHistory = MutableStateFlow(listOf(0L, 1024L)),
                    txRateHistory = MutableStateFlow(listOf(0L, 512L)),
                    snackbarHostState = SnackbarHostState(),
                    onSelectExitNode = { _, _, _ -> },
                    allowLanAccess = false,
                    onToggleAllowLanAccess = {},
                    onToggleAcceptPeerSubnets = { _, _, _ -> },
                    onToggleRemoteSubnet = { _, _, _, _ -> },
                    lifecycleState = ServiceLifecycleState.Running,
                    searchQuery = "",
                    onSearchQueryChange = {},
                    selectedFilter = PeerFilterType.ALL,
                    onFilterChange = {},
                    onResetFilters = {},
                    onOpenLogs = {},
                    onRetry = {},
                    onOpenNetworks = {},
                )
            }
        }

        // Action labels are exposed via SemanticsActions.OnClick, not duplicated as icon contentDescription.
        composeRule.onAllNodesWithContentDescription(pickExitNodeLabel).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription(openSubnetRoutesLabel).assertCountEquals(0)

        composeRule
            .onNode(
                SemanticsMatcher("has onClick label '$pickExitNodeLabel'") { node ->
                    node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == pickExitNodeLabel
                },
            ).assertExists()

        composeRule
            .onNode(
                SemanticsMatcher("has onClick label '$openSubnetRoutesLabel'") { node ->
                    node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == openSubnetRoutesLabel
                },
            ).assertExists()
    }

    private fun contrastRatio(
        c1: Color,
        c2: Color,
    ): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }
}
