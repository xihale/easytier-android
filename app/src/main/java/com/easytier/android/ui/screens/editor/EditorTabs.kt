package com.easytier.android.ui.screens.editor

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.easytier.android.R
import com.easytier.android.core.toml.TomlFlagDescriptors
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
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.screens.settings.formatSplitTunnelSummary
import com.easytier.android.ui.screens.settings.loadInstalledApps
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecureWindowEffect

private val PEER_PROTOCOL_PREFIXES = listOf("tcp://", "udp://", "wg://", "ws://", "wss://")
private val LISTENER_PROTOCOL_PREFIXES = listOf("tcp://", "udp://", "wg://", "ws://", "wss://")

private val CardInnerModifier =
    Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp)

/** 集中式表单校验状态与回调，透传至各 Tab 与搜索结果视图。 */
internal data class EditorValidationCallbacks(
    val fieldErrors: Map<String, String> = emptyMap(),
    val rawFieldTexts: Map<String, String> = emptyMap(),
    val pfRevision: Int = 0,
    val onFieldErrorChange: (fieldKey: String, error: String?) -> Unit = { _, _ -> },
    val onRawFieldTextChange: (fieldKey: String, rawText: String?) -> Unit = { _, _ -> },
    val onDeletePortForward: ((Int) -> Unit)? = null,
)

/** 按网络分应用代理覆写状态与交互回调，透传至高级 Tab 与搜索结果视图。 */
internal data class EditorSplitTunnelState(
    val override: SplitTunnelOverride? = null,
    val globalMode: SplitTunnelMode = SplitTunnelMode.Off,
    val globalApps: Set<String> = emptySet(),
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
            ExitNodeSwitch(config.enableExitNode, update)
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
) {
    var expandP2p by rememberSaveable { mutableStateOf(false) }
    var expandTransport by rememberSaveable { mutableStateOf(false) }
    var expandSecurity by rememberSaveable { mutableStateOf(false) }
    val effectiveDnsZone =
        remember(config.tldDnsZone, config.networkName) {
            TomlGenerator.effectiveDnsZone(config)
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
    GroupedSection {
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
            LatencyFirstSwitch(config.latencyFirst, update)
            PrivateModeSwitch(config.enablePrivateMode, update)
            DisableIpv6Switch(config.disableIpv6, update)
            MultiThreadSwitch(config.multiThread, update)
            NoTunSwitch(config.noTun, update)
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
        DisableP2pSwitch(config.disableP2p, update)
        P2pOnlySwitch(config.p2pOnly, update)
        LazyP2pSwitch(config.lazyP2p, update)
        NeedP2pSwitch(config.needP2p, update)
        DisableUdpHolePunchingSwitch(config.disableUdpHolePunching, update)
        DisableTcpHolePunchingSwitch(config.disableTcpHolePunching, update)
        DisableSymHolePunchingSwitch(config.disableSymHolePunching, update)
        DisableUpnpSwitch(config.disableUpnp, update)
        DisableRelayDataSwitch(config.disableRelayData, update)
        RelayAllPeerRpcSwitch(config.relayAllPeerRpc, update)
    }

    Spacer(Modifier.height(10.dp))
    CollapsibleCardSection(
        title = stringResource(R.string.editor_section_transport),
        expanded = expandTransport,
        onToggle = { expandTransport = !expandTransport },
        modifiedCount = countModifiedTransportFlags(config),
    ) {
        KcpProxySwitch(config.enableKcpProxy, update)
        DisableKcpInputSwitch(config.disableKcpInput, update)
        QuicProxySwitch(config.enableQuicProxy, update)
        DisableQuicInputSwitch(config.disableQuicInput, update)
        SmoltcpSwitch(config.useSmoltcp, update)
        UdpBroadcastRelaySwitch(config.enableUdpBroadcastRelay, update)
    }

    Spacer(Modifier.height(10.dp))
    CollapsibleCardSection(
        title = stringResource(R.string.editor_section_security),
        expanded = expandSecurity,
        onToggle = { expandSecurity = !expandSecurity },
        modifiedCount = countModifiedSecurityFlags(config),
    ) {
        DisableEncryptionSwitch(config.disableEncryption, update)
        BindDeviceSwitch(config.bindDevice, update)
        ProxyForwardBySystemSwitch(config.proxyForwardBySystem, update)
    }

    SectionHeader(
        stringResource(R.string.editor_section_routes),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    GroupedSection {
        Column(Modifier.padding(vertical = 4.dp)) {
            ManualRoutesControl(config.enableManualRoutes, config.routes, update, validation)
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
            ExitNodesField(config.exitNodes, update, validation)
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
    val context = LocalContext.current
    val staticHaystacks =
        remember(context) {
            ALL_EDITOR_SETTINGS.associate { meta ->
                val title = context.getString(meta.titleRes)
                val subtitle = meta.subtitleRes?.let { context.getString(it) }.orEmpty()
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
                            RenderSearchSettingItem(meta.id, config, update, validation, splitTunnel)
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
    id: EditorSettingId,
    config: NetworkConfig,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
    splitTunnel: EditorSplitTunnelState,
) {
    when (id) {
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
            ExitNodeSwitch(config.enableExitNode, update)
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

        EditorSettingId.LatencyFirst -> {
            LatencyFirstSwitch(config.latencyFirst, update)
        }

        EditorSettingId.EnablePrivateMode -> {
            PrivateModeSwitch(config.enablePrivateMode, update)
        }

        EditorSettingId.DisableIpv6 -> {
            DisableIpv6Switch(config.disableIpv6, update)
        }

        EditorSettingId.MultiThread -> {
            MultiThreadSwitch(config.multiThread, update)
        }

        EditorSettingId.NoTun -> {
            NoTunSwitch(config.noTun, update)
        }

        EditorSettingId.DisableP2p -> {
            DisableP2pSwitch(config.disableP2p, update)
        }

        EditorSettingId.P2pOnly -> {
            P2pOnlySwitch(config.p2pOnly, update)
        }

        EditorSettingId.LazyP2p -> {
            LazyP2pSwitch(config.lazyP2p, update)
        }

        EditorSettingId.NeedP2p -> {
            NeedP2pSwitch(config.needP2p, update)
        }

        EditorSettingId.DisableUdpHolePunching -> {
            DisableUdpHolePunchingSwitch(config.disableUdpHolePunching, update)
        }

        EditorSettingId.DisableTcpHolePunching -> {
            DisableTcpHolePunchingSwitch(config.disableTcpHolePunching, update)
        }

        EditorSettingId.DisableSymHolePunching -> {
            DisableSymHolePunchingSwitch(config.disableSymHolePunching, update)
        }

        EditorSettingId.DisableUpnp -> {
            DisableUpnpSwitch(config.disableUpnp, update)
        }

        EditorSettingId.DisableRelayData -> {
            DisableRelayDataSwitch(config.disableRelayData, update)
        }

        EditorSettingId.RelayAllPeerRpc -> {
            RelayAllPeerRpcSwitch(config.relayAllPeerRpc, update)
        }

        EditorSettingId.EnableKcpProxy -> {
            KcpProxySwitch(config.enableKcpProxy, update)
        }

        EditorSettingId.DisableKcpInput -> {
            DisableKcpInputSwitch(config.disableKcpInput, update)
        }

        EditorSettingId.EnableQuicProxy -> {
            QuicProxySwitch(config.enableQuicProxy, update)
        }

        EditorSettingId.DisableQuicInput -> {
            DisableQuicInputSwitch(config.disableQuicInput, update)
        }

        EditorSettingId.UseSmoltcp -> {
            SmoltcpSwitch(config.useSmoltcp, update)
        }

        EditorSettingId.EnableUdpBroadcastRelay -> {
            UdpBroadcastRelaySwitch(config.enableUdpBroadcastRelay, update)
        }

        EditorSettingId.DisableEncryption -> {
            DisableEncryptionSwitch(config.disableEncryption, update)
        }

        EditorSettingId.BindDevice -> {
            BindDeviceSwitch(config.bindDevice, update)
        }

        EditorSettingId.ProxyForwardBySystem -> {
            ProxyForwardBySystemSwitch(config.proxyForwardBySystem, update)
        }

        EditorSettingId.ProxyCidrs -> {
            ProxyCidrsField(config.proxyCidrs, update, validation)
        }

        EditorSettingId.ManualRoutes -> {
            ManualRoutesControl(config.enableManualRoutes, config.routes, update, validation)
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
            ExitNodesField(config.exitNodes, update, validation)
        }

        EditorSettingId.RecvBpsLimit -> {
            RecvBpsLimitField(config.instanceRecvBpsLimit, update, validation)
        }

        EditorSettingId.PortForwards -> {
            PortForwardsControl(config.portForwards, update, validation)
        }
    }
}

// ---------- 可复用原子控件 ----------

private const val MAX_PREVIEW_APPS = 3

@Composable
internal fun SplitTunnelEditorSection(state: EditorSplitTunnelState) {
    val context = LocalContext.current
    val currentMode = state.override?.mode
    val selectedApps =
        remember(state.override?.apps) {
            state.override
                ?.apps
                .orEmpty()
                .sorted()
        }
    val globalSummary = formatSplitTunnelSummary(state.globalMode, state.globalApps.size)
    var installedLabels by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    LaunchedEffect(context, selectedApps.isNotEmpty()) {
        if (selectedApps.isNotEmpty() && installedLabels.isEmpty()) {
            installedLabels = loadInstalledApps(context).associate { it.packageName to it.label }
        }
    }

    GroupedSection {
        SplitTunnelModeOptionRow(
            title = stringResource(R.string.split_tunnel_mode_global),
            subtitle = globalSummary,
            selected = currentMode == null,
            onClick = { state.onSelectMode(null) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SplitTunnelModeOptionRow(
            title = stringResource(R.string.split_tunnel_mode_off),
            subtitle = stringResource(R.string.split_tunnel_mode_off_desc),
            selected = currentMode == SplitTunnelMode.Off,
            onClick = { state.onSelectMode(SplitTunnelMode.Off) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SplitTunnelModeOptionRow(
            title = stringResource(R.string.split_tunnel_mode_exclude),
            subtitle = stringResource(R.string.split_tunnel_mode_exclude_short_desc),
            selected = currentMode == SplitTunnelMode.Exclude,
            onClick = { state.onSelectMode(SplitTunnelMode.Exclude) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SplitTunnelModeOptionRow(
            title = stringResource(R.string.split_tunnel_mode_include),
            subtitle = stringResource(R.string.split_tunnel_mode_include_short_desc),
            selected = currentMode == SplitTunnelMode.Include,
            onClick = { state.onSelectMode(SplitTunnelMode.Include) },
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
                            text = stringResource(R.string.split_tunnel_apps_count, selectedApps.size),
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
                        selectedApps.take(MAX_PREVIEW_APPS).forEachIndexed { idx, pkg ->
                            val label = installedLabels[pkg] ?: pkg.substringAfterLast('.')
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
private fun SplitTunnelModeOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RadioButton(selected = selected, onClick = null)
    }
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
        modifier = CardInnerModifier,
    )
}

@Composable
internal fun NetworkSecretField(
    networkSecret: String?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    val context = LocalContext.current
    val secretAuthenticator = LocalSecretAuthenticator.current
    var showSecret by remember { mutableStateOf(false) }
    val hideLabel = stringResource(R.string.editor_hide)
    val showLabel = stringResource(R.string.editor_show)
    val authTitle = stringResource(R.string.biometric_reveal_secret_title)
    val authSubtitle = stringResource(R.string.biometric_reveal_secret_subtitle)

    SecureWindowEffect(
        enabled = showSecret,
        onStop = { showSecret = false },
    )

    OutlinedTextField(
        value = networkSecret ?: "",
        onValueChange = { v -> update { it.copy(networkSecret = v.ifBlank { null }) } },
        label = { Text(stringResource(R.string.editor_secret)) },
        placeholder = { Text(stringResource(R.string.editor_secret_hint)) },
        singleLine = true,
        visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(
                onClick = {
                    if (showSecret) {
                        showSecret = false
                    } else if (networkSecret.isNullOrEmpty()) {
                        showSecret = true
                    } else {
                        secretAuthenticator.authenticate(
                            context = context,
                            title = authTitle,
                            subtitle = authSubtitle,
                            onAuthenticated = { showSecret = true },
                            onCancelledOrFailed = {},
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
        },
        modifier = CardInnerModifier,
    )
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
            modifier = Modifier.weight(2f),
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
            modifier = Modifier.weight(1f),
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
) {
    Column(CardInnerModifier) {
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
    val listError = validation.fieldErrors[ConfigValidator.PEER_URLS]
    Column(CardInnerModifier) {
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
            modifier = Modifier.fillMaxWidth(),
        )
        if (listError != null) {
            Text(
                text = listError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun ExitNodeSwitch(
    enableExitNode: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) {
    SwitchRow(
        title = stringResource(R.string.editor_exit_node),
        subtitle = stringResource(R.string.editor_exit_node_subtitle),
        checked = enableExitNode ?: false,
        onCheckedChange = { v -> update { it.copy(enableExitNode = v) } },
    )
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
        modifier = CardInnerModifier,
    )
}

@Composable
private fun ListenerUrlsField(
    listenerUrls: List<String>,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidListenerMsg = stringResource(R.string.editor_err_listener_url_invalid)
    val listError = validation.fieldErrors[ConfigValidator.LISTENER_URLS]
    Column(CardInnerModifier) {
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
            modifier = Modifier.fillMaxWidth(),
        )
        if (listError != null) {
            Text(
                text = listError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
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
private fun LatencyFirstSwitch(
    latencyFirst: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_latency_first),
    subtitle = stringResource(R.string.flag_latency_first_subtitle),
    checked = latencyFirst ?: false,
) { v -> update { it.copy(latencyFirst = v) } }

@Composable
private fun PrivateModeSwitch(
    enablePrivateMode: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_private_mode),
    subtitle = stringResource(R.string.flag_private_mode_subtitle),
    checked = enablePrivateMode ?: false,
) { v -> update { it.copy(enablePrivateMode = v) } }

@Composable
private fun DisableIpv6Switch(
    disableIpv6: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_ipv6),
    subtitle = stringResource(R.string.flag_disable_ipv6_subtitle),
    checked = disableIpv6 ?: false,
) { v -> update { it.copy(disableIpv6 = v) } }

@Composable
private fun MultiThreadSwitch(
    multiThread: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_multi_thread),
    subtitle = stringResource(R.string.flag_multi_thread_subtitle),
    checked = multiThread ?: true,
) { v -> update { it.copy(multiThread = v) } }

@Composable
private fun NoTunSwitch(
    noTun: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_no_tun),
    subtitle = stringResource(R.string.flag_no_tun_subtitle),
    checked = noTun ?: false,
) { v -> update { it.copy(noTun = v) } }

@Composable
private fun DisableP2pSwitch(
    disableP2p: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_p2p),
    subtitle = stringResource(R.string.flag_disable_p2p_subtitle),
    checked = disableP2p ?: false,
) { v -> update { it.copy(disableP2p = v) } }

@Composable
private fun P2pOnlySwitch(
    p2pOnly: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_p2p_only),
    subtitle = stringResource(R.string.flag_p2p_only_subtitle),
    checked = p2pOnly ?: false,
) { v -> update { it.copy(p2pOnly = v) } }

@Composable
private fun LazyP2pSwitch(
    lazyP2p: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_lazy_p2p),
    subtitle = stringResource(R.string.flag_lazy_p2p_subtitle),
    checked = lazyP2p ?: TomlFlagDescriptors.LAZY_P2P.uiDefault,
) { v -> update { it.copy(lazyP2p = v) } }

@Composable
private fun NeedP2pSwitch(
    needP2p: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_need_p2p),
    subtitle = stringResource(R.string.flag_need_p2p_subtitle),
    checked = needP2p ?: false,
) { v -> update { it.copy(needP2p = v) } }

@Composable
private fun DisableUdpHolePunchingSwitch(
    disableUdpHolePunching: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_udp_hole_punching),
    subtitle = stringResource(R.string.flag_disable_udp_hole_punching_subtitle),
    checked = disableUdpHolePunching ?: false,
) { v -> update { it.copy(disableUdpHolePunching = v) } }

@Composable
private fun DisableTcpHolePunchingSwitch(
    disableTcpHolePunching: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_tcp_hole_punching),
    subtitle = stringResource(R.string.flag_disable_tcp_hole_punching_subtitle),
    checked = disableTcpHolePunching ?: false,
) { v -> update { it.copy(disableTcpHolePunching = v) } }

@Composable
private fun DisableSymHolePunchingSwitch(
    disableSymHolePunching: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_sym_hole_punching),
    subtitle = stringResource(R.string.flag_disable_sym_hole_punching_subtitle),
    checked = disableSymHolePunching ?: false,
) { v -> update { it.copy(disableSymHolePunching = v) } }

@Composable
private fun DisableUpnpSwitch(
    disableUpnp: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_upnp),
    subtitle = stringResource(R.string.flag_disable_upnp_subtitle),
    checked = disableUpnp ?: TomlFlagDescriptors.DISABLE_UPNP.uiDefault,
) { v -> update { it.copy(disableUpnp = v) } }

@Composable
private fun DisableRelayDataSwitch(
    disableRelayData: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_relay_data),
    subtitle = stringResource(R.string.flag_disable_relay_data_subtitle),
    checked = disableRelayData ?: false,
) { v -> update { it.copy(disableRelayData = v) } }

@Composable
private fun RelayAllPeerRpcSwitch(
    relayAllPeerRpc: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_relay_all_peer_rpc),
    subtitle = stringResource(R.string.flag_relay_all_peer_rpc_subtitle),
    checked = relayAllPeerRpc ?: false,
) { v -> update { it.copy(relayAllPeerRpc = v) } }

@Composable
private fun KcpProxySwitch(
    enableKcpProxy: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_kcp_proxy),
    subtitle = stringResource(R.string.flag_kcp_proxy_subtitle),
    checked = enableKcpProxy ?: false,
) { v -> update { it.copy(enableKcpProxy = v) } }

@Composable
private fun DisableKcpInputSwitch(
    disableKcpInput: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_kcp_input),
    subtitle = stringResource(R.string.flag_disable_kcp_input_subtitle),
    checked = disableKcpInput ?: false,
) { v -> update { it.copy(disableKcpInput = v) } }

@Composable
private fun QuicProxySwitch(
    enableQuicProxy: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_quic_proxy),
    subtitle = stringResource(R.string.flag_quic_proxy_subtitle),
    checked = enableQuicProxy ?: false,
) { v -> update { it.copy(enableQuicProxy = v) } }

@Composable
private fun DisableQuicInputSwitch(
    disableQuicInput: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_quic_input),
    subtitle = stringResource(R.string.flag_disable_quic_input_subtitle),
    checked = disableQuicInput ?: false,
) { v -> update { it.copy(disableQuicInput = v) } }

@Composable
private fun SmoltcpSwitch(
    useSmoltcp: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_smoltcp),
    subtitle = stringResource(R.string.flag_smoltcp_subtitle),
    checked = useSmoltcp ?: false,
) { v -> update { it.copy(useSmoltcp = v) } }

@Composable
private fun UdpBroadcastRelaySwitch(
    enableUdpBroadcastRelay: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_udp_broadcast_relay),
    subtitle = stringResource(R.string.flag_udp_broadcast_relay_subtitle),
    checked = enableUdpBroadcastRelay ?: false,
) { v -> update { it.copy(enableUdpBroadcastRelay = v) } }

@Composable
private fun DisableEncryptionSwitch(
    disableEncryption: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_disable_encryption),
    subtitle = stringResource(R.string.flag_disable_encryption_subtitle),
    checked = disableEncryption ?: false,
) { v -> update { it.copy(disableEncryption = v) } }

@Composable
private fun BindDeviceSwitch(
    bindDevice: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_bind_device),
    subtitle = stringResource(R.string.flag_bind_device_subtitle),
    checked = bindDevice ?: true,
) { v -> update { it.copy(bindDevice = v) } }

@Composable
private fun ProxyForwardBySystemSwitch(
    proxyForwardBySystem: Boolean?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
) = SwitchRow(
    title = stringResource(R.string.flag_proxy_forward_by_system),
    subtitle = stringResource(R.string.flag_proxy_forward_by_system_subtitle),
    checked = proxyForwardBySystem ?: false,
) { v -> update { it.copy(proxyForwardBySystem = v) } }

@Composable
private fun ProxyCidrsField(
    proxyCidrs: List<String>,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidProxyCidrMsg = stringResource(R.string.editor_err_proxy_cidr_invalid)
    val listError = validation.fieldErrors[ConfigValidator.PROXY_CIDRS]
    Column(CardInnerModifier) {
        StringListEditor(
            label = stringResource(R.string.editor_proxy_cidrs),
            items = proxyCidrs,
            onChange = { list -> update { it.copy(proxyCidrs = list) } },
            placeholder = "10.0.0.0/24",
            emptyHint = stringResource(R.string.editor_proxy_cidrs_empty),
            addButtonText = stringResource(R.string.editor_proxy_cidrs_add),
            validator = { raw -> if (ConfigValidator.isValidProxyCidr(raw)) null else invalidProxyCidrMsg },
            embedded = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (listError != null) {
            Text(
                text = listError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun ManualRoutesControl(
    enableManualRoutes: Boolean?,
    routes: List<String>?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidCidrMsg = stringResource(R.string.editor_err_cidr_invalid)
    val listError = validation.fieldErrors[ConfigValidator.ROUTES]
    Column {
        SwitchRow(
            title = stringResource(R.string.flag_manual_routes),
            subtitle = stringResource(R.string.flag_manual_routes_subtitle),
            checked = enableManualRoutes ?: false,
        ) { v -> update { it.copy(enableManualRoutes = v) } }
        AnimatedVisibility(
            visible = enableManualRoutes == true,
            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
        ) {
            Column(CardInnerModifier.padding(top = 4.dp, bottom = 8.dp)) {
                StringListEditor(
                    label = stringResource(R.string.editor_route_table),
                    items = routes ?: emptyList(),
                    onChange = { list -> update { it.copy(routes = list) } },
                    placeholder = "10.147.0.0/16",
                    emptyHint = stringResource(R.string.editor_routes_empty),
                    addButtonText = stringResource(R.string.editor_routes_add),
                    validator = { raw -> if (ConfigValidator.isValidCidr(raw)) null else invalidCidrMsg },
                    embedded = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (listError != null) {
                    Text(
                        text = listError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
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
    val listError = validation.fieldErrors[ConfigValidator.RELAY_WHITELIST]
    Column {
        SwitchRow(
            title = stringResource(R.string.flag_relay_whitelist),
            subtitle = stringResource(R.string.flag_relay_whitelist_subtitle),
            checked = enableRelayNetworkWhitelist ?: false,
        ) { v -> update { it.copy(enableRelayNetworkWhitelist = v) } }
        AnimatedVisibility(
            visible = enableRelayNetworkWhitelist == true,
            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
        ) {
            Column(CardInnerModifier.padding(top = 4.dp, bottom = 8.dp)) {
                StringListEditor(
                    label = stringResource(R.string.editor_whitelist_cidrs),
                    items = relayNetworkWhitelist ?: emptyList(),
                    onChange = { list -> update { it.copy(relayNetworkWhitelist = list) } },
                    placeholder = stringResource(R.string.editor_whitelist_placeholder),
                    emptyHint = stringResource(R.string.editor_whitelist_empty),
                    addButtonText = stringResource(R.string.editor_whitelist_add),
                    validator = { raw -> if (ConfigValidator.isValidRelayWhitelistEntry(raw)) null else invalidWhitelistMsg },
                    embedded = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (listError != null) {
                    Text(
                        text = listError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExitNodesField(
    exitNodes: List<String>?,
    update: ((NetworkConfig) -> NetworkConfig) -> Unit,
    validation: EditorValidationCallbacks,
) {
    val invalidIpMsg = stringResource(R.string.editor_err_ip_invalid)
    val listError = validation.fieldErrors[ConfigValidator.EXIT_NODES]
    Column(CardInnerModifier) {
        StringListEditor(
            label = stringResource(R.string.editor_exit_nodes),
            items = exitNodes ?: emptyList(),
            onChange = { list -> update { it.copy(exitNodes = list) } },
            placeholder = "10.126.126.1",
            emptyHint = stringResource(R.string.editor_exit_nodes_empty),
            addButtonText = stringResource(R.string.editor_exit_nodes_add),
            validator = { raw -> if (ConfigValidator.isValidIp(raw)) null else invalidIpMsg },
            embedded = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (listError != null) {
            Text(
                text = listError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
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
        modifier = CardInnerModifier,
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
            key(validation.pfRevision, index) {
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
                    modifier = Modifier.weight(2f),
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
                    modifier = Modifier.weight(1f),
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
                    modifier = Modifier.weight(2f),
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
                    modifier = Modifier.weight(1f),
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
