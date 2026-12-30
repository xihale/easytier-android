package com.easytier.android.ui.screens.editor

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.easytier.android.R
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.validation.ConfigValidator
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PortForwardEntry
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.components.CollapsibleCardSection
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.IntField
import com.easytier.android.ui.components.LongField
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.StringListEditor
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.screens.settings.InstalledAppItem
import com.easytier.android.ui.screens.settings.SplitTunnelModeSelector
import com.easytier.android.ui.screens.settings.SplitTunnelVpnOffBanner
import com.easytier.android.ui.screens.settings.countInstalledSelectedApps
import com.easytier.android.ui.screens.settings.formatSplitTunnelSummary
import com.easytier.android.ui.screens.settings.loadInstalledAppsForPackages
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecureWindowEffect
import com.easytier.android.util.toUserMessage

private val PEER_PROTOCOL_PREFIXES = listOf("tcp://", "udp://", "wg://", "ws://", "wss://")
private val LISTENER_PROTOCOL_PREFIXES = listOf("tcp://", "udp://", "wg://", "ws://", "wss://")

private val CardInnerModifier =
    Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp)

/** 保存校验失败时用于按字段 key 滚动至目标控件的 BringIntoViewRequester 注册表。 */
@Stable
internal class EditorFieldBringIntoViewRegistry {
    private val requesters = mutableStateMapOf<String, BringIntoViewRequester>()

    fun register(
        fieldKey: String,
        requester: BringIntoViewRequester,
    ) {
        requesters[fieldKey] = requester
    }

    fun unregister(
        fieldKey: String,
        requester: BringIntoViewRequester,
    ) {
        if (requesters[fieldKey] === requester) {
            requesters.remove(fieldKey)
        }
    }

    operator fun get(fieldKey: String): BringIntoViewRequester? = requesters[fieldKey]

    internal fun registeredKeys(): Set<String> = requesters.keys.toSet()
}

@Composable
internal fun Modifier.editorValidationScrollTarget(
    fieldKey: String,
    registry: EditorFieldBringIntoViewRegistry?,
): Modifier {
    if (registry == null) return this
    val requester = remember { BringIntoViewRequester() }
    DisposableEffect(registry, fieldKey, requester) {
        registry.register(fieldKey, requester)
        onDispose {
            registry.unregister(fieldKey, requester)
        }
    }
    return this.bringIntoViewRequester(requester)
}

/** 集中式表单校验状态与回调，透传至各 Tab 与搜索结果视图。 */
internal data class EditorValidationCallbacks(
    val fieldErrors: Map<String, String> = emptyMap(),
    val rawFieldTexts: Map<String, String> = emptyMap(),
    val portForwardIds: List<Long> = emptyList(),
    val onFieldErrorChange: (fieldKey: String, error: String?) -> Unit = { _, _ -> },
    val onRawFieldTextChange: (fieldKey: String, rawText: String?) -> Unit = { _, _ -> },
    val onDeletePortForward: ((Int) -> Unit)? = null,
    val bringIntoViewRegistry: EditorFieldBringIntoViewRegistry? = null,
)

/** 按网络分应用代理覆写状态与交互回调，透传至高级 Tab 与搜索结果视图。 */
internal data class EditorSplitTunnelState(
    val override: SplitTunnelOverride? = null,
    val globalMode: SplitTunnelMode = SplitTunnelMode.Off,
    val globalApps: Set<String> = emptySet(),
    val vpnEnabled: Boolean = true,
    val conflictingEnabledNetworkNames: List<String> = emptyList(),
    val onSelectMode: (SplitTunnelMode?) -> Unit = {},
    val onOpenPicker: () -> Unit = {},
)

// ---------- Basic 标签 ----------

@Composable
internal fun BasicTab(
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks = EditorValidationCallbacks(),
) {
    SectionHeader(
        stringResource(R.string.editor_section_basic),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NetworkNameField(config.networkName, update, validation)
            NetworkSecretField(config.networkSecret, update)
            PublicServerPrivacyWarning(visible = isUnprotectedPublicServerConfig(config))
        }
    }

    SectionHeader(
        stringResource(R.string.editor_section_address),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 4.dp)) {
            DhcpControl(
                dhcp = config.dhcp,
                isStandalone = config.networkingMethod == NetworkingMethod.Standalone,
                virtualIpv4 = config.virtualIpv4,
                networkLength = config.networkLength,
                update = update,
                showDividerWhenExpanded = false,
                validation = validation,
            )
        }
    }

    SectionHeader(
        stringResource(R.string.editor_section_networking),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NetworkingMethodControl(config.networkingMethod, update)
            AnimatedContent(
                targetState = config.networkingMethod,
                transitionSpec = {
                    fadeIn(tween(180, easing = FastOutSlowInEasing)) togetherWith
                        fadeOut(tween(120))
                },
                label = "networkingMethodInput",
            ) { method ->
                when (method) {
                    NetworkingMethod.PublicServer -> {
                        PublicServerField(
                            publicServerUrl = config.publicServerUrl,
                            update = update,
                            error = validation.fieldErrors[ConfigValidator.PUBLIC_SERVER_URL],
                            modifier =
                                Modifier.editorValidationScrollTarget(
                                    ConfigValidator.PUBLIC_SERVER_URL,
                                    validation.bringIntoViewRegistry,
                                ),
                        )
                    }

                    NetworkingMethod.Manual -> {
                        PeerUrlsField(config.peerUrls, update, validation)
                    }

                    NetworkingMethod.Standalone -> {
                        Text(
                            stringResource(R.string.editor_standalone_desc),
                            modifier = CardInnerModifier,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    SectionHeader(
        stringResource(R.string.editor_section_runtime),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 4.dp)) {
            ExitNodeSwitch(
                enableExitNode = config.enableExitNode,
                hasRemoteExitNodes = config.exitNodes.orEmpty().any { it.isNotBlank() },
                update = update,
                validation = validation,
            )
        }
    }
}

// ---------- Advanced 标签 ----------

@Composable
internal fun AdvancedTab(
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks = EditorValidationCallbacks(),
    splitTunnel: EditorSplitTunnelState = EditorSplitTunnelState(),
    focusMagicDns: Boolean = false,
    onMagicDnsFocused: () -> Unit = {},
) {
    var expandP2p by rememberSaveable { mutableStateOf(false) }
    var expandTransport by rememberSaveable { mutableStateOf(false) }
    var expandSecurity by rememberSaveable { mutableStateOf(false) }
    val magicDnsBringIntoViewRequester = remember { BringIntoViewRequester() }
    var magicDnsPlaced by remember { mutableStateOf(false) }
    val currentOnMagicDnsFocused by rememberUpdatedState(onMagicDnsFocused)
    val effectiveDnsZone =
        remember(config.tldDnsZone, config.networkName) {
            TomlGenerator.effectiveDnsZone(config)
        }

    LaunchedEffect(focusMagicDns, magicDnsPlaced) {
        if (focusMagicDns && magicDnsPlaced) {
            magicDnsBringIntoViewRequester.bringIntoView()
            currentOnMagicDnsFocused()
        }
    }

    SectionHeader(
        stringResource(R.string.settings_split_tunnel),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    SplitTunnelEditorSection(splitTunnel)

    SectionHeader(
        stringResource(R.string.editor_section_details),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HostnameField(config.hostname, update)
            DevNameField(config.devName, update)
            MtuField(config.mtu, update, validation)
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupedSection {
        Column(Modifier.padding(vertical = 10.dp)) {
            ListenerUrlsField(config.listenerUrls, update, validation)
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupedSection(
        modifier =
            Modifier
                .bringIntoViewRequester(magicDnsBringIntoViewRequester)
                .onPlaced { magicDnsPlaced = true },
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            MagicDnsControl(
                enableMagicDns = config.enableMagicDns,
                tldDnsZone = config.tldDnsZone,
                networkName = config.networkName,
                effectiveDnsZone = effectiveDnsZone,
                update = update,
            )
        }
    }

    SectionHeader(
        stringResource(R.string.editor_section_common_flags),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 4.dp)) {
            COMMON_FLAG_SETTINGS.forEach { meta ->
                BooleanFlagSwitch(meta, config, update)
            }
        }
    }

    SectionHeader(
        stringResource(R.string.editor_section_flags),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    CollapsibleCardSection(
        title = stringResource(R.string.editor_section_p2p),
        expanded = expandP2p,
        onToggle = { expandP2p = !expandP2p },
        modifiedCount = countModifiedP2pFlags(config),
    ) {
        P2P_FLAG_SETTINGS.forEach { meta ->
            BooleanFlagSwitch(meta, config, update)
        }
    }

    Spacer(Modifier.height(10.dp))
    CollapsibleCardSection(
        title = stringResource(R.string.editor_section_transport),
        expanded = expandTransport,
        onToggle = { expandTransport = !expandTransport },
        modifiedCount = countModifiedTransportFlags(config),
    ) {
        TRANSPORT_FLAG_SETTINGS.forEach { meta ->
            BooleanFlagSwitch(meta, config, update)
        }
    }

    Spacer(Modifier.height(10.dp))
    CollapsibleCardSection(
        title = stringResource(R.string.editor_section_security),
        expanded = expandSecurity,
        onToggle = { expandSecurity = !expandSecurity },
        modifiedCount = countModifiedSecurityFlags(config),
    ) {
        SECURITY_FLAG_SETTINGS.forEach { meta ->
            BooleanFlagSwitch(meta, config, update)
        }
    }

    SectionHeader(
        stringResource(R.string.editor_section_routes),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    val manualRoutesActive = config.enableManualRoutes == true && !config.routes.isNullOrEmpty()
    GroupedSection {
        Column(Modifier.padding(vertical = 4.dp)) {
            ManualRoutesControl(config.enableManualRoutes, config.routes, update, validation)
            PeerSubnetsControl(
                acceptPeerSubnets = config.acceptPeerSubnets,
                excludedPeerSubnets = config.excludedPeerSubnets,
                manualRoutesActive = manualRoutesActive,
                update = update,
                validation = validation,
            )
            RelayWhitelistControl(config.enableRelayNetworkWhitelist, config.relayNetworkWhitelist, update, validation)
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupedSection {
        Column(Modifier.padding(vertical = 10.dp)) {
            ProxyCidrsField(config.proxyCidrs, update, validation)
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupedSection {
        Column(Modifier.padding(vertical = 10.dp)) {
            ExitNodesField(
                exitNodes = config.exitNodes,
                enableExitNode = config.enableExitNode == true,
                manualRoutesActive = manualRoutesActive,
                update = update,
                validation = validation,
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupedSection {
        Column(Modifier.padding(vertical = 14.dp)) {
            RecvBpsLimitField(config.instanceRecvBpsLimit, update, validation)
        }
    }
}

// ---------- Port Forward 标签 ----------

@Composable
internal fun PortForwardTab(
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks = EditorValidationCallbacks(),
) {
    SectionHeader(
        stringResource(R.string.editor_section_pf),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    Text(
        stringResource(R.string.editor_pf_desc),
        modifier = Modifier.padding(horizontal = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))

    PortForwardsControl(config.portForwards, update, validation)
}

// ---------- 跨 Tab 即时搜索结果 ----------

@Composable
internal fun EditorSearchResults(
    query: String,
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks = EditorValidationCallbacks(),
    splitTunnel: EditorSplitTunnelState = EditorSplitTunnelState(),
) {
    val resources = LocalResources.current
    val staticHaystacks =
        remember(resources) {
            ALL_EDITOR_SETTINGS.associate { meta ->
                val title = resources.getString(meta.titleRes)
                val subtitle = meta.subtitleRes?.let { resources.getString(it) }.orEmpty()
                meta.id to "$title $subtitle".lowercase()
            }
        }
    val matches =
        remember(query, staticHaystacks) {
            filterEditorSettings(query, config) { meta ->
                staticHaystacks[meta.id].orEmpty()
            }
        }

    if (matches.isEmpty()) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(bottom = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            EmptyState(
                icon = Icons.Filled.Search,
                title = stringResource(R.string.editor_search_empty_title),
                hint = stringResource(R.string.editor_search_empty_hint),
            )
        }
        return
    }

    val grouped = remember(matches) { matches.groupBy { it.category } }
    val scrollState = rememberScrollState()

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        grouped.forEach { (category, metas) ->
            val tabLabel =
                stringResource(
                    when (category.tabIndex) {
                        0 -> R.string.editor_tab_basic
                        1 -> R.string.editor_tab_advanced
                        else -> R.string.editor_tab_port_forward
                    },
                )
            SectionHeader(
                title = stringResource(category.titleRes),
                modifier = Modifier.padding(horizontal = 4.dp),
                trailing = {
                    PillBadge(
                        text = tabLabel,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            if (category == EditorCategory.PortForward) {
                PortForwardsControl(config.portForwards, update, validation)
            } else if (category == EditorCategory.SplitTunnel) {
                SplitTunnelEditorSection(splitTunnel)
            } else {
                GroupedSection {
                    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        metas.forEach { meta ->
                            RenderSearchSettingItem(meta, config, update, validation, splitTunnel)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun RenderSearchSettingItem(
    meta: EditorSettingMeta,
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
    splitTunnel: EditorSplitTunnelState,
) {
    if (meta.booleanFlag != null) {
        BooleanFlagSwitch(meta, config, update)
        return
    }
    when (meta.id) {
        EditorSettingId.NetworkName -> {
            NetworkNameField(config.networkName, update, validation)
        }

        EditorSettingId.NetworkSecret -> {
            NetworkSecretField(config.networkSecret, update)
        }

        EditorSettingId.Dhcp -> {
            DhcpControl(
                dhcp = config.dhcp,
                isStandalone = config.networkingMethod == NetworkingMethod.Standalone,
                virtualIpv4 = config.virtualIpv4,
                networkLength = config.networkLength,
                update = update,
                showDividerWhenExpanded = false,
                validation = validation,
            )
        }

        EditorSettingId.VirtualIpv4 -> {
            VirtualIpv4Fields(config.virtualIpv4, config.networkLength, update, validation)
        }

        EditorSettingId.NetworkingMethod -> {
            NetworkingMethodControl(config.networkingMethod, update)
        }

        EditorSettingId.PublicServerUrl -> {
            PublicServerField(
                publicServerUrl = config.publicServerUrl,
                update = update,
                error = validation.fieldErrors[ConfigValidator.PUBLIC_SERVER_URL],
            )
        }

        EditorSettingId.PeerUrls -> {
            PeerUrlsField(config.peerUrls, update, validation)
        }

        EditorSettingId.EnableExitNode -> {
            ExitNodeSwitch(
                enableExitNode = config.enableExitNode,
                hasRemoteExitNodes = config.exitNodes.orEmpty().any { it.isNotBlank() },
                update = update,
            )
        }

        EditorSettingId.SplitTunnel -> {
            SplitTunnelEditorSection(splitTunnel)
        }

        EditorSettingId.Hostname -> {
            HostnameField(config.hostname, update)
        }

        EditorSettingId.DevName -> {
            DevNameField(config.devName, update)
        }

        EditorSettingId.Mtu -> {
            MtuField(config.mtu, update, validation)
        }

        EditorSettingId.ListenerUrls -> {
            ListenerUrlsField(config.listenerUrls, update, validation)
        }

        EditorSettingId.MagicDns -> {
            val effectiveDnsZone =
                remember(config.tldDnsZone, config.networkName) {
                    TomlGenerator.effectiveDnsZone(config)
                }
            MagicDnsControl(
                enableMagicDns = config.enableMagicDns,
                tldDnsZone = config.tldDnsZone,
                networkName = config.networkName,
                effectiveDnsZone = effectiveDnsZone,
                update = update,
            )
        }

        EditorSettingId.DnsZone -> {
            val effectiveDnsZone =
                remember(config.tldDnsZone, config.networkName) {
                    TomlGenerator.effectiveDnsZone(config)
                }
            DnsZoneField(config.tldDnsZone, config.networkName, effectiveDnsZone, update)
        }

        EditorSettingId.ProxyCidrs -> {
            ProxyCidrsField(config.proxyCidrs, update, validation)
        }

        EditorSettingId.ManualRoutes -> {
            ManualRoutesControl(config.enableManualRoutes, config.routes, update, validation)
        }

        EditorSettingId.AcceptPeerSubnets -> {
            AcceptPeerSubnetsSwitch(
                acceptPeerSubnets = config.acceptPeerSubnets,
                manualRoutesActive = config.enableManualRoutes == true && !config.routes.isNullOrEmpty(),
                update = update,
            )
        }

        EditorSettingId.ExcludedPeerSubnets -> {
            ExcludedPeerSubnetsField(
                excludedPeerSubnets = config.excludedPeerSubnets,
                manualRoutesActive = config.enableManualRoutes == true && !config.routes.isNullOrEmpty(),
                update = update,
                validation = validation,
            )
        }

        EditorSettingId.RelayWhitelist -> {
            RelayWhitelistControl(
                config.enableRelayNetworkWhitelist,
                config.relayNetworkWhitelist,
                update,
                validation,
            )
        }

        EditorSettingId.ExitNodes -> {
            ExitNodesField(
                exitNodes = config.exitNodes,
                enableExitNode = config.enableExitNode == true,
                manualRoutesActive = config.enableManualRoutes == true && !config.routes.isNullOrEmpty(),
                update = update,
                validation = validation,
            )
        }

        EditorSettingId.RecvBpsLimit -> {
            RecvBpsLimitField(config.instanceRecvBpsLimit, update, validation)
        }

        EditorSettingId.PortForwards -> {
            PortForwardsControl(config.portForwards, update, validation)
        }

        else -> {}
    }
}

// ---------- 可复用原子控件 ----------

private const val MAX_PREVIEW_APPS = 3

@Composable
internal fun SplitTunnelEditorSection(
    state: EditorSplitTunnelState,
    installedAppsLoader: suspend (Context, Collection<String>) -> List<InstalledAppItem> =
        ::loadInstalledAppsForPackages,
) {
    val context = LocalContext.current
    val currentMode = state.override?.mode
    val selectedAppSet = state.override?.apps.orEmpty()
    val selectedApps = remember(selectedAppSet) { selectedAppSet.sorted() }
    val previewPackages = remember(selectedApps) { selectedApps.take(MAX_PREVIEW_APPS) }
    val globalSummary = formatSplitTunnelSummary(state.globalMode, state.globalApps.size)
    var installedSelectedApps by remember { mutableStateOf<List<InstalledAppItem>?>(null) }

    LaunchedEffect(context, selectedApps, installedAppsLoader) {
        installedSelectedApps =
            if (selectedApps.isEmpty()) {
                emptyList()
            } else {
                installedAppsLoader(context, selectedApps)
            }
    }

    val displayedSelectedCount =
        remember(selectedAppSet, installedSelectedApps) {
            countInstalledSelectedApps(
                selectedPackages = selectedAppSet,
                installedApps = installedSelectedApps,
            )
        }
    val installedLabels =
        remember(installedSelectedApps) {
            installedSelectedApps.orEmpty().associate { it.packageName to it.label }
        }

    SplitTunnelVpnOffBanner(visible = !state.vpnEnabled)

    GroupedSection {
        SplitTunnelModeSelector(
            mode = currentMode,
            allowUseGlobalDefault = true,
            globalDefaultSummary = globalSummary,
            useShortDescriptions = true,
            onSelectMode = state.onSelectMode,
        )

        AnimatedVisibility(
            visible = currentMode == SplitTunnelMode.Exclude || currentMode == SplitTunnelMode.Include,
            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
        ) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = state.onOpenPicker)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.split_tunnel_selected_apps),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text =
                                pluralStringResource(
                                    R.plurals.split_tunnel_apps_count,
                                    displayedSelectedCount,
                                    displayedSelectedCount,
                                ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp),
                        )
                        Text(
                            text = stringResource(R.string.split_tunnel_choose_apps),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (currentMode == SplitTunnelMode.Include && selectedApps.isEmpty()) {
                    Surface(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.split_tunnel_include_empty_warn),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else if (selectedApps.isNotEmpty()) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable(onClick = state.onOpenPicker)
                                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        previewPackages.forEachIndexed { idx, pkg ->
                            val label =
                                installedLabels[pkg]?.takeUnless { it.isBlank() || it == pkg }
                                    ?: pkg.substringAfterLast('.')
                            val initial = label.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                            val (badgeBg, badgeFg) =
                                when (idx % 3) {
                                    0 -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                                    1 -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurface
                                }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(badgeBg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = initial,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeFg,
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = pkg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (selectedApps.size > MAX_PREVIEW_APPS) {
                            Text(
                                text = stringResource(R.string.split_tunnel_more_apps, selectedApps.size - MAX_PREVIEW_APPS),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.conflictingEnabledNetworkNames.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text =
                    stringResource(
                        R.string.split_tunnel_multi_network_notice,
                        state.conflictingEnabledNetworkNames.joinToString(", "),
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }

    Text(
        text = stringResource(R.string.split_tunnel_self_excluded_footnote),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

@Composable
private fun NetworkNameField(
    networkName: String,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val error = validation.fieldErrors[ConfigValidator.NETWORK_NAME]
    OutlinedTextField(
        value = networkName,
        onValueChange = { v -> update { it.copy(networkName = v) } },
        label = { Text(stringResource(R.string.editor_name)) },
        isError = error != null,
        supportingText = error?.let { msg -> { Text(msg) } },
        singleLine = true,
        modifier =
            CardInnerModifier.editorValidationScrollTarget(
                ConfigValidator.NETWORK_NAME,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
internal fun NetworkSecretField(
    networkSecret: String?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val secretAuthenticator = LocalSecretAuthenticator.current
    val haptics = rememberHaptics()
    var showSecret by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    val textState = rememberTextFieldState(initialText = networkSecret.orEmpty())
    val currentSecret by rememberUpdatedState(networkSecret)
    val currentUpdate by rememberUpdatedState(update)
    val hideLabel = stringResource(R.string.editor_hide)
    val showLabel = stringResource(R.string.editor_show)
    val generateLabel = stringResource(R.string.editor_secret_generate)
    val authTitle = stringResource(R.string.biometric_reveal_secret_title)
    val authSubtitle = stringResource(R.string.biometric_reveal_secret_subtitle)

    LaunchedEffect(networkSecret) {
        val target = networkSecret.orEmpty()
        if (textState.text.toString() != target) {
            textState.setTextAndPlaceCursorAtEnd(target)
        }
    }
    LaunchedEffect(textState) {
        snapshotFlow { textState.text.toString() }.collect { text ->
            val mapped = text.ifBlank { null }
            if (mapped != currentSecret) {
                authError = null
                currentUpdate { it.copy(networkSecret = mapped) }
            }
        }
    }

    SecureWindowEffect(
        enabled = showSecret,
        onStop = { showSecret = false },
    )

    OutlinedSecureTextField(
        state = textState,
        label = { Text(stringResource(R.string.editor_secret)) },
        placeholder = { Text(stringResource(R.string.editor_secret_hint)) },
        isError = authError != null,
        supportingText = authError?.let { msg -> { Text(msg) } },
        textObfuscationMode =
            if (showSecret) {
                TextObfuscationMode.Visible
            } else {
                TextObfuscationMode.Hidden
            },
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        val generated = generateNetworkSecret()
                        showSecret = false
                        authError = null
                        textState.setTextAndPlaceCursorAtEnd(generated)
                        currentUpdate { it.copy(networkSecret = generated) }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = generateLabel,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = {
                        authError = null
                        if (showSecret) {
                            showSecret = false
                        } else if (networkSecret.isNullOrEmpty()) {
                            showSecret = true
                        } else {
                            secretAuthenticator.authenticate(
                                context = context,
                                title = authTitle,
                                subtitle = authSubtitle,
                                onAuthenticated = {
                                    authError = null
                                    showSecret = true
                                },
                                onCancelledOrFailed = { failure ->
                                    val message = failure.toUserMessage(resources)
                                    if (message != null) {
                                        haptics.reject()
                                        authError = message
                                    }
                                },
                            )
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (showSecret) AppIcons.Visibility else AppIcons.VisibilityOff,
                        contentDescription = if (showSecret) hideLabel else showLabel,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        modifier = CardInnerModifier,
    )
}

internal const val EDITOR_PUBLIC_PRIVACY_WARNING_TAG = "editor_public_server_privacy_warning"

@Composable
private fun PublicServerPrivacyWarning(visible: Boolean) {
    val statusColors = LocalStatusColors.current
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
    ) {
        Surface(
            color = statusColors.warningContainer,
            shape = RoundedCornerShape(12.dp),
            modifier =
                CardInnerModifier
                    .testTag(EDITOR_PUBLIC_PRIVACY_WARNING_TAG),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = AppIcons.GppMaybe,
                    contentDescription = null,
                    tint = statusColors.onWarningContainer,
                    modifier = Modifier.padding(top = 1.dp).size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.editor_public_privacy_warning_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColors.onWarningContainer,
                    )
                    Text(
                        text = stringResource(R.string.editor_public_privacy_warning_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColors.onWarningContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun DhcpControl(
    dhcp: Boolean,
    isStandalone: Boolean,
    virtualIpv4: String?,
    networkLength: Int,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    showDividerWhenExpanded: Boolean,
    validation: EditorValidationCallbacks,
) {
    Column(
        Modifier.editorValidationScrollTarget(
            ConfigValidator.DHCP,
            validation.bringIntoViewRegistry,
        ),
    ) {
        SwitchRow(
            title = stringResource(R.string.editor_dhcp),
            subtitle = stringResource(R.string.editor_dhcp_subtitle),
            checked = dhcp,
            onCheckedChange = { v -> update { it.copy(dhcp = v) } },
        )
        AnimatedVisibility(
            visible = dhcp && isStandalone,
            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    stringResource(R.string.editor_standalone_dhcp_warn),
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
    AnimatedVisibility(
        visible = !dhcp,
        enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
    ) {
        Column {
            if (showDividerWhenExpanded) {
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
            VirtualIpv4Fields(virtualIpv4, networkLength, update, validation)
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun VirtualIpv4Fields(
    virtualIpv4: String?,
    networkLength: Int,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val prefixLenLabel = stringResource(R.string.editor_prefix_len)
    val ipError = validation.fieldErrors[ConfigValidator.VIRTUAL_IPV4]
    Row(
        CardInnerModifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = virtualIpv4 ?: "",
            onValueChange = { v -> update { it.copy(virtualIpv4 = v) } },
            label = { Text(stringResource(R.string.editor_virtual_ipv4)) },
            placeholder = { Text("10.126.126.1") },
            isError = ipError != null,
            supportingText = ipError?.let { msg -> { Text(msg) } },
            textStyle =
                MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
            singleLine = true,
            modifier =
                Modifier
                    .weight(2f)
                    .editorValidationScrollTarget(
                        ConfigValidator.VIRTUAL_IPV4,
                        validation.bringIntoViewRegistry,
                    ),
        )
        IntField(
            value = networkLength,
            onValueChange = { v -> update { it.copy(networkLength = v ?: 24) } },
            label = prefixLenLabel,
            range = ConfigValidator.PREFIX_LEN_MIN..ConfigValidator.PREFIX_LEN_MAX,
            allowEmpty = false,
            fieldKey = ConfigValidator.NETWORK_LENGTH,
            externalError = validation.fieldErrors[ConfigValidator.NETWORK_LENGTH],
            rawText = validation.rawFieldTexts[ConfigValidator.NETWORK_LENGTH],
            onRawTextChange = { raw -> validation.onRawFieldTextChange(ConfigValidator.NETWORK_LENGTH, raw) },
            onErrorChange = { err -> validation.onFieldErrorChange(ConfigValidator.NETWORK_LENGTH, err) },
            modifier =
                Modifier
                    .weight(1f)
                    .editorValidationScrollTarget(
                        ConfigValidator.NETWORK_LENGTH,
                        validation.bringIntoViewRegistry,
                    ),
        )
    }
}

@Composable
private fun NetworkingMethodControl(
    networkingMethod: NetworkingMethod,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(CardInnerModifier) {
        NetworkingMethod.entries.forEachIndexed { i, method ->
            SegmentedButton(
                selected = networkingMethod == method,
                onClick = { update { it.copy(networkingMethod = method) } },
                shape = SegmentedButtonDefaults.itemShape(i, NetworkingMethod.entries.size),
            ) {
                Text(stringResource(method.labelRes), maxLines = 1)
            }
        }
    }
}

@Composable
internal fun PublicServerField(
    publicServerUrl: String?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    error: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(CardInnerModifier.then(modifier)) {
        OutlinedTextField(
            value = publicServerUrl ?: "",
            onValueChange = { v -> update { it.copy(publicServerUrl = v) } },
            label = { Text(stringResource(R.string.editor_public_server_url)) },
            placeholder = { Text(NetworkConfig.OFFICIAL_PUBLIC_SERVER) },
            isError = error != null,
            supportingText = error?.let { msg -> { Text(msg) } },
            textStyle =
                MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (publicServerUrl?.trim() != NetworkConfig.OFFICIAL_PUBLIC_SERVER) {
            TextButton(
                onClick = { update { it.copy(publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER) } },
                modifier = Modifier.padding(top = 2.dp),
            ) {
                Text(stringResource(R.string.editor_use_official_server))
            }
        }
    }
}

@Composable
private fun PeerUrlsField(
    peerUrls: List<String>,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidPeerMsg = stringResource(R.string.editor_err_peer_url_invalid)
    StringListEditor(
        label = stringResource(R.string.editor_initial_peers),
        items = peerUrls,
        onChange = { list -> update { it.copy(peerUrls = list) } },
        placeholder = "tcp://203.0.113.10:11010",
        emptyHint = stringResource(R.string.editor_peers_empty),
        addButtonText = stringResource(R.string.editor_peers_add),
        quickPrefixes = PEER_PROTOCOL_PREFIXES,
        validator = { raw -> if (ConfigValidator.isValidUri(raw)) null else invalidPeerMsg },
        embedded = true,
        error = validation.fieldErrors[ConfigValidator.PEER_URLS],
        modifier =
            CardInnerModifier.editorValidationScrollTarget(
                ConfigValidator.PEER_URLS,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun ExitNodeConflictNotice(
    visible: Boolean,
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
        exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(12.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Column(
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                TextButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(
                        text = actionLabel,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExitNodeSwitch(
    enableExitNode: Boolean?,
    hasRemoteExitNodes: Boolean,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks = EditorValidationCallbacks(),
) {
    Column(
        Modifier.editorValidationScrollTarget(
            ConfigValidator.ENABLE_EXIT_NODE,
            validation.bringIntoViewRegistry,
        ),
    ) {
        SwitchRow(
            title = stringResource(R.string.editor_exit_node),
            subtitle = stringResource(R.string.editor_exit_node_subtitle),
            checked = enableExitNode ?: false,
            onCheckedChange = { v -> update { it.copy(enableExitNode = v) } },
        )
        ExitNodeConflictNotice(
            visible = enableExitNode == true && hasRemoteExitNodes,
            message = stringResource(R.string.editor_exit_node_conflict_basic_notice),
            actionLabel = stringResource(R.string.editor_exit_node_clear_remote_action),
            onAction = { update { it.copy(exitNodes = emptyList()) } },
        )
    }
}

@Composable
private fun HostnameField(
    hostname: String?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    OutlinedTextField(
        value = hostname ?: "",
        onValueChange = { v -> update { it.copy(hostname = v.ifBlank { null }) } },
        label = { Text(stringResource(R.string.editor_hostname)) },
        singleLine = true,
        modifier = CardInnerModifier,
    )
}

@Composable
private fun DevNameField(
    devName: String?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    OutlinedTextField(
        value = devName ?: "",
        onValueChange = { v -> update { it.copy(devName = v.ifBlank { null }) } },
        label = { Text(stringResource(R.string.editor_dev_name)) },
        singleLine = true,
        modifier = CardInnerModifier,
    )
}

@Composable
private fun MtuField(
    mtu: Int?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    IntField(
        value = mtu,
        onValueChange = { v -> update { it.copy(mtu = v) } },
        label = stringResource(R.string.editor_mtu),
        range = ConfigValidator.MTU_MIN..ConfigValidator.MTU_MAX,
        supporting = stringResource(R.string.editor_mtu_support),
        allowEmpty = true,
        fieldKey = ConfigValidator.MTU,
        externalError = validation.fieldErrors[ConfigValidator.MTU],
        rawText = validation.rawFieldTexts[ConfigValidator.MTU],
        onRawTextChange = { raw -> validation.onRawFieldTextChange(ConfigValidator.MTU, raw) },
        onErrorChange = { err -> validation.onFieldErrorChange(ConfigValidator.MTU, err) },
        modifier =
            CardInnerModifier.editorValidationScrollTarget(
                ConfigValidator.MTU,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun ListenerUrlsField(
    listenerUrls: List<String>,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidListenerMsg = stringResource(R.string.editor_err_listener_url_invalid)
    StringListEditor(
        label = stringResource(R.string.editor_listeners),
        items = listenerUrls,
        onChange = { list -> update { it.copy(listenerUrls = list) } },
        placeholder = "tcp://0.0.0.0:11010",
        emptyHint = stringResource(R.string.editor_listeners_empty),
        addButtonText = stringResource(R.string.editor_listeners_add),
        quickPrefixes = LISTENER_PROTOCOL_PREFIXES,
        validator = { raw -> if (ConfigValidator.isValidUri(raw)) null else invalidListenerMsg },
        embedded = true,
        error = validation.fieldErrors[ConfigValidator.LISTENER_URLS],
        modifier =
            CardInnerModifier.editorValidationScrollTarget(
                ConfigValidator.LISTENER_URLS,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun MagicDnsControl(
    enableMagicDns: Boolean,
    tldDnsZone: String?,
    networkName: String,
    effectiveDnsZone: String,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    SwitchRow(
        title = stringResource(R.string.flag_magic_dns),
        subtitle = stringResource(R.string.flag_magic_dns_subtitle),
        checked = enableMagicDns,
        onCheckedChange = { v -> update { it.copy(enableMagicDns = v) } },
    )
    AnimatedVisibility(
        visible = enableMagicDns,
        enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
    ) {
        Column {
            Spacer(Modifier.height(8.dp))
            DnsZoneField(tldDnsZone, networkName, effectiveDnsZone, update)
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DnsZoneField(
    tldDnsZone: String?,
    networkName: String,
    effectiveDnsZone: String,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    OutlinedTextField(
        value = tldDnsZone ?: "",
        onValueChange = { v -> update { it.copy(tldDnsZone = v.trim().ifBlank { null }) } },
        label = { Text(stringResource(R.string.editor_dns_zone)) },
        placeholder = { Text(networkName) },
        supportingText = {
            Text(stringResource(R.string.editor_dns_zone_support, effectiveDnsZone))
        },
        singleLine = true,
        modifier = CardInnerModifier,
    )
}

@Composable
private fun BooleanFlagSwitch(
    meta: EditorSettingMeta,
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    val descriptor = requireNotNull(meta.booleanFlag) { "Missing booleanFlag for ${meta.id}" }
    SwitchRow(
        title = stringResource(meta.titleRes),
        subtitle = meta.subtitleRes?.let { stringResource(it) },
        checked = descriptor.read(config) ?: descriptor.uiDefault,
    ) { v -> update { descriptor.write(it, v) } }
}

@Composable
private fun ToggleableStringListControl(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    listLabel: String,
    items: List<String>,
    onItemsChange: (List<String>) -> Unit,
    placeholder: String,
    emptyHint: String,
    addButtonText: String,
    validator: (String) -> String?,
    error: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        SwitchRow(
            title = title,
            subtitle = subtitle,
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
        AnimatedVisibility(
            visible = checked,
            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
        ) {
            StringListEditor(
                label = listLabel,
                items = items,
                onChange = onItemsChange,
                placeholder = placeholder,
                emptyHint = emptyHint,
                addButtonText = addButtonText,
                validator = validator,
                embedded = true,
                error = error,
                modifier = CardInnerModifier.padding(top = 4.dp, bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun ProxyCidrsField(
    proxyCidrs: List<String>,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidProxyCidrMsg = stringResource(R.string.editor_err_proxy_cidr_invalid)
    StringListEditor(
        label = stringResource(R.string.editor_proxy_cidrs),
        items = proxyCidrs,
        onChange = { list -> update { it.copy(proxyCidrs = list) } },
        placeholder = "10.0.0.0/24",
        emptyHint = stringResource(R.string.editor_proxy_cidrs_empty),
        addButtonText = stringResource(R.string.editor_proxy_cidrs_add),
        validator = { raw -> if (ConfigValidator.isValidProxyCidr(raw)) null else invalidProxyCidrMsg },
        embedded = true,
        error = validation.fieldErrors[ConfigValidator.PROXY_CIDRS],
        modifier =
            CardInnerModifier.editorValidationScrollTarget(
                ConfigValidator.PROXY_CIDRS,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun ManualRoutesControl(
    enableManualRoutes: Boolean?,
    routes: List<String>?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidCidrMsg = stringResource(R.string.editor_err_cidr_invalid)
    ToggleableStringListControl(
        title = stringResource(R.string.flag_manual_routes),
        subtitle = stringResource(R.string.flag_manual_routes_subtitle),
        checked = enableManualRoutes ?: false,
        onCheckedChange = { v -> update { it.copy(enableManualRoutes = v) } },
        listLabel = stringResource(R.string.editor_route_table),
        items = routes ?: emptyList(),
        onItemsChange = { list -> update { it.copy(routes = list) } },
        placeholder = "10.147.0.0/16",
        emptyHint = stringResource(R.string.editor_routes_empty),
        addButtonText = stringResource(R.string.editor_routes_add),
        validator = { raw -> if (ConfigValidator.isValidCidr(raw)) null else invalidCidrMsg },
        error = validation.fieldErrors[ConfigValidator.ROUTES],
        modifier =
            Modifier.editorValidationScrollTarget(
                ConfigValidator.ROUTES,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun ManualRoutesOverrideNotice(
    visible: Boolean,
    @StringRes messageRes: Int = R.string.editor_peer_subnets_manual_routes_notice,
) {
    val statusColors = LocalStatusColors.current
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
    ) {
        Surface(
            color = statusColors.warningContainer,
            shape = RoundedCornerShape(12.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodySmall,
                color = statusColors.onWarningContainer,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun PeerSubnetsControl(
    acceptPeerSubnets: Boolean,
    excludedPeerSubnets: List<String>,
    manualRoutesActive: Boolean,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidExcludedSubnetMsg = stringResource(R.string.editor_err_excluded_peer_subnet_invalid)
    Column {
        ManualRoutesOverrideNotice(visible = manualRoutesActive)
        ToggleableStringListControl(
            title = stringResource(R.string.editor_accept_peer_subnets),
            subtitle = stringResource(R.string.editor_accept_peer_subnets_subtitle),
            checked = acceptPeerSubnets,
            onCheckedChange = { v -> update { it.copy(acceptPeerSubnets = v) } },
            listLabel = stringResource(R.string.editor_excluded_peer_subnets),
            items = excludedPeerSubnets,
            onItemsChange = { list -> update { it.copy(excludedPeerSubnets = list) } },
            placeholder = "192.168.1.0/24",
            emptyHint = stringResource(R.string.editor_excluded_peer_subnets_empty),
            addButtonText = stringResource(R.string.editor_excluded_peer_subnets_add),
            validator = { raw -> if (ConfigValidator.isValidExcludedPeerSubnet(raw)) null else invalidExcludedSubnetMsg },
            error = validation.fieldErrors[ConfigValidator.EXCLUDED_PEER_SUBNETS],
            modifier =
                Modifier.editorValidationScrollTarget(
                    ConfigValidator.EXCLUDED_PEER_SUBNETS,
                    validation.bringIntoViewRegistry,
                ),
        )
    }
}

@Composable
private fun AcceptPeerSubnetsSwitch(
    acceptPeerSubnets: Boolean,
    manualRoutesActive: Boolean,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    Column {
        ManualRoutesOverrideNotice(visible = manualRoutesActive)
        SwitchRow(
            title = stringResource(R.string.editor_accept_peer_subnets),
            subtitle = stringResource(R.string.editor_accept_peer_subnets_subtitle),
            checked = acceptPeerSubnets,
            onCheckedChange = { v -> update { it.copy(acceptPeerSubnets = v) } },
        )
    }
}

@Composable
private fun ExcludedPeerSubnetsField(
    excludedPeerSubnets: List<String>,
    manualRoutesActive: Boolean,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidExcludedSubnetMsg = stringResource(R.string.editor_err_excluded_peer_subnet_invalid)
    Column {
        ManualRoutesOverrideNotice(visible = manualRoutesActive)
        StringListEditor(
            label = stringResource(R.string.editor_excluded_peer_subnets),
            items = excludedPeerSubnets,
            onChange = { list -> update { it.copy(excludedPeerSubnets = list) } },
            placeholder = "192.168.1.0/24",
            emptyHint = stringResource(R.string.editor_excluded_peer_subnets_empty),
            addButtonText = stringResource(R.string.editor_excluded_peer_subnets_add),
            validator = { raw -> if (ConfigValidator.isValidExcludedPeerSubnet(raw)) null else invalidExcludedSubnetMsg },
            embedded = true,
            error = validation.fieldErrors[ConfigValidator.EXCLUDED_PEER_SUBNETS],
            modifier = CardInnerModifier,
        )
    }
}

@Composable
internal fun RelayWhitelistControl(
    enableRelayNetworkWhitelist: Boolean?,
    relayNetworkWhitelist: List<String>?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidWhitelistMsg = stringResource(R.string.editor_err_whitelist_invalid)
    ToggleableStringListControl(
        title = stringResource(R.string.flag_relay_whitelist),
        subtitle = stringResource(R.string.flag_relay_whitelist_subtitle),
        checked = enableRelayNetworkWhitelist ?: false,
        onCheckedChange = { v -> update { it.copy(enableRelayNetworkWhitelist = v) } },
        listLabel = stringResource(R.string.editor_whitelist_cidrs),
        items = relayNetworkWhitelist ?: emptyList(),
        onItemsChange = { list -> update { it.copy(relayNetworkWhitelist = list) } },
        placeholder = stringResource(R.string.editor_whitelist_placeholder),
        emptyHint = stringResource(R.string.editor_whitelist_empty),
        addButtonText = stringResource(R.string.editor_whitelist_add),
        validator = { raw -> if (ConfigValidator.isValidRelayWhitelistEntry(raw)) null else invalidWhitelistMsg },
        error = validation.fieldErrors[ConfigValidator.RELAY_WHITELIST],
        modifier =
            Modifier.editorValidationScrollTarget(
                ConfigValidator.RELAY_WHITELIST,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun ExitNodesField(
    exitNodes: List<String>?,
    enableExitNode: Boolean,
    manualRoutesActive: Boolean,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidIpMsg = stringResource(R.string.editor_err_ip_invalid)
    val hasRemoteExitNodes = exitNodes.orEmpty().any { it.isNotBlank() }
    Column(
        Modifier.editorValidationScrollTarget(
            ConfigValidator.EXIT_NODES,
            validation.bringIntoViewRegistry,
        ),
    ) {
        ManualRoutesOverrideNotice(
            visible = manualRoutesActive,
            messageRes = R.string.editor_exit_nodes_manual_routes_notice,
        )
        ExitNodeConflictNotice(
            visible = enableExitNode && hasRemoteExitNodes,
            message = stringResource(R.string.editor_exit_node_conflict_advanced_notice),
            actionLabel = stringResource(R.string.editor_exit_node_disable_local_action),
            onAction = { update { it.copy(enableExitNode = false) } },
        )
        StringListEditor(
            label = stringResource(R.string.editor_exit_nodes),
            items = exitNodes ?: emptyList(),
            onChange = { list -> update { it.copy(exitNodes = list) } },
            placeholder = "10.126.126.1",
            emptyHint = stringResource(R.string.editor_exit_nodes_empty),
            addButtonText = stringResource(R.string.editor_exit_nodes_add),
            validator = { raw -> if (ConfigValidator.isValidExitNodeIp(raw)) null else invalidIpMsg },
            embedded = true,
            error = validation.fieldErrors[ConfigValidator.EXIT_NODES],
            modifier = CardInnerModifier,
        )
    }
}

@Composable
private fun RecvBpsLimitField(
    instanceRecvBpsLimit: Long?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val supporting =
        instanceRecvBpsLimit?.takeIf { it > 0L }?.let { bps ->
            stringResource(R.string.editor_bps_support_preview, formatBitratePreview(bps))
        } ?: stringResource(R.string.editor_bps_support_empty)
    LongField(
        value = instanceRecvBpsLimit,
        onValueChange = { v -> update { it.copy(instanceRecvBpsLimit = v) } },
        label = stringResource(R.string.editor_recv_bps_limit),
        range = 0L..Long.MAX_VALUE,
        supporting = supporting,
        allowEmpty = true,
        fieldKey = ConfigValidator.RECV_BPS_LIMIT,
        externalError = validation.fieldErrors[ConfigValidator.RECV_BPS_LIMIT],
        rawText = validation.rawFieldTexts[ConfigValidator.RECV_BPS_LIMIT],
        onRawTextChange = { raw -> validation.onRawFieldTextChange(ConfigValidator.RECV_BPS_LIMIT, raw) },
        onErrorChange = { err -> validation.onFieldErrorChange(ConfigValidator.RECV_BPS_LIMIT, err) },
        modifier =
            CardInnerModifier.editorValidationScrollTarget(
                ConfigValidator.RECV_BPS_LIMIT,
                validation.bringIntoViewRegistry,
            ),
    )
}

@Composable
private fun PortForwardsControl(
    portForwards: List<PortForwardEntry>,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    Column(Modifier.animateContentSize(animationSpec = tween(durationMillis = 200))) {
        if (portForwards.isEmpty()) {
            GroupedSection {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.editor_pf_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    FilledTonalButton(
                        onClick = {
                            update { it.copy(portForwards = it.portForwards + PortForwardEntry()) }
                        },
                    ) {
                        Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.editor_pf_add), Modifier.padding(start = 6.dp))
                    }
                }
            }
            return@Column
        }

        portForwards.forEachIndexed { index, pf ->
            val rowId = validation.portForwardIds.getOrNull(index) ?: index.toLong()
            key(rowId) {
                PortForwardEditor(
                    index = index,
                    pf = pf,
                    validation = validation,
                    onChange = { newPf ->
                        update { c ->
                            c.copy(portForwards = c.portForwards.toMutableList().apply { set(index, newPf) })
                        }
                    },
                    onDelete = {
                        val handler = validation.onDeletePortForward
                        if (handler != null) {
                            handler(index)
                        } else {
                            update { c ->
                                c.copy(portForwards = c.portForwards.toMutableList().apply { removeAt(index) })
                            }
                        }
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        FilledTonalButton(
            onClick = {
                update { it.copy(portForwards = it.portForwards + PortForwardEntry()) }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
            Text(stringResource(R.string.editor_pf_add), Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun PortForwardEditor(
    index: Int,
    pf: PortForwardEntry,
    validation: EditorValidationCallbacks,
    onChange: (PortForwardEntry) -> Unit,
    onDelete: () -> Unit,
) {
    val deleteLabel = stringResource(R.string.common_delete)
    val bindPortLabel = stringResource(R.string.editor_pf_bind_port)
    val dstPortLabel = stringResource(R.string.editor_pf_dst_port)
    val dstIpHint = stringResource(R.string.editor_pf_dst_ip_hint)
    val portHint = stringResource(R.string.editor_pf_port_hint)
    val bindIpKey = ConfigValidator.pfBindIp(index)
    val bindPortKey = ConfigValidator.pfBindPort(index)
    val dstIpKey = ConfigValidator.pfDstIp(index)
    val dstPortKey = ConfigValidator.pfDstPort(index)
    val bindIpError = validation.fieldErrors[bindIpKey]
    val dstIpError = validation.fieldErrors[dstIpKey]
    val dstPreview = "${pf.dstIp.ifBlank { "?" }}:${pf.dstPort}"
    GroupedSection {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${pf.bindIp}:${pf.bindPort} → $dstPreview",
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Delete, deleteLabel, tint = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = pf.bindIp,
                    onValueChange = { v -> onChange(pf.copy(bindIp = v)) },
                    label = { Text(stringResource(R.string.editor_pf_bind_ip)) },
                    placeholder = { Text("0.0.0.0") },
                    isError = bindIpError != null,
                    supportingText = bindIpError?.let { msg -> { Text(msg) } },
                    textStyle =
                        MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    singleLine = true,
                    modifier =
                        Modifier
                            .weight(2f)
                            .editorValidationScrollTarget(
                                bindIpKey,
                                validation.bringIntoViewRegistry,
                            ),
                )
                IntField(
                    value = pf.bindPort,
                    onValueChange = { v -> onChange(pf.copy(bindPort = v ?: 0)) },
                    label = bindPortLabel,
                    range = ConfigValidator.PORT_MIN..ConfigValidator.PORT_MAX,
                    supporting = portHint,
                    allowEmpty = false,
                    fieldKey = bindPortKey,
                    externalError = validation.fieldErrors[bindPortKey],
                    rawText = validation.rawFieldTexts[bindPortKey],
                    onRawTextChange = { raw -> validation.onRawFieldTextChange(bindPortKey, raw) },
                    onErrorChange = { err -> validation.onFieldErrorChange(bindPortKey, err) },
                    modifier =
                        Modifier
                            .weight(1f)
                            .editorValidationScrollTarget(
                                bindPortKey,
                                validation.bringIntoViewRegistry,
                            ),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = pf.dstIp,
                    onValueChange = { v -> onChange(pf.copy(dstIp = v)) },
                    label = { Text(stringResource(R.string.editor_pf_dst_ip)) },
                    placeholder = { Text("10.126.126.2") },
                    isError = dstIpError != null,
                    supportingText = {
                        val msg = dstIpError ?: if (pf.dstIp.isBlank()) dstIpHint else null
                        if (msg != null) {
                            Text(
                                msg,
                                color =
                                    if (dstIpError != null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        }
                    },
                    textStyle =
                        MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    singleLine = true,
                    modifier =
                        Modifier
                            .weight(2f)
                            .editorValidationScrollTarget(
                                dstIpKey,
                                validation.bringIntoViewRegistry,
                            ),
                )
                IntField(
                    value = pf.dstPort,
                    onValueChange = { v -> onChange(pf.copy(dstPort = v ?: 0)) },
                    label = dstPortLabel,
                    range = ConfigValidator.PORT_MIN..ConfigValidator.PORT_MAX,
                    supporting = portHint,
                    allowEmpty = false,
                    fieldKey = dstPortKey,
                    externalError = validation.fieldErrors[dstPortKey],
                    rawText = validation.rawFieldTexts[dstPortKey],
                    onRawTextChange = { raw -> validation.onRawFieldTextChange(dstPortKey, raw) },
                    onErrorChange = { err -> validation.onFieldErrorChange(dstPortKey, err) },
                    modifier =
                        Modifier
                            .weight(1f)
                            .editorValidationScrollTarget(
                                dstPortKey,
                                validation.bringIntoViewRegistry,
                            ),
                )
            }
            Spacer(Modifier.height(12.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("tcp", "udp").forEachIndexed { i, proto ->
                    SegmentedButton(
                        selected = pf.proto == proto,
                        onClick = { onChange(pf.copy(proto = proto)) },
                        shape = SegmentedButtonDefaults.itemShape(i, 2),
                    ) { Text(proto.uppercase()) }
                }
            }
        }
    }
}
