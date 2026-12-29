package com.easytier.android.ui.screens.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.validation.ConfigValidator
import com.easytier.android.core.validation.ValidationError
import com.easytier.android.core.vpn.TunRoutePlanner
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.ConfirmDialog
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.SearchableTopBar
import com.easytier.android.ui.components.SkeletonFormSection
import com.easytier.android.ui.components.rememberFirstStartNotificationRequester
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.components.rememberProxyModeEnabledFeedback
import com.easytier.android.ui.components.rememberWithVpnPermission
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.screens.settings.SplitTunnelCopySource
import com.easytier.android.ui.screens.settings.SplitTunnelPicker
import com.easytier.android.ui.screens.settings.formatSplitTunnelSummary
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom

/** 保存校验失败时的一次性聚焦定位请求（带递增 requestId，支持重复点击保存再次滚动定位）。 */
internal data class EditorValidationFocusRequest(
    val tabIndex: Int,
    val fieldKey: String,
    val requestId: Long,
)

/** 按 Tab 索引聚合当前存在校验错误的字段数量（0=Basic，1=Advanced，2=PortForward）。 */
internal fun countErrorsByTab(fieldErrors: Map<String, String>): Map<Int, Int> {
    if (fieldErrors.isEmpty()) return emptyMap()
    val counts = LinkedHashMap<Int, Int>(3)
    for (fieldKey in fieldErrors.keys) {
        val tabIndex = ConfigValidator.tabIndexForField(fieldKey)
        counts[tabIndex] = (counts[tabIndex] ?: 0) + 1
    }
    return counts
}

internal fun editorTabTag(tabIndex: Int): String = "editor_tab_$tabIndex"

internal fun editorTabErrorBadgeTag(tabIndex: Int): String = "editor_tab_error_badge_$tabIndex"

/** 编辑器保存完成回调结果；当对运行中网络仅执行「保存」时 [deferredOnRunningNetwork] 为 true。 */
data class EditorSaveResult(
    val networkId: String,
    val deferredOnRunningNetwork: Boolean = false,
)

private val DEFAULT_CREDENTIAL_RANDOM = SecureRandom()
private const val DEFAULT_NAME_PREFIX = "mesh-"
private const val DEFAULT_NAME_HEX_BYTES = 4
private const val DEFAULT_SECRET_LENGTH = 24
private const val DEFAULT_SECRET_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

private enum class PendingUnprotectedSaveAction {
    SaveOnly,
    SaveAndEnable,
}

/** 使用加密安全随机数生成默认网络密钥（24 位字母数字）。 */
internal fun generateNetworkSecret(random: SecureRandom = DEFAULT_CREDENTIAL_RANDOM): String =
    buildString(DEFAULT_SECRET_LENGTH) {
        repeat(DEFAULT_SECRET_LENGTH) {
            append(DEFAULT_SECRET_ALPHABET[random.nextInt(DEFAULT_SECRET_ALPHABET.length)])
        }
    }

/** 生成不与现有网络重名且非 "default" 的默认私有网络名称（mesh-<8位十六进制>）。 */
internal fun nextDefaultNetworkName(
    existingNames: Collection<String>,
    random: SecureRandom = DEFAULT_CREDENTIAL_RANDOM,
): String {
    val taken = existingNames.mapTo(HashSet()) { it.trim().lowercase() }
    val bytes = ByteArray(DEFAULT_NAME_HEX_BYTES)
    while (true) {
        random.nextBytes(bytes)
        val suffix =
            buildString(DEFAULT_NAME_HEX_BYTES * 2) {
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
        val candidate = "$DEFAULT_NAME_PREFIX$suffix"
        if (candidate.lowercase() !in taken && !candidate.equals("default", ignoreCase = true)) {
            return candidate
        }
    }
}

/** 判断当前配置是否为未受保护的公共服务器配置（空密钥或使用 default 名称）。 */
internal fun isUnprotectedPublicServerConfig(config: NetworkConfig): Boolean {
    if (config.networkingMethod != NetworkingMethod.PublicServer) return false
    val isBlankSecret = config.networkSecret.isNullOrBlank()
    val isDefaultName = config.networkName.trim().equals("default", ignoreCase = true)
    return isBlankSecret || isDefaultName
}

private object FallbackEditorErrorFormatter : EditorErrorFormatter {
    override fun formatError(error: ValidationError): String = error.toString()

    override fun formatFieldLabel(fieldKey: String): String = fieldKey

    override fun formatFieldSummary(
        fieldKey: String,
        errorMessage: String,
    ): String = "$fieldKey: $errorMessage"

    override fun startFailedFallback(): String = "Failed to start"
}

/** EditorViewModel 的持久化与 VPN 依赖边界，方便纯 JVM 单元测试注入替身。 */
internal interface EditorGateway {
    val serviceRunning: StateFlow<Boolean>

    suspend fun getNetwork(id: String): SavedNetwork?

    suspend fun allNetworks(): List<SavedNetwork>

    suspend fun saveNetwork(network: SavedNetwork)

    suspend fun onEnabledChanged(
        network: SavedNetwork,
        enabled: Boolean,
    )

    suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit>

    suspend fun disableVpnWithSocks5() = Unit
}

private class AppContainerEditorGateway(
    private val container: AppContainer,
) : EditorGateway {
    override val serviceRunning: StateFlow<Boolean> = container.vpnController.serviceRunning

    override suspend fun getNetwork(id: String): SavedNetwork? = container.networksRepository.get(id)

    override suspend fun allNetworks(): List<SavedNetwork> = container.networksRepository.getAll()

    override suspend fun saveNetwork(network: SavedNetwork) = container.networksRepository.save(network)

    override suspend fun onEnabledChanged(
        network: SavedNetwork,
        enabled: Boolean,
    ) = container.vpnController.onEnabledChanged(network, enabled)

    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> =
        container.vpnController.startService(enabledNetworks)

    override suspend fun disableVpnWithSocks5() {
        container.settingsRepository.disableVpnWithSocks5()
    }
}

/** 是否存在未保存的草稿变更（含尚未提交到模型的非法数值输入框暂存文本）。 */
internal fun hasUnsavedChanges(
    network: SavedNetwork?,
    original: SavedNetwork?,
    rawFieldTexts: Map<String, String>,
): Boolean = network != null && (network != original || rawFieldTexts.isNotEmpty())

/** 校验错误与字段名本地化格式化接口（生产用 Android Context，单测可注入纯 Kotlin 实现）。 */
internal interface EditorErrorFormatter {
    fun formatError(error: ValidationError): String

    fun formatFieldLabel(fieldKey: String): String

    fun formatFieldSummary(
        fieldKey: String,
        errorMessage: String,
    ): String

    fun startFailedFallback(): String

    fun invalidNumberFallback(): String = "Invalid number"
}

private class AndroidEditorErrorFormatter(
    private val context: android.content.Context,
) : EditorErrorFormatter {
    override fun formatError(error: ValidationError): String =
        when (error) {
            ValidationError.EmptyNetworkName -> {
                context.getString(R.string.editor_err_empty_name)
            }

            is ValidationError.DuplicateNetworkName -> {
                context.getString(R.string.editor_err_dup_name, error.name)
            }

            ValidationError.EmptyVirtualIpv4 -> {
                context.getString(R.string.editor_err_virtual_ipv4_empty)
            }

            ValidationError.StandaloneDhcpNotAllowed -> {
                context.getString(R.string.editor_standalone_dhcp_warn)
            }

            ValidationError.InvalidIpv4 -> {
                context.getString(R.string.editor_err_virtual_ipv4_invalid)
            }

            is ValidationError.NumberOutOfRange -> {
                context.getString(
                    R.string.number_err_range,
                    error.min.toString(),
                    error.max.toString(),
                )
            }

            ValidationError.EmptyPublicServerUrl -> {
                context.getString(R.string.editor_err_empty_public_server)
            }

            ValidationError.InvalidPublicServerUrl -> {
                context.getString(R.string.editor_err_peer_url_invalid)
            }

            ValidationError.InvalidPeerUrl -> {
                context.getString(R.string.editor_err_peer_url_invalid)
            }

            ValidationError.InvalidListenerUrl -> {
                context.getString(R.string.editor_err_listener_url_invalid)
            }

            ValidationError.InvalidProxyCidr -> {
                context.getString(R.string.editor_err_proxy_cidr_invalid)
            }

            ValidationError.InvalidCidr -> {
                context.getString(R.string.editor_err_cidr_invalid)
            }

            ValidationError.InvalidExcludedPeerSubnet -> {
                context.getString(R.string.editor_err_excluded_peer_subnet_invalid)
            }

            ValidationError.InvalidWhitelistEntry -> {
                context.getString(R.string.editor_err_whitelist_invalid)
            }

            ValidationError.InvalidIpAddress -> {
                context.getString(R.string.editor_err_ip_invalid)
            }

            ValidationError.ExitNodeConflict -> {
                context.getString(R.string.editor_err_exit_node_conflict)
            }

            ValidationError.EmptyBindIp -> {
                context.getString(R.string.editor_err_pf_bind_ip_empty)
            }

            ValidationError.InvalidBindIp -> {
                context.getString(R.string.editor_err_pf_ip_invalid)
            }

            ValidationError.EmptyDstIp -> {
                context.getString(R.string.editor_err_pf_dst_ip_empty)
            }

            ValidationError.InvalidDstIp -> {
                context.getString(R.string.editor_err_pf_ip_invalid)
            }

            ValidationError.InvalidPort -> {
                context.getString(R.string.editor_err_pf_port_range)
            }
        }

    override fun formatFieldLabel(fieldKey: String): String {
        val pf = ConfigValidator.parsePortForwardKey(fieldKey)
        if (pf != null) {
            val subLabel =
                when (pf.second) {
                    "bind_ip" -> context.getString(R.string.editor_pf_bind_ip)
                    "bind_port" -> context.getString(R.string.editor_pf_bind_port)
                    "dst_ip" -> context.getString(R.string.editor_pf_dst_ip)
                    "dst_port" -> context.getString(R.string.editor_pf_dst_port)
                    else -> pf.second
                }
            return context.getString(R.string.editor_pf_row_label, pf.first + 1, subLabel)
        }
        return when (fieldKey) {
            ConfigValidator.NETWORK_NAME -> context.getString(R.string.editor_name)
            ConfigValidator.DHCP -> context.getString(R.string.editor_dhcp)
            ConfigValidator.VIRTUAL_IPV4 -> context.getString(R.string.editor_virtual_ipv4)
            ConfigValidator.NETWORK_LENGTH -> context.getString(R.string.editor_prefix_len)
            ConfigValidator.PUBLIC_SERVER_URL -> context.getString(R.string.editor_public_server_url)
            ConfigValidator.PEER_URLS -> context.getString(R.string.editor_initial_peers)
            ConfigValidator.ENABLE_EXIT_NODE -> context.getString(R.string.editor_exit_node)
            ConfigValidator.MTU -> context.getString(R.string.editor_mtu)
            ConfigValidator.LISTENER_URLS -> context.getString(R.string.editor_listeners)
            ConfigValidator.PROXY_CIDRS -> context.getString(R.string.editor_proxy_cidrs)
            ConfigValidator.ROUTES -> context.getString(R.string.editor_route_table)
            ConfigValidator.EXCLUDED_PEER_SUBNETS -> context.getString(R.string.editor_excluded_peer_subnets)
            ConfigValidator.RELAY_WHITELIST -> context.getString(R.string.editor_whitelist_cidrs)
            ConfigValidator.EXIT_NODES -> context.getString(R.string.editor_exit_nodes)
            ConfigValidator.RECV_BPS_LIMIT -> context.getString(R.string.editor_recv_bps_limit)
            else -> fieldKey
        }
    }

    override fun formatFieldSummary(
        fieldKey: String,
        errorMessage: String,
    ): String = context.getString(R.string.editor_err_field_summary, formatFieldLabel(fieldKey), errorMessage)

    override fun startFailedFallback(): String = context.getString(R.string.editor_err_start_failed)

    override fun invalidNumberFallback(): String = context.getString(R.string.number_err_nan)
}

/** 编辑页 ViewModel。 */
class EditorViewModel internal constructor(
    private val gateway: EditorGateway,
    private val formatter: EditorErrorFormatter,
    private val createNewNetwork: (() -> SavedNetwork)? = null,
) : ViewModel() {
    constructor(container: AppContainer) : this(
        gateway = AppContainerEditorGateway(container),
        formatter = AndroidEditorErrorFormatter(container.appContext),
    )

    internal constructor(
        container: AppContainer?,
        loadNetwork: suspend (String) -> SavedNetwork? = { id ->
            checkNotNull(container).networksRepository.get(id)
        },
        createNewNetwork: () -> SavedNetwork = {
            com.easytier.android.data.store.NetworksRepository
                .newNetwork()
        },
        serviceRunning: StateFlow<Boolean> =
            container?.vpnController?.serviceRunning ?: MutableStateFlow(false),
    ) : this(
        gateway =
            if (container != null) {
                object : EditorGateway by AppContainerEditorGateway(container) {
                    override val serviceRunning: StateFlow<Boolean> = serviceRunning

                    override suspend fun getNetwork(id: String): SavedNetwork? = loadNetwork(id)
                }
            } else {
                object : EditorGateway {
                    override val serviceRunning: StateFlow<Boolean> = serviceRunning

                    override suspend fun getNetwork(id: String): SavedNetwork? = loadNetwork(id)

                    override suspend fun allNetworks(): List<SavedNetwork> = emptyList()

                    override suspend fun saveNetwork(network: SavedNetwork) = Unit

                    override suspend fun onEnabledChanged(
                        network: SavedNetwork,
                        enabled: Boolean,
                    ) = Unit

                    override suspend fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> = Result.success(Unit)
                }
            },
        formatter =
            if (container != null) {
                AndroidEditorErrorFormatter(container.appContext)
            } else {
                FallbackEditorErrorFormatter
            },
        createNewNetwork = createNewNetwork,
    )

    private val _network = MutableStateFlow<SavedNetwork?>(null)
    val network = _network.asStateFlow()

    /** 落库时的快照，供 UI 做脏检查（防误退）。 */
    private val _original = MutableStateFlow<SavedNetwork?>(null)
    val original = _original.asStateFlow()

    /** 编辑目标已被删除（列表页先删、编辑页还开着等场景）。 */
    private val _notFound = MutableStateFlow(false)
    val notFound = _notFound.asStateFlow()

    /** 保存被拦截时的提示，展示后调 consumeSaveError() 清除。 */
    private val _saveError = MutableStateFlow<String?>(null)
    val saveError = _saveError.asStateFlow()

    private var nextFocusRequestId = 0L
    private val focusRequestFlow = MutableStateFlow<EditorValidationFocusRequest?>(null)
    internal val focusRequest: StateFlow<EditorValidationFocusRequest?> = focusRequestFlow.asStateFlow()

    /** 合并实时输入错误（数值解析/范围）与保存时模型校验错误，按 Tab 与字段顺序排列。 */
    private val liveFieldErrors = LinkedHashMap<String, String>()
    private val modelFieldErrors = LinkedHashMap<String, String>()
    private val _fieldErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val fieldErrors: StateFlow<Map<String, String>> = _fieldErrors.asStateFlow()

    /** 暂存非法数值输入框的原始文本，确保跨 Tab 销毁重建时不丢失用户正在修正的输入。 */
    private val _rawFieldTexts = MutableStateFlow<Map<String, String>>(emptyMap())
    val rawFieldTexts: StateFlow<Map<String, String>> = _rawFieldTexts.asStateFlow()

    private var nextPortForwardId = 0L

    /** 为每个端口转发条目维护稳定的单调递增行 ID，删除单条时仅卸载该行而保留其余卡片组合状态。 */
    private val _portForwardIds = MutableStateFlow<List<Long>>(emptyList())
    val portForwardIds: StateFlow<List<Long>> = _portForwardIds.asStateFlow()

    val serviceRunning = gateway.serviceRunning

    /** 是否存在未保存变更（模型修改或数值输入框仍有未修正的非法文本）。 */
    val hasUnsavedChanges: Boolean
        get() = hasUnsavedChanges(_network.value, _original.value, _rawFieldTexts.value)

    private var hasLoaded = false
    private var loadedKey: String? = null
    private var loadJob: Job? = null

    /** 缓存当前草稿会话最近一次非空分应用列表，切换至「关闭」或「跟随全局默认」后再切回时自动恢复。 */
    private var cachedSplitTunnelApps: Set<String> = emptySet()

    fun consumeSaveError() {
        _saveError.value = null
    }

    internal fun consumeFocusTarget() {
        focusRequestFlow.value = null
    }

    fun load(id: String?) {
        if (hasLoaded && loadedKey == id && (loadJob?.isActive == true || _network.value != null)) {
            return
        }
        loadJob?.cancel()
        hasLoaded = true
        loadedKey = id
        loadJob =
            viewModelScope.launch {
                liveFieldErrors.clear()
                modelFieldErrors.clear()
                _fieldErrors.value = emptyMap()
                _rawFieldTexts.value = emptyMap()
                consumeFocusTarget()
                if (id == null) {
                    val created =
                        createNewNetwork?.invoke() ?: run {
                            val existingNames = gateway.allNetworks().map { it.config.networkName }
                            val defaultName = nextDefaultNetworkName(existingNames)
                            val defaultSecret = generateNetworkSecret()
                            NetworksRepository.newNetwork(
                                NetworkConfig(
                                    networkName = defaultName,
                                    networkSecret = defaultSecret,
                                    publicServerUrl = NetworkConfig.OFFICIAL_PUBLIC_SERVER,
                                ),
                            )
                        }
                    _portForwardIds.value = List(created.config.portForwards.size) { nextPortForwardId++ }
                    cachedSplitTunnelApps =
                        created.splitTunnelOverride
                            ?.takeIf { it.mode != SplitTunnelMode.Off }
                            ?.apps
                            .orEmpty()
                    _network.value = created
                    _original.value = created
                    _notFound.value = false
                } else {
                    val loaded = gateway.getNetwork(id)
                    _portForwardIds.value = List(loaded?.config?.portForwards?.size ?: 0) { nextPortForwardId++ }
                    cachedSplitTunnelApps =
                        loaded
                            ?.splitTunnelOverride
                            ?.takeIf { it.mode != SplitTunnelMode.Off }
                            ?.apps
                            .orEmpty()
                    _notFound.value = loaded == null
                    _network.value = loaded
                    _original.value = loaded
                }
            }
    }

    /** 由数值控件上报实时解析/范围错误；传 null 表示该字段输入已恢复合法。 */
    fun onFieldErrorChange(
        fieldKey: String,
        error: String?,
    ) {
        if (error == null) {
            liveFieldErrors.remove(fieldKey)
            modelFieldErrors.remove(fieldKey)
            if (fieldKey in _rawFieldTexts.value) {
                _rawFieldTexts.value = _rawFieldTexts.value - fieldKey
            }
        } else {
            liveFieldErrors[fieldKey] = error
        }
        publishFieldErrors()
    }

    /** 记录或清除数值控件的非法原始输入文本。 */
    fun onRawFieldTextChange(
        fieldKey: String,
        rawText: String?,
    ) {
        val current = _rawFieldTexts.value
        if (rawText == null) {
            if (fieldKey in current) _rawFieldTexts.value = current - fieldKey
        } else if (current[fieldKey] != rawText) {
            _rawFieldTexts.value = current + (fieldKey to rawText)
        }
    }

    /** 删除端口转发规则，并清理/重排后续行的字段错误与暂存文本。 */
    fun deletePortForward(index: Int) {
        val current = _network.value ?: return
        if (index !in current.config.portForwards.indices) return
        val updatedList =
            current.config.portForwards
                .toMutableList()
                .apply { removeAt(index) }
        val updatedIds =
            _portForwardIds.value.toMutableList().apply {
                if (index in indices) {
                    removeAt(index)
                }
            }
        _portForwardIds.value = normalizePortForwardIds(updatedIds, updatedList.size)
        _network.value = current.copy(config = current.config.copy(portForwards = updatedList))

        remapPortForwardErrors(liveFieldErrors, index)
        remapPortForwardErrors(modelFieldErrors, index)
        val remappedRaw = LinkedHashMap<String, String>(_rawFieldTexts.value)
        remapPortForwardErrors(remappedRaw, index)
        _rawFieldTexts.value = remappedRaw
        publishFieldErrors()
    }

    /** 切换单网络分应用代理模式；切至关闭/全局默认时保留会话缓存，切回排除/仅代理时自动恢复。 */
    fun selectSplitTunnelMode(nextMode: SplitTunnelMode?) {
        val prev = _network.value ?: return
        val currentApps = prev.splitTunnelOverride?.apps.orEmpty()
        if (currentApps.isNotEmpty()) {
            cachedSplitTunnelApps = currentApps
        }
        val nextOverride =
            when (nextMode) {
                null -> null
                SplitTunnelMode.Off -> SplitTunnelOverride(mode = SplitTunnelMode.Off, apps = emptySet())
                else -> SplitTunnelOverride(mode = nextMode, apps = currentApps.ifEmpty { cachedSplitTunnelApps })
            }
        _network.value = prev.copy(splitTunnelOverride = nextOverride)
    }

    /** 在排除/仅代理模式下勾选或取消单个应用，并同步更新会话缓存。 */
    fun toggleSplitTunnelApp(packageName: String) {
        val prev = _network.value ?: return
        val current = prev.splitTunnelOverride ?: return
        if (current.mode == SplitTunnelMode.Off) return
        val nextApps =
            if (packageName in current.apps) {
                current.apps - packageName
            } else {
                current.apps + packageName
            }
        cachedSplitTunnelApps = nextApps
        _network.value = prev.copy(splitTunnelOverride = current.copy(apps = nextApps))
    }

    /** 清空当前已选应用并同步清空会话缓存。 */
    fun clearSplitTunnelApps() {
        val prev = _network.value ?: return
        val current = prev.splitTunnelOverride ?: return
        if (current.mode == SplitTunnelMode.Off) return
        cachedSplitTunnelApps = emptySet()
        _network.value = prev.copy(splitTunnelOverride = current.copy(apps = emptySet()))
    }

    /** 撤销清空操作：同时恢复当前覆写与应用会话缓存。 */
    fun restoreSplitTunnelApps(apps: Set<String>) {
        val prev = _network.value ?: return
        cachedSplitTunnelApps = apps
        val current = prev.splitTunnelOverride
        if (current != null && current.mode != SplitTunnelMode.Off) {
            _network.value = prev.copy(splitTunnelOverride = current.copy(apps = apps))
        }
    }

    fun update(transform: (NetworkConfig) -> NetworkConfig) {
        val prev = _network.value ?: return
        val nextConfig = transform(prev.config)
        val currentIds = _portForwardIds.value
        if (currentIds.size != nextConfig.portForwards.size) {
            _portForwardIds.value = normalizePortForwardIds(currentIds, nextConfig.portForwards.size)
        }
        _network.value = prev.copy(config = nextConfig)

        // 开启 DHCP 时清理静态 IPv4 / 前缀长度的残留错误与非法原始输入
        if (!prev.config.dhcp && nextConfig.dhcp) {
            clearFieldKeys(ConfigValidator.VIRTUAL_IPV4, ConfigValidator.NETWORK_LENGTH)
        }

        // 已有模型校验错误时，随用户修改自动清除已修复的字段错误
        if (modelFieldErrors.isNotEmpty()) {
            val revalidated = ConfigValidator.validate(nextConfig)
            val iter = modelFieldErrors.keys.iterator()
            while (iter.hasNext()) {
                val key = iter.next()
                if (key == ConfigValidator.NETWORK_NAME && prev.config.networkName != nextConfig.networkName) {
                    val nameErr = revalidated[ConfigValidator.NETWORK_NAME]
                    if (nameErr == null) {
                        iter.remove()
                    } else {
                        modelFieldErrors[key] = formatter.formatError(nameErr)
                    }
                } else {
                    val err = revalidated[key]
                    if (err == null) {
                        iter.remove()
                    } else {
                        modelFieldErrors[key] = formatter.formatError(err)
                    }
                }
            }
            publishFieldErrors()
        }
    }

    private fun normalizePortForwardIds(
        ids: List<Long>,
        targetSize: Int,
    ): List<Long> =
        when {
            ids.size < targetSize -> ids + List(targetSize - ids.size) { nextPortForwardId++ }
            ids.size > targetSize -> ids.take(targetSize)
            else -> ids
        }

    private fun clearFieldKeys(vararg keys: String) {
        var rawUpdated = _rawFieldTexts.value
        for (key in keys) {
            liveFieldErrors.remove(key)
            modelFieldErrors.remove(key)
            rawUpdated = rawUpdated - key
        }
        _rawFieldTexts.value = rawUpdated
        publishFieldErrors()
    }

    private fun remapPortForwardErrors(
        map: MutableMap<String, String>,
        deletedIndex: Int,
    ) {
        if (map.isEmpty()) return
        val snapshot = map.entries.toList()
        map.clear()
        for ((key, value) in snapshot) {
            val pf = ConfigValidator.parsePortForwardKey(key)
            when {
                pf == null -> map[key] = value

                pf.first == deletedIndex -> Unit

                // 删除已移除行的残留错误
                pf.first > deletedIndex -> map["pf.${pf.first - 1}.${pf.second}"] = value

                else -> map[key] = value
            }
        }
    }

    private fun publishFieldErrors(): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        merged.putAll(modelFieldErrors)
        merged.putAll(liveFieldErrors)
        for (fieldKey in _rawFieldTexts.value.keys) {
            if (fieldKey !in merged) {
                merged[fieldKey] = formatter.invalidNumberFallback()
            }
        }
        val sorted =
            merged.entries
                .sortedWith(compareBy({ ConfigValidator.fieldSortOrder(it.key).first }, { ConfigValidator.fieldSortOrder(it.key).second }))
                .associateTo(LinkedHashMap()) { it.key to it.value }
        _fieldErrors.value = sorted
        return sorted
    }

    /**
     * 保存前统一校验：执行 [ConfigValidator.validate]（含重名检查）并合并 `rawFieldTexts` / 实时字段错误，
     * 不合法时更新 [_saveError] 与 [focusRequest] 并返回 false。
     */
    fun validateForSave(existingNetworkNames: Set<String> = emptySet()): Boolean {
        val current = _network.value ?: return false
        return validateConfigForSave(current, existingNetworkNames)
    }

    private fun validateConfigForSave(
        current: SavedNetwork,
        existingNetworkNames: Set<String>,
    ): Boolean {
        val validationErrors = ConfigValidator.validate(current.config, existingNetworkNames)
        modelFieldErrors.clear()
        validationErrors.forEach { (key, err) ->
            modelFieldErrors[key] = formatter.formatError(err)
        }
        val merged = publishFieldErrors()
        if (merged.isNotEmpty()) {
            val (firstKey, firstMsg) = merged.entries.first()
            val targetTab = ConfigValidator.tabIndexForField(firstKey)
            _saveError.value = formatter.formatFieldSummary(firstKey, firstMsg)
            focusRequestFlow.value =
                EditorValidationFocusRequest(
                    tabIndex = targetTab,
                    fieldKey = firstKey,
                    requestId = ++nextFocusRequestId,
                )
            return false
        }
        _saveError.value = null
        consumeFocusTarget()
        return true
    }

    /**
     * 保存（可选同时启用）。全部跑在 viewModelScope：
     * 保存后立刻 popBackStack 也不会取消 DataStore 写入（UI 的 rememberCoroutineScope 会随页面销毁被取消）。
     */
    fun save(
        startEnabled: Boolean,
        onSaved: (String) -> Unit,
    ) {
        saveWithResult(startEnabled = startEnabled) { result ->
            onSaved(result.networkId)
        }
    }

    /**
     * 保存（可选同时启用），并回调 [EditorSaveResult] 以区分是否推迟到重启后生效。
     */
    fun saveWithResult(
        startEnabled: Boolean,
        onSaved: (EditorSaveResult) -> Unit,
    ) {
        val current = _network.value ?: return
        viewModelScope.launch {
            saveInternal(current = current, startEnabled = startEnabled, onSaved = onSaved)
        }
    }

    /**
     * 切换到代理 / Clash 模式（原子关闭 VPN 并开启 SOCKS5）后继续保存、启用当前网络并启动引擎。
     * 全程在 viewModelScope 中执行，避免随后导航至 Clash 帮助页时取消持久化写入。
     */
    fun saveAndEnableInProxyMode(onSaved: (String) -> Unit) {
        val current = _network.value ?: return
        viewModelScope.launch {
            gateway.disableVpnWithSocks5()
            saveInternal(current = current, startEnabled = true) { result ->
                onSaved(result.networkId)
            }
        }
    }

    private suspend fun saveInternal(
        current: SavedNetwork,
        startEnabled: Boolean,
        onSaved: (EditorSaveResult) -> Unit,
    ) {
        val allNetworks = gateway.allNetworks()
        val existingNames =
            allNetworks
                .asSequence()
                .filter { it.id != current.id }
                .map { it.config.networkName }
                .toSet()
        if (!validateConfigForSave(current, existingNames)) {
            return
        }

        val name = current.config.networkName.trim()
        val trimmedPublicServer = current.config.publicServerUrl?.trim()
        val normalizedExcludedSubnets =
            current.config.excludedPeerSubnets
                .mapNotNull { TunRoutePlanner.normalizeTargetCidr(it) }
                .distinct()
                .sorted()
        val updatedConfig =
            current.config.copy(
                networkName = name,
                publicServerUrl =
                    if (current.config.networkingMethod == NetworkingMethod.PublicServer) {
                        trimmedPublicServer
                    } else {
                        current.config.publicServerUrl
                    },
                excludedPeerSubnets = normalizedExcludedSubnets,
            )
        val updated =
            current.copy(
                config = updatedConfig,
                enabled = current.enabled || startEnabled,
                updatedAt = System.currentTimeMillis(),
                splitTunnelOverride = current.splitTunnelOverride?.normalized(),
            )
        _saveError.value = null
        gateway.saveNetwork(updated)
        _network.value = updated
        _original.value = updated
        val deferredOnRunningNetwork = !startEnabled && updated.enabled && gateway.serviceRunning.value
        if (startEnabled) {
            if (gateway.serviceRunning.value) {
                gateway.onEnabledChanged(updated, true)
            } else {
                // 服务未运行时 onEnabledChanged 是空操作：直接拉起服务（含刚保存的此网络）
                val enabledNetworks =
                    (allNetworks.filter { it.id != updated.id && it.enabled } + updated)
                        .sortedBy { it.createdAt }
                gateway
                    .startService(enabledNetworks)
                    .onFailure {
                        _saveError.value = it.message ?: formatter.startFailedFallback()
                        return
                    }
            }
        }
        onSaved(
            EditorSaveResult(
                networkId = updated.id,
                deferredOnRunningNetwork = deferredOnRunningNetwork,
            ),
        )
    }
}

internal const val EDITOR_TAB_BASIC = 0
internal const val EDITOR_TAB_ADVANCED = 1
internal const val EDITOR_FOCUS_MAGIC_DNS = "magic_dns"

/** 网络编辑页（支持跨 Tab 即时搜索、滑动分页、列表条目点按修改、分组折叠）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkEditorScreen(
    container: AppContainer,
    networkId: String?,
    onBack: () -> Unit,
    initialTab: Int = EDITOR_TAB_BASIC,
    initialFocus: String? = null,
    onSaved: (EditorSaveResult) -> Unit = { _ -> onBack() },
    onOpenExportToml: ((SavedNetwork) -> Unit)? = null,
    onOpenClashHelp: (() -> Unit)? = null,
    onRequestNotificationPermission: (() -> Unit)? = null,
) {
    val vm: EditorViewModel = viewModel { EditorViewModel(container) }
    val network by vm.network.collectAsStateWithLifecycle()
    val original by vm.original.collectAsStateWithLifecycle()
    val notFound by vm.notFound.collectAsStateWithLifecycle()
    val saveError by vm.saveError.collectAsStateWithLifecycle()
    val focusRequest by vm.focusRequest.collectAsStateWithLifecycle()
    val fieldErrors by vm.fieldErrors.collectAsStateWithLifecycle()
    val rawFieldTexts by vm.rawFieldTexts.collectAsStateWithLifecycle()
    val portForwardIds by vm.portForwardIds.collectAsStateWithLifecycle()
    val serviceRunning by vm.serviceRunning.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val bringIntoViewRegistry = remember { EditorFieldBringIntoViewRegistry() }

    val pagerState = rememberPagerState(initialPage = initialTab.coerceIn(0, 2), pageCount = { 3 })
    var pendingFocusMagicDns by rememberSaveable(networkId, initialFocus) {
        mutableStateOf(initialFocus == EDITOR_FOCUS_MAGIC_DNS)
    }
    val basicScroll = rememberScrollState()
    val advancedScroll = rememberScrollState()
    val pfScroll = rememberScrollState()
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSplitTunnelPicker by rememberSaveable { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }

    LaunchedEffect(saveError) {
        saveError?.let {
            haptics.reject()
            snackbar.showSnackbar(it)
            vm.consumeSaveError()
        }
    }

    LaunchedEffect(focusRequest) {
        val request = focusRequest ?: return@LaunchedEffect
        val wasShowingSearch = searchActive && searchQuery.isNotBlank()
        if (searchActive) {
            searchActive = false
            searchQuery = ""
        }
        if (wasShowingSearch) {
            withTimeoutOrNull(1_500L) {
                snapshotFlow { pagerState.layoutInfo.visiblePagesInfo.isNotEmpty() }
                    .first { it }
            }
        }
        if (pagerState.currentPage != request.tabIndex) {
            pagerState.animateScrollToPage(request.tabIndex)
        }
        val requester =
            withTimeoutOrNull(1_500L) {
                snapshotFlow { bringIntoViewRegistry[request.fieldKey] }
                    .filterNotNull()
                    .first()
            }
        if (requester != null) {
            withFrameNanos {}
            requester.bringIntoView()
        }
        vm.consumeFocusTarget()
    }

    LaunchedEffect(networkId) { vm.load(networkId) }

    val validationCallbacks =
        remember(fieldErrors, rawFieldTexts, portForwardIds, vm, bringIntoViewRegistry) {
            EditorValidationCallbacks(
                fieldErrors = fieldErrors,
                rawFieldTexts = rawFieldTexts,
                portForwardIds = portForwardIds,
                onFieldErrorChange = vm::onFieldErrorChange,
                onRawFieldTextChange = vm::onRawFieldTextChange,
                onDeletePortForward = vm::deletePortForward,
                bringIntoViewRegistry = bringIntoViewRegistry,
            )
        }
    val searchValidationCallbacks =
        remember(validationCallbacks) {
            validationCallbacks.copy(bringIntoViewRegistry = null)
        }

    val dirty = hasUnsavedChanges(network = network, original = original, rawFieldTexts = rawFieldTexts)

    fun attemptBack() {
        if (dirty) {
            haptics.reject()
            showDiscardDialog = true
        } else {
            onBack()
        }
    }

    // 顺序关键：先注册 dirty 拦截，再注册 searchActive 拦截，最后注册分应用选择器拦截（后注册的生效优先），
    // 确保子选择器与搜索态按返回键先退出当前浮层，而非直接弹窗放弃编辑。
    BackHandler(enabled = dirty) {
        haptics.reject()
        showDiscardDialog = true
    }
    BackHandler(enabled = searchActive) {
        searchActive = false
        searchQuery = ""
    }
    BackHandler(enabled = showSplitTunnelPicker) {
        showSplitTunnelPicker = false
    }

    val globalSettings by container.settingsRepository.settings.collectAsStateWithLifecycle(
        initialValue = container.settingsRepository.initialSettings(),
    )
    val allNetworks by container.networksRepository.networks.collectAsStateWithLifecycle(
        initialValue = emptyList(),
    )
    val enableVpn = globalSettings.enableVpn

    val conflictingEnabledNetworkNames =
        remember(network?.id, network?.splitTunnelOverride, allNetworks, globalSettings, context.packageName) {
            val draft = network ?: return@remember emptyList()
            val draftEffective =
                effectiveNormalizedSplitTunnel(
                    override = draft.splitTunnelOverride,
                    globalMode = globalSettings.splitTunnelMode,
                    globalApps = globalSettings.splitTunnelApps,
                    selfPackageName = context.packageName,
                )
            allNetworks
                .filter { other ->
                    other.id != draft.id &&
                        other.enabled &&
                        effectiveNormalizedSplitTunnel(
                            override = other.splitTunnelOverride,
                            globalMode = globalSettings.splitTunnelMode,
                            globalApps = globalSettings.splitTunnelApps,
                            selfPackageName = context.packageName,
                        ) != draftEffective
                }.map { it.config.networkName }
        }

    val splitTunnelState =
        remember(
            network?.splitTunnelOverride,
            globalSettings.splitTunnelMode,
            globalSettings.splitTunnelApps,
            enableVpn,
            conflictingEnabledNetworkNames,
            vm,
        ) {
            EditorSplitTunnelState(
                override = network?.splitTunnelOverride,
                globalMode = globalSettings.splitTunnelMode,
                globalApps = globalSettings.splitTunnelApps,
                vpnEnabled = enableVpn,
                conflictingEnabledNetworkNames = conflictingEnabledNetworkNames,
                onSelectMode = vm::selectSplitTunnelMode,
                onOpenPicker = { showSplitTunnelPicker = true },
            )
        }

    if (showSplitTunnelPicker && network != null) {
        val globalSummary = formatSplitTunnelSummary(globalSettings.splitTunnelMode, globalSettings.splitTunnelApps.size)
        val globalSourceTitle = stringResource(R.string.split_tunnel_copy_source_global)
        val currentNetworkId = network?.id
        val copySources =
            remember(globalSettings, allNetworks, currentNetworkId, globalSourceTitle) {
                buildList {
                    if (globalSettings.splitTunnelMode != SplitTunnelMode.Off &&
                        globalSettings.splitTunnelApps.isNotEmpty()
                    ) {
                        add(
                            SplitTunnelCopySource(
                                id = "__global__",
                                title = globalSourceTitle,
                                mode = globalSettings.splitTunnelMode,
                                apps = globalSettings.splitTunnelApps,
                                isGlobal = true,
                            ),
                        )
                    }
                    allNetworks.forEach { other ->
                        val override = other.splitTunnelOverride
                        if (other.id != currentNetworkId &&
                            override != null &&
                            override.mode != SplitTunnelMode.Off &&
                            override.apps.isNotEmpty()
                        ) {
                            add(
                                SplitTunnelCopySource(
                                    id = other.id,
                                    title = other.config.networkName,
                                    mode = override.mode,
                                    apps = override.apps,
                                ),
                            )
                        }
                    }
                }
            }
        SplitTunnelPicker(
            title = stringResource(R.string.settings_split_tunnel),
            mode = network?.splitTunnelOverride?.mode,
            selectedApps = network?.splitTunnelOverride?.apps.orEmpty(),
            allowUseGlobalDefault = true,
            globalDefaultSummary = globalSummary,
            vpnEnabled = enableVpn,
            onSelectMode = vm::selectSplitTunnelMode,
            onToggleApp = vm::toggleSplitTunnelApp,
            onClearApps = vm::clearSplitTunnelApps,
            onRestoreApps = vm::restoreSplitTunnelApps,
            onReplaceApps = vm::restoreSplitTunnelApps,
            copySources = copySources,
            onBack = { showSplitTunnelPicker = false },
        )
        return
    }

    val defaultRequestNotification = rememberFirstStartNotificationRequester(container.settingsRepository)
    val requestNotificationPermission = onRequestNotificationPermission ?: defaultRequestNotification
    val onProxyModeEnabled =
        rememberProxyModeEnabledFeedback(
            onOpenClashHelp = onOpenClashHelp,
            onShowSnackbar = { message -> scope.launch { snackbar.showSnackbar(message) } },
            beforeFeedback = requestNotificationPermission,
        )

    val saveAndEnableWithPermission =
        rememberWithVpnPermission(
            enabled = enableVpn,
            onDenied = { haptics.reject() },
            onUseProxyMode = {
                vm.saveAndEnableInProxyMode { _ ->
                    onProxyModeEnabled()
                }
            },
        ) {
            vm.saveWithResult(true) { result ->
                requestNotificationPermission()
                onSaved(result)
            }
        }

    var pendingUnprotectedSave by remember { mutableStateOf<PendingUnprotectedSaveAction?>(null) }

    fun existingOtherNetworkNames(): Set<String> {
        val currentId = network?.id
        return allNetworks
            .asSequence()
            .filter { it.id != currentId }
            .map { it.config.networkName }
            .toSet()
    }

    fun executeSaveOnly() {
        vm.saveWithResult(false) { result -> onSaved(result) }
    }

    fun saveAndEnable() {
        if (vm.validateForSave(existingOtherNetworkNames())) {
            val currentConfig = network?.config
            if (currentConfig != null && isUnprotectedPublicServerConfig(currentConfig)) {
                pendingUnprotectedSave = PendingUnprotectedSaveAction.SaveAndEnable
            } else {
                saveAndEnableWithPermission()
            }
        }
    }

    fun saveOnly() {
        if (vm.validateForSave(existingOtherNetworkNames())) {
            val currentConfig = network?.config
            if (currentConfig != null && isUnprotectedPublicServerConfig(currentConfig)) {
                pendingUnprotectedSave = PendingUnprotectedSaveAction.SaveOnly
            } else {
                executeSaveOnly()
            }
        }
    }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            SearchableTopBar(
                searchActive = searchActive,
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                onCloseSearch = { searchActive = false },
                placeholder = stringResource(R.string.editor_search_placeholder),
                label = "editorTopBarMode",
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = ::attemptBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .padding(end = 4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text =
                                    if (networkId == null) {
                                        stringResource(R.string.editor_new)
                                    } else {
                                        stringResource(R.string.editor_edit)
                                    },
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (dirty) {
                                PillBadge(
                                    text = stringResource(R.string.editor_unsaved_badge),
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    labelColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }
                        network?.config?.networkName?.takeIf { it.isNotBlank() }?.let { name ->
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (network != null && !notFound) {
                        IconButton(onClick = { searchActive = true }) {
                            Icon(
                                Icons.Filled.Search,
                                stringResource(R.string.common_search),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = {
                                val currentDraft = network
                                if (onOpenExportToml != null && currentDraft != null) {
                                    onOpenExportToml(currentDraft)
                                }
                            },
                        ) {
                            Icon(
                                AppIcons.Download,
                                stringResource(R.string.editor_export_toml),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            val saved = network
            val showSearchResults = searchActive && searchQuery.isNotBlank() && saved != null

            if (!showSearchResults) {
                val pfCount = saved?.config?.portForwards?.size ?: 0
                val tabErrorCounts = remember(fieldErrors) { countErrorsByTab(fieldErrors) }
                val selectedTabHasErrors = (tabErrorCounts[pagerState.currentPage] ?: 0) > 0
                PrimaryTabRow(
                    selectedTabIndex = pagerState.currentPage,
                    containerColor = Color.Transparent,
                    contentColor =
                        if (selectedTabHasErrors) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    divider = {},
                    indicator = {
                        TabRowDefaults.PrimaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(pagerState.currentPage, matchContentSize = true),
                            color =
                                if (selectedTabHasErrors) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                        )
                    },
                ) {
                    listOf(
                        stringResource(R.string.editor_tab_basic),
                        stringResource(R.string.editor_tab_advanced),
                        if (pfCount > 0) {
                            "${stringResource(R.string.editor_tab_port_forward)} ($pfCount)"
                        } else {
                            stringResource(R.string.editor_tab_port_forward)
                        },
                    ).forEachIndexed { i, title ->
                        val errorCount = tabErrorCounts[i] ?: 0
                        val hasError = errorCount > 0
                        val tabErrorDescription =
                            if (hasError) {
                                stringResource(
                                    if (errorCount == 1) {
                                        R.string.editor_tab_error_badge_cd_one
                                    } else {
                                        R.string.editor_tab_error_badge_cd
                                    },
                                    title,
                                    errorCount,
                                )
                            } else {
                                null
                            }
                        Tab(
                            selected = pagerState.currentPage == i,
                            onClick = {
                                scope.launch { pagerState.animateScrollToPage(i) }
                            },
                            modifier =
                                Modifier
                                    .testTag(editorTabTag(i))
                                    .then(
                                        if (tabErrorDescription != null) {
                                            Modifier.semantics { contentDescription = tabErrorDescription }
                                        } else {
                                            Modifier
                                        },
                                    ),
                            selectedContentColor =
                                if (hasError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            unselectedContentColor =
                                if (hasError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = title,
                                        modifier = Modifier.weight(1f, fill = false),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (hasError) {
                                        Badge(
                                            modifier = Modifier.testTag(editorTabErrorBadgeTag(i)),
                                            containerColor = MaterialTheme.colorScheme.error,
                                            contentColor = MaterialTheme.colorScheme.onError,
                                        ) {
                                            Text(
                                                text = if (errorCount > 99) "99+" else errorCount.toString(),
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            when {
                notFound -> {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            EmptyState(
                                icon = AppIcons.CloudOff,
                                title = stringResource(R.string.editor_not_found_title),
                                hint = stringResource(R.string.editor_not_found_hint),
                            )
                            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
                        }
                    }
                }

                saved == null -> {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        SkeletonFormSection(fieldCount = 3)
                        Spacer(Modifier.height(12.dp))
                        SkeletonFormSection(fieldCount = 2)
                        Spacer(Modifier.height(24.dp))
                    }
                }

                else -> {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        if (showSearchResults) {
                            EditorSearchResults(
                                query = searchQuery,
                                config = saved.config,
                                update = vm::update,
                                validation = searchValidationCallbacks,
                                splitTunnel = splitTunnelState,
                            )
                        } else {
                            HorizontalPager(
                                state = pagerState,
                                beyondViewportPageCount = 0,
                                modifier = Modifier.fillMaxSize(),
                            ) { page ->
                                when (page) {
                                    0 -> {
                                        Column(
                                            Modifier
                                                .fillMaxSize()
                                                .verticalScroll(basicScroll)
                                                .padding(horizontal = 16.dp),
                                        ) {
                                            BasicTab(saved.config, vm::update, validationCallbacks)
                                            Spacer(Modifier.height(24.dp))
                                        }
                                    }

                                    1 -> {
                                        Column(
                                            Modifier
                                                .fillMaxSize()
                                                .verticalScroll(advancedScroll)
                                                .padding(horizontal = 16.dp),
                                        ) {
                                            AdvancedTab(
                                                config = saved.config,
                                                update = vm::update,
                                                validation = validationCallbacks,
                                                splitTunnel = splitTunnelState,
                                                focusMagicDns = pendingFocusMagicDns,
                                                onMagicDnsFocused = { pendingFocusMagicDns = false },
                                            )
                                            Spacer(Modifier.height(24.dp))
                                        }
                                    }

                                    2 -> {
                                        Column(
                                            Modifier
                                                .fillMaxSize()
                                                .verticalScroll(pfScroll)
                                                .padding(horizontal = 16.dp),
                                        ) {
                                            PortForwardTab(saved.config, vm::update, validationCallbacks)
                                            Spacer(Modifier.height(24.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    EditorBottomActionBar(
                        primaryLabel =
                            if (saved.enabled && serviceRunning) {
                                stringResource(R.string.editor_save_and_apply)
                            } else {
                                stringResource(R.string.editor_save_and_enable)
                            },
                        onSaveOnly = ::saveOnly,
                        onSaveAndApply = ::saveAndEnable,
                    )
                }
            }
        }
    }

    if (showDiscardDialog) {
        ConfirmDialog(
            title = stringResource(R.string.editor_discard_title),
            text = stringResource(R.string.editor_discard_text),
            confirmText = stringResource(R.string.editor_discard_confirm),
            destructive = true,
            onConfirm = {
                showDiscardDialog = false
                onBack()
            },
            onDismiss = { showDiscardDialog = false },
        )
    }

    pendingUnprotectedSave?.let { action ->
        ConfirmDialog(
            title = stringResource(R.string.editor_public_privacy_dialog_title),
            text = stringResource(R.string.editor_public_privacy_dialog_text),
            confirmText = stringResource(R.string.editor_public_privacy_dialog_confirm),
            destructive = true,
            onConfirm = {
                pendingUnprotectedSave = null
                when (action) {
                    PendingUnprotectedSaveAction.SaveOnly -> executeSaveOnly()
                    PendingUnprotectedSaveAction.SaveAndEnable -> saveAndEnableWithPermission()
                }
            },
            onDismiss = { pendingUnprotectedSave = null },
        )
    }
}

internal const val EDITOR_SAVE_BUTTON_TAG = "editor_save_button"
internal const val EDITOR_PRIMARY_ACTION_BUTTON_TAG = "editor_primary_action_button"

@Composable
internal fun EditorBottomActionBar(
    primaryLabel: String,
    onSaveOnly: () -> Unit,
    onSaveAndApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    val compactPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            val shouldStack = fontScale >= 1.5f || (maxWidth < 260.dp && fontScale >= 1.3f)
            if (shouldStack) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onSaveAndApply,
                        contentPadding = compactPadding,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG),
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                        Text(
                            text = primaryLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = onSaveOnly,
                        contentPadding = compactPadding,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(EDITOR_SAVE_BUTTON_TAG),
                    ) {
                        Icon(AppIcons.Save, null, Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.editor_save),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onSaveOnly,
                        contentPadding = compactPadding,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 48.dp)
                                .testTag(EDITOR_SAVE_BUTTON_TAG),
                    ) {
                        Icon(AppIcons.Save, null, Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.editor_save),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    Button(
                        onClick = onSaveAndApply,
                        contentPadding = compactPadding,
                        modifier =
                            Modifier
                                .weight(1.45f)
                                .fillMaxHeight()
                                .heightIn(min = 48.dp)
                                .testTag(EDITOR_PRIMARY_ACTION_BUTTON_TAG),
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                        Text(
                            text = primaryLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun effectiveNormalizedSplitTunnel(
    override: SplitTunnelOverride?,
    globalMode: SplitTunnelMode,
    globalApps: Set<String>,
    selfPackageName: String? = null,
): Pair<SplitTunnelMode, List<String>> {
    val mode = override?.mode ?: globalMode
    val apps = override?.apps ?: globalApps
    return TunRoutePlanner.normalizeSplitTunnel(
        mode = mode,
        apps = apps,
        selfPackageName = selfPackageName,
    )
}
