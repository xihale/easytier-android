package com.easytier.android.ui.screens.editor

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.validation.ConfigValidator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PortForwardEntry
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.IntField
import com.easytier.android.ui.components.ListItemEditDialog
import com.easytier.android.ui.components.LongField
import com.easytier.android.ui.components.StringListEditor
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class EditorValidationComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `IntField reports out-of-range error and keeps typed text without reverting value`() {
        var committedValue by mutableStateOf<Int?>(1300)
        var reportedError by mutableStateOf<String?>(null)
        var reportedRaw by mutableStateOf<String?>(null)

        composeRule.setContent {
            EasyTierTheme {
                IntField(
                    value = committedValue,
                    onValueChange = { committedValue = it },
                    label = "MTU",
                    range = 400..1380,
                    allowEmpty = true,
                    fieldKey = ConfigValidator.MTU,
                    externalError = reportedError,
                    rawText = reportedRaw,
                    onRawTextChange = { reportedRaw = it },
                    onErrorChange = { reportedError = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1300").performTextReplacement("9999")
        composeRule.waitForIdle()

        assertEquals(1300, committedValue)
        assertNotNull(reportedError)
        assertEquals("9999", reportedRaw)
        composeRule.onNodeWithText("9999").assertIsDisplayed()
        composeRule.onNodeWithText(reportedError!!).assertIsDisplayed()

        composeRule.onNodeWithText("9999").performTextReplacement("1280")
        composeRule.waitForIdle()

        assertEquals(1280, committedValue)
        assertNull(reportedError)
        assertNull(reportedRaw)
    }

    @Test
    fun `LongField reports parse error on invalid input and allows empty when allowEmpty is true`() {
        var committedValue by mutableStateOf<Long?>(1_000_000L)
        var reportedError by mutableStateOf<String?>(null)
        var reportedRaw by mutableStateOf<String?>(null)

        composeRule.setContent {
            EasyTierTheme {
                LongField(
                    value = committedValue,
                    onValueChange = { committedValue = it },
                    label = "Rate limit",
                    range = 0L..Long.MAX_VALUE,
                    allowEmpty = true,
                    fieldKey = ConfigValidator.RECV_BPS_LIMIT,
                    externalError = reportedError,
                    rawText = reportedRaw,
                    onRawTextChange = { reportedRaw = it },
                    onErrorChange = { reportedError = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1000000").performTextReplacement("abc")
        composeRule.waitForIdle()

        assertEquals(1_000_000L, committedValue)
        assertNotNull(reportedError)
        assertEquals("abc", reportedRaw)
        composeRule.onNodeWithText("abc").assertIsDisplayed()
        composeRule.onNodeWithText(reportedError!!).assertIsDisplayed()

        composeRule.onNodeWithText("abc").performTextReplacement("")
        composeRule.waitForIdle()

        assertNull(committedValue)
        assertNull(reportedError)
        assertNull(reportedRaw)
    }

    @Test
    fun `BasicTab displays static virtualIpv4 error when dhcp is off`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val emptyIpErr = ctx.getString(R.string.editor_err_virtual_ipv4_empty)
        val config = NetworkConfig(networkName = "mesh", dhcp = false, virtualIpv4 = "")
        val validation =
            EditorValidationCallbacks(
                fieldErrors = mapOf(ConfigValidator.VIRTUAL_IPV4 to emptyIpErr),
            )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BasicTab(
                            config = config,
                            update = {},
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(emptyIpErr).assertIsDisplayed()
    }

    @Test
    fun `PortForwardTab displays required inline hint and external validation errors`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dstIpHint = ctx.getString(R.string.editor_pf_dst_ip_hint)
        val dstIpErr = ctx.getString(R.string.editor_err_pf_dst_ip_empty)
        val portErr = ctx.getString(R.string.editor_err_pf_port_range)

        var validation by mutableStateOf(EditorValidationCallbacks())
        val config =
            NetworkConfig(
                networkName = "mesh",
                portForwards = listOf(PortForwardEntry()),
            )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PortForwardTab(
                            config = config,
                            update = {},
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Newly added PortForwardEntry shows required destination IP hint
        composeRule.onNodeWithText(dstIpHint).assertIsDisplayed()

        // When save fails validation, inline errors appear on the offending fields
        validation =
            EditorValidationCallbacks(
                fieldErrors =
                    mapOf(
                        ConfigValidator.pfDstIp(0) to dstIpErr,
                        ConfigValidator.pfBindPort(0) to portErr,
                    ),
            )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(dstIpErr).assertIsDisplayed()
        composeRule.onNodeWithText(portErr).assertIsDisplayed()
    }

    @Test
    fun `NetworkEditorScreen shows discard dialog on Back after typing invalid text in IntField`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "mtu-test",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    mtu = 1300,
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        var exited = false
        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = saved.id,
                    onBack = { exited = true },
                )
            }
        }

        val advancedTab = app.getString(R.string.editor_tab_advanced)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(advancedTab).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(advancedTab).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1300").performScrollTo().performTextReplacement("9999")
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
        composeRule.waitForIdle()

        assertEquals(false, exited)
        composeRule.onNodeWithText(app.getString(R.string.editor_discard_title)).assertIsDisplayed()
    }

    @Test
    fun `NetworkEditorScreen shows discard dialog on Back after typing invalid text in LongField`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "bps-test",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    instanceRecvBpsLimit = 1_000_000L,
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        var exited = false
        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = saved.id,
                    onBack = { exited = true },
                )
            }
        }

        val advancedTab = app.getString(R.string.editor_tab_advanced)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(advancedTab).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(advancedTab).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1000000").performScrollTo().performTextReplacement("abc")
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
        composeRule.waitForIdle()

        assertEquals(false, exited)
        composeRule.onNodeWithText(app.getString(R.string.editor_discard_title)).assertIsDisplayed()
    }

    @Test
    fun `RelayWhitelistControl displays unified labels and placeholder copy across locales`() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val enCtx = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(Locale.ENGLISH) })
        val zhCtx =
            base.createConfigurationContext(
                Configuration(base.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) },
            )

        // Verify English & Chinese copy consistently describe network names, wildcards, and CIDRs
        assertFalse(enCtx.getString(R.string.editor_whitelist_cidrs).contains("CIDR"))
        assertFalse(enCtx.getString(R.string.editor_whitelist_empty).contains("CIDR"))
        assertFalse(enCtx.getString(R.string.editor_whitelist_add).contains("CIDR"))
        assertTrue(enCtx.getString(R.string.editor_whitelist_placeholder).contains("my-network"))
        assertTrue(enCtx.getString(R.string.editor_whitelist_placeholder).contains("my-net-*"))
        assertTrue(enCtx.getString(R.string.editor_whitelist_placeholder).contains("172.16.0.0/12"))

        assertFalse(zhCtx.getString(R.string.editor_whitelist_cidrs).contains("网段"))
        assertFalse(zhCtx.getString(R.string.editor_whitelist_empty).contains("网段"))
        assertFalse(zhCtx.getString(R.string.editor_whitelist_add).contains("网段"))
        assertTrue(zhCtx.getString(R.string.editor_whitelist_placeholder).contains("my-network"))
        assertTrue(zhCtx.getString(R.string.editor_whitelist_placeholder).contains("my-net-*"))
        assertTrue(zhCtx.getString(R.string.editor_whitelist_placeholder).contains("172.16.0.0/12"))

        composeRule.setContent {
            EasyTierTheme {
                RelayWhitelistControl(
                    enableRelayNetworkWhitelist = true,
                    relayNetworkWhitelist = emptyList(),
                    update = {},
                    validation = EditorValidationCallbacks(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(base.getString(R.string.editor_whitelist_cidrs)).assertIsDisplayed()
        composeRule.onNodeWithText(base.getString(R.string.editor_whitelist_empty)).assertIsDisplayed()
        composeRule.onNodeWithText(base.getString(R.string.editor_whitelist_add)).assertIsDisplayed()
    }

    @Test
    fun `StringListEditor renders list-level error only when non-null`() {
        var error by mutableStateOf<String?>(null)

        composeRule.setContent {
            EasyTierTheme {
                StringListEditor(
                    label = "Peers",
                    items = emptyList(),
                    onChange = {},
                    embedded = true,
                    error = error,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Invalid peer URL").assertDoesNotExist()

        error = "Invalid peer URL"
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Invalid peer URL").assertIsDisplayed()

        error = null
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Invalid peer URL").assertDoesNotExist()
    }

    @Test
    fun `BasicTab displays peerUrls list-level validation error via StringListEditor`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val peerErr = ctx.getString(R.string.editor_err_peer_url_invalid)
        val config =
            NetworkConfig(
                networkName = "mesh",
                networkingMethod = NetworkingMethod.Manual,
                peerUrls = listOf("bad-url"),
            )
        val validation =
            EditorValidationCallbacks(
                fieldErrors = mapOf(ConfigValidator.PEER_URLS to peerErr),
            )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BasicTab(
                            config = config,
                            update = {},
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(peerErr).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `AdvancedTab toggleable list controls reveal list editor and error when enabled`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val manualRoutesTitle = ctx.getString(R.string.flag_manual_routes)
        val manualRoutesAdd = ctx.getString(R.string.editor_routes_add)
        val manualRoutesErr = ctx.getString(R.string.editor_err_cidr_invalid)
        val whitelistTitle = ctx.getString(R.string.flag_relay_whitelist)
        val whitelistAdd = ctx.getString(R.string.editor_whitelist_add)
        val whitelistErr = ctx.getString(R.string.editor_err_whitelist_invalid)

        var config by mutableStateOf(
            NetworkConfig(
                networkName = "mesh",
                enableManualRoutes = false,
                enableRelayNetworkWhitelist = false,
            ),
        )
        val validation =
            EditorValidationCallbacks(
                fieldErrors =
                    mapOf(
                        ConfigValidator.ROUTES to manualRoutesErr,
                        ConfigValidator.RELAY_WHITELIST to whitelistErr,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        AdvancedTab(
                            config = config,
                            update = { transform -> config = transform(config) },
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Initially collapsed: neither list editor nor its error is shown
        composeRule.onNodeWithText(manualRoutesAdd).assertDoesNotExist()
        composeRule.onNodeWithText(manualRoutesErr).assertDoesNotExist()
        composeRule.onNodeWithText(whitelistAdd).assertDoesNotExist()
        composeRule.onNodeWithText(whitelistErr).assertDoesNotExist()

        // Enable manual routes -> reveals StringListEditor and list-level error
        composeRule.onNodeWithText(manualRoutesTitle).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(manualRoutesAdd).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(manualRoutesErr).performScrollTo().assertIsDisplayed()

        // Enable relay whitelist -> reveals StringListEditor and list-level error
        composeRule.onNodeWithText(whitelistTitle).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(whitelistAdd).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(whitelistErr).performScrollTo().assertIsDisplayed()

        // Disable manual routes -> hides list editor and error again
        composeRule.onNodeWithText(manualRoutesTitle).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(manualRoutesAdd).assertDoesNotExist()
        composeRule.onNodeWithText(manualRoutesErr).assertDoesNotExist()
    }

    @Test
    fun `PortForwardTab preserves surviving card state and shifts raw text and errors on row deletion`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val errNan = app.getString(R.string.number_err_nan)
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "pf-stable-rows",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8000, dstIp = "10.0.0.1", dstPort = 80),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8001, dstIp = "10.0.0.2", dstPort = 81),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8002, dstIp = "10.0.0.3", dstPort = 82),
                        ),
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        val vm = EditorViewModel(app.container)
        composeRule.setContent {
            EasyTierTheme {
                val network by vm.network.collectAsState()
                val fieldErrors by vm.fieldErrors.collectAsState()
                val rawFieldTexts by vm.rawFieldTexts.collectAsState()
                val portForwardIds by vm.portForwardIds.collectAsState()

                LaunchedEffect(saved.id) { vm.load(saved.id) }

                val validation =
                    remember(fieldErrors, rawFieldTexts, portForwardIds, vm) {
                        EditorValidationCallbacks(
                            fieldErrors = fieldErrors,
                            rawFieldTexts = rawFieldTexts,
                            portForwardIds = portForwardIds,
                            onFieldErrorChange = vm::onFieldErrorChange,
                            onRawFieldTextChange = vm::onRawFieldTextChange,
                            onDeletePortForward = vm::deletePortForward,
                        )
                    }

                network?.let { current ->
                    Box(Modifier.size(width = 400.dp, height = 1600.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PortForwardTab(
                                config = current.config,
                                update = vm::update,
                                validation = validation,
                            )
                        }
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodesWithText("0.0.0.0:8002 → 10.0.0.3:82")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Enter invalid text in row 1's destination port IntField
        composeRule.onNodeWithText("81").performScrollTo().performTextReplacement("abc")
        composeRule.waitForIdle()
        assertEquals("abc", vm.rawFieldTexts.value[ConfigValidator.pfDstPort(1)])
        composeRule.onNodeWithText(errNan).assertIsDisplayed()

        // Focus a field inside surviving row 2; stable row keys must keep this card mounted and focused
        composeRule.onNodeWithText("10.0.0.3").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("10.0.0.3").assertIsFocused()

        val survivingIdsBeforeDelete = vm.portForwardIds.value.drop(1)

        // Delete row 0
        composeRule.runOnIdle { vm.deletePortForward(0) }
        composeRule.waitForIdle()

        assertEquals(survivingIdsBeforeDelete, vm.portForwardIds.value)
        composeRule.onNodeWithText("0.0.0.0:8000 → 10.0.0.1:80").assertDoesNotExist()
        composeRule.onNodeWithText("0.0.0.0:8001 → 10.0.0.2:81").assertIsDisplayed()
        composeRule.onNodeWithText("0.0.0.0:8002 → 10.0.0.3:82").assertIsDisplayed()

        // Surviving row 2 kept its composition state (focus preserved without teardown)
        composeRule.onNodeWithText("10.0.0.3").assertIsFocused()

        // Shifted row (formerly index 1, now index 0) displays remapped raw text and validation error
        assertEquals("abc", vm.rawFieldTexts.value[ConfigValidator.pfDstPort(0)])
        assertNull(vm.rawFieldTexts.value[ConfigValidator.pfDstPort(1)])
        assertEquals(errNan, vm.fieldErrors.value[ConfigValidator.pfDstPort(0)])
        composeRule.onNodeWithText("abc").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(errNan).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `AdvancedTab boolean flag switches respect defaults and update NetworkConfig`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val disableIpv6Title = ctx.getString(R.string.flag_disable_ipv6)
        val multiThreadTitle = ctx.getString(R.string.flag_multi_thread)
        val p2pHeader = ctx.getString(R.string.editor_section_p2p)
        val lazyP2pTitle = ctx.getString(R.string.flag_lazy_p2p)
        val securityHeader = ctx.getString(R.string.editor_section_security)
        val disableEncryptionTitle = ctx.getString(R.string.flag_disable_encryption)
        val bindDeviceTitle = ctx.getString(R.string.flag_bind_device)

        var config by mutableStateOf(NetworkConfig(networkName = "mesh"))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        AdvancedTab(
                            config = config,
                            update = { transform -> config = transform(config) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Common flags: inverted (disableIpv6 default false -> true) and default-true (multiThread default true -> false)
        composeRule.onNodeWithText(disableIpv6Title).performScrollTo().performClick()
        composeRule.onNodeWithText(multiThreadTitle).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(true, config.disableIpv6)
        assertEquals(false, config.multiThread)

        // Expand P2P section and toggle Android-default-true flag (lazyP2p default true -> false)
        composeRule.onNodeWithText(p2pHeader).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lazyP2pTitle).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(false, config.lazyP2p)
        assertEquals(1, countModifiedP2pFlags(config))

        // Expand Security section and toggle inverted + default-true flags
        composeRule.onNodeWithText(securityHeader).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(disableEncryptionTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(bindDeviceTitle).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(true, config.disableEncryption)
        assertEquals(false, config.bindDevice)
        assertEquals(2, countModifiedSecurityFlags(config))
    }

    @Test
    fun `EditorSearchResults toggles boolean flag switches and updates NetworkConfig`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val disableUpnpTitle = ctx.getString(R.string.flag_disable_upnp)
        var config by mutableStateOf(NetworkConfig(networkName = "mesh"))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    EditorSearchResults(
                        query = "disable_upnp",
                        config = config,
                        update = { transform -> config = transform(config) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Android default for disableUpnp is true, so toggling once sets it to false
        composeRule.onNodeWithText(disableUpnpTitle).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(false, config.disableUpnp)
        assertEquals(1, countModifiedP2pFlags(config))
    }

    @Test
    fun `BasicTab ExitNodeSwitch shows conflict notice and one-tap clears remote exit nodes`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val conflictNotice = ctx.getString(R.string.editor_exit_node_conflict_basic_notice)
        val clearRemoteAction = ctx.getString(R.string.editor_exit_node_clear_remote_action)

        var config by mutableStateOf(
            NetworkConfig(
                networkName = "mesh",
                enableExitNode = true,
                exitNodes = listOf("10.126.126.1"),
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BasicTab(
                            config = config,
                            update = { transform -> config = transform(config) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(conflictNotice).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(clearRemoteAction).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(config.exitNodes.orEmpty().isEmpty())
        assertEquals(true, config.enableExitNode)
        composeRule.onNodeWithText(conflictNotice).assertDoesNotExist()
    }

    @Test
    fun `AdvancedTab ExitNodesField shows manual-route override notice, conflict notice, and inline invalid error`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val manualRoutesNotice = ctx.getString(R.string.editor_exit_nodes_manual_routes_notice)
        val conflictNotice = ctx.getString(R.string.editor_exit_node_conflict_advanced_notice)
        val disableLocalAction = ctx.getString(R.string.editor_exit_node_disable_local_action)
        val invalidIpMsg = ctx.getString(R.string.editor_err_ip_invalid)

        var config by mutableStateOf(
            NetworkConfig(
                networkName = "mesh",
                enableExitNode = true,
                exitNodes = listOf("10.126.126.1"),
                enableManualRoutes = true,
                routes = listOf("10.147.0.0/16"),
            ),
        )
        var validation by mutableStateOf(EditorValidationCallbacks())

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        AdvancedTab(
                            config = config,
                            update = { transform -> config = transform(config) },
                            validation = validation,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Both manual-route override notice and conflict notice are visible
        composeRule.onNodeWithText(manualRoutesNotice).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(conflictNotice).performScrollTo().assertIsDisplayed()

        // One-tap action turns off local exit node and hides conflict notice
        composeRule.onNodeWithText(disableLocalAction).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(false, config.enableExitNode)
        composeRule.onNodeWithText(conflictNotice).assertDoesNotExist()

        // Disabling manual routes hides the exit-node override notice
        config = config.copy(enableManualRoutes = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(manualRoutesNotice).assertDoesNotExist()

        // List-level EXIT_NODES validation error is displayed inline
        validation = EditorValidationCallbacks(fieldErrors = mapOf(ConfigValidator.EXIT_NODES to invalidIpMsg))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(invalidIpMsg).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `ExitNodesField dialog validator rejects zero IPv4 and IPv6 and accepts valid IPv4`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val invalidIpMsg = ctx.getString(R.string.editor_err_ip_invalid)
        val okLabel = ctx.getString(R.string.common_ok)
        var confirmed: String? = null
        var open by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    if (open) {
                        ListItemEditDialog(
                            title = ctx.getString(R.string.editor_exit_nodes_add),
                            label = ctx.getString(R.string.editor_exit_nodes),
                            initialValue = "",
                            placeholder = "10.126.126.1",
                            quickPrefixes = emptyList(),
                            monospace = true,
                            existingItems = emptyList(),
                            editingIndex = -1,
                            validator = { raw -> if (ConfigValidator.isValidExitNodeIp(raw)) null else invalidIpMsg },
                            onDismiss = {},
                            onConfirm = { confirmed = it },
                            properties = DialogProperties(usePlatformDefaultWidth = false),
                        )
                    }
                }
            }
        }
        composeRule.runOnIdle { open = true }
        composeRule.waitForIdle()

        composeRule.onNode(hasSetTextAction()).performTextReplacement("0.0.0.0")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        assertNull(confirmed)
        composeRule.onNodeWithText(invalidIpMsg).assertIsDisplayed()

        composeRule.onNode(hasSetTextAction()).performTextReplacement("2001:db8::1")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        assertNull(confirmed)
        composeRule.onNodeWithText(invalidIpMsg).assertIsDisplayed()

        composeRule.onNode(hasSetTextAction()).performTextReplacement("10.126.126.1")
        composeRule.onNodeWithText(okLabel).performClick()
        composeRule.waitForIdle()
        assertEquals("10.126.126.1", confirmed)
    }

    @Test
    fun `EditorSearchResults shows exit-node conflict and manual-route override notices with quick-resolve actions`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val basicConflictNotice = ctx.getString(R.string.editor_exit_node_conflict_basic_notice)
        val clearRemoteAction = ctx.getString(R.string.editor_exit_node_clear_remote_action)
        val advancedConflictNotice = ctx.getString(R.string.editor_exit_node_conflict_advanced_notice)
        val disableLocalAction = ctx.getString(R.string.editor_exit_node_disable_local_action)
        val manualRoutesNotice = ctx.getString(R.string.editor_exit_nodes_manual_routes_notice)

        var config by mutableStateOf(
            NetworkConfig(
                networkName = "mesh",
                enableExitNode = true,
                exitNodes = listOf("10.126.126.1"),
                enableManualRoutes = true,
                routes = listOf("10.147.0.0/16"),
            ),
        )

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    EditorSearchResults(
                        query = "exit_node",
                        config = config,
                        update = { transform -> config = transform(config) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Both EnableExitNode and ExitNodes search items show their notices
        composeRule.onNodeWithText(basicConflictNotice).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(manualRoutesNotice).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(advancedConflictNotice).performScrollTo().assertIsDisplayed()

        // Clicking disable local exit node clears both conflict notices
        composeRule.onNodeWithText(disableLocalAction).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(false, config.enableExitNode)
        composeRule.onNodeWithText(basicConflictNotice).assertDoesNotExist()
        composeRule.onNodeWithText(advancedConflictNotice).assertDoesNotExist()

        // Re-enabling local exit node and clicking clear remote exit nodes resolves conflict from Basic item
        config = config.copy(enableExitNode = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(clearRemoteAction).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(config.exitNodes.orEmpty().isEmpty())
        composeRule.onNodeWithText(basicConflictNotice).assertDoesNotExist()
        composeRule.onNodeWithText(advancedConflictNotice).assertDoesNotExist()

        // Emptying routes hides manual-route override notice
        config = config.copy(routes = emptyList())
        composeRule.waitForIdle()
        composeRule.onNodeWithText(manualRoutesNotice).assertDoesNotExist()
    }

    @Test
    fun `NetworkEditorScreen failed save switches to AdvancedTab, auto-scrolls to bottom RecvBpsLimitField, and shows tab error badge`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "bps-autoscroll",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    instanceRecvBpsLimit = -5L,
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = saved.id,
                    onBack = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(EDITOR_SAVE_BUTTON_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        // Starts on Basic tab (0)
        composeRule.onNodeWithTag(editorTabTag(0)).assertIsSelected()

        // Tap Save: should switch to Advanced tab (1), auto-scroll to RecvBpsLimitField, and show badge
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        val bpsRangeErr = app.getString(R.string.number_err_range, "0", Long.MAX_VALUE.toString())
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(bpsRangeErr).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(editorTabTag(1)).assertIsSelected()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(1), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(0), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(2), useUnmergedTree = true).assertDoesNotExist()
        // Without calling performScrollTo(), the bottom field and its error must already be visible in the viewport
        composeRule.onNodeWithText(bpsRangeErr).assertIsDisplayed()
    }

    @Test
    fun `NetworkEditorScreen failed save auto-scrolls to lower PortForwardTab row`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "pf-autoscroll",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8001, dstIp = "10.0.0.1", dstPort = 81),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8002, dstIp = "10.0.0.2", dstPort = 82),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8003, dstIp = "10.0.0.3", dstPort = 83),
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8004, dstIp = "", dstPort = 84),
                        ),
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = saved.id,
                    onBack = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(EDITOR_SAVE_BUTTON_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        val emptyDstIpErr = app.getString(R.string.editor_err_pf_dst_ip_empty)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(emptyDstIpErr).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(editorTabTag(2)).assertIsSelected()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(2), useUnmergedTree = true).assertIsDisplayed()
        // Lower row's error is automatically brought into the visible viewport
        composeRule.onNodeWithText(emptyDstIpErr).assertIsDisplayed()
    }

    @Test
    fun `NetworkEditorScreen failed save while search mode is active exits search, switches tab, and scrolls to invalid field`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "search-autoscroll",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    proxyCidrs = listOf("bad-cidr"),
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = saved.id,
                    onBack = {},
                )
            }
        }

        val searchCd = app.getString(R.string.common_search)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(EDITOR_SAVE_BUTTON_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        // Activate search mode and type a query so PrimaryTabRow hides and EditorSearchResults displays
        composeRule.onNodeWithContentDescription(searchCd).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction() and isFocused()).performTextInput("mtu")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(editorTabTag(0)).assertDoesNotExist()

        // Tap Save while search mode is active
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        val proxyErr = app.getString(R.string.editor_err_proxy_cidr_invalid)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(editorTabTag(1)).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(proxyErr).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // Search mode closed, AdvancedTab selected, badge visible, and ProxyCidrsField scrolled into view
        composeRule.onNodeWithTag(editorTabTag(1)).assertIsSelected()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(1), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(proxyErr).assertIsDisplayed()
    }

    @Test
    fun `NetworkEditorScreen PrimaryTabRow shows accessible per-tab error badges across multiple tabs and clears them when fixed`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val saved =
            NetworksRepository.newNetwork(
                NetworkConfig(
                    networkName = "multi-tab-badges",
                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                    dhcp = false,
                    virtualIpv4 = "",
                    portForwards =
                        listOf(
                            PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8080, dstIp = "", dstPort = 80),
                        ),
                ),
            )
        runBlocking {
            app.container.networksRepository
                .getAll()
                .forEach { app.container.networksRepository.delete(it.id) }
            app.container.networksRepository.save(saved)
        }

        composeRule.setContent {
            EasyTierTheme {
                NetworkEditorScreen(
                    container = app.container,
                    networkId = saved.id,
                    onBack = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(EDITOR_SAVE_BUTTON_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        // Initially no tab error badges exist
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(0), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(1), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(2), useUnmergedTree = true).assertDoesNotExist()

        // Tap Save -> Basic (0) and Port Forward (2) both show badges, Advanced (1) does not
        composeRule.onNodeWithTag(EDITOR_SAVE_BUTTON_TAG).performClick()
        val emptyIpErr = app.getString(R.string.editor_err_virtual_ipv4_empty)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(emptyIpErr).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(editorTabTag(0)).assertIsSelected()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(0), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(1), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(2), useUnmergedTree = true).assertIsDisplayed()

        // Accessible TalkBack content descriptions are set on tabs with errors
        val basicTabTitle = app.getString(R.string.editor_tab_basic)
        val pfTabTitle = "${app.getString(R.string.editor_tab_port_forward)} (1)"
        composeRule
            .onNodeWithContentDescription(app.getString(R.string.editor_tab_error_badge_cd_one, basicTabTitle, 1))
            .assertExists()
        composeRule
            .onNodeWithContentDescription(app.getString(R.string.editor_tab_error_badge_cd_one, pfTabTitle, 1))
            .assertExists()

        // Fixing virtualIpv4 immediately clears Basic tab's error badge while keeping Port Forward's badge
        composeRule.onNodeWithText(app.getString(R.string.editor_virtual_ipv4)).performTextReplacement("10.126.126.1")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(editorTabErrorBadgeTag(0), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(editorTabErrorBadgeTag(2), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `PortForwardTab registers requesters by current field key and cleans them up when rows are deleted`() {
        val registry = EditorFieldBringIntoViewRegistry()
        var config by mutableStateOf(
            NetworkConfig(
                networkName = "pf-registry",
                portForwards =
                    listOf(
                        PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8000, dstIp = "10.0.0.1", dstPort = 80),
                        PortForwardEntry(bindIp = "0.0.0.0", bindPort = 8001, dstIp = "10.0.0.2", dstPort = 81),
                    ),
            ),
        )
        var rowIds by mutableStateOf(listOf(10L, 11L))

        composeRule.setContent {
            EasyTierTheme {
                Box(Modifier.size(width = 400.dp, height = 1200.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PortForwardTab(
                            config = config,
                            update = { transform -> config = transform(config) },
                            validation =
                                EditorValidationCallbacks(
                                    portForwardIds = rowIds,
                                    bringIntoViewRegistry = registry,
                                    onDeletePortForward = { idx ->
                                        config =
                                            config.copy(
                                                portForwards = config.portForwards.toMutableList().apply { removeAt(idx) },
                                            )
                                        rowIds = rowIds.toMutableList().apply { removeAt(idx) }
                                    },
                                ),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            setOf(
                ConfigValidator.pfBindIp(0),
                ConfigValidator.pfBindPort(0),
                ConfigValidator.pfDstIp(0),
                ConfigValidator.pfDstPort(0),
                ConfigValidator.pfBindIp(1),
                ConfigValidator.pfBindPort(1),
                ConfigValidator.pfDstIp(1),
                ConfigValidator.pfDstPort(1),
            ),
            registry.registeredKeys(),
        )

        // Delete row 0: row 1 shifts to index 0 and pf.1.* requesters are cleaned up
        composeRule.runOnIdle {
            config = config.copy(portForwards = config.portForwards.drop(1))
            rowIds = rowIds.drop(1)
        }
        composeRule.waitForIdle()

        assertEquals(
            setOf(
                ConfigValidator.pfBindIp(0),
                ConfigValidator.pfBindPort(0),
                ConfigValidator.pfDstIp(0),
                ConfigValidator.pfDstPort(0),
            ),
            registry.registeredKeys(),
        )
    }
}
