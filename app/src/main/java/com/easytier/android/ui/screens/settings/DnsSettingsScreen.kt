package com.easytier.android.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.appSecondaryIconTint
import com.easytier.android.ui.components.applyQuickPrefix
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.DnsServers
import kotlinx.coroutines.launch

/**
 * DNS 上游独立设置页（DESIGN.md v3）：
 * - 极简无分割线：服务器列表与快捷操作分别收纳于 16dp 圆角扁平容器，无描边、无阴影、无行间分割线。
 * - 服务器行仅保留左侧拖拽排序手柄 + 中间等宽 DNS 地址 + 右侧轻量编辑/删除图标，不展示协议胶囊标签。
 */
@Composable
fun DnsSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    DnsSettingsContent(
        dnsServers = settings.dnsServers,
        onSetDnsServers = vm::setDnsServers,
        onResetDnsServers = vm::resetDnsServers,
        onBack = onBack,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DnsSettingsContent(
    dnsServers: List<String>,
    onSetDnsServers: (List<String>) -> Unit,
    onResetDnsServers: () -> Unit,
    onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val density = LocalDensity.current

    val defaultRowHeightPx = remember(density) { with(density) { 52.dp.roundToPx() } }

    var showAddDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }

    // 拖拽本地快照：拖动期间即时换位，松手后再一次性持久化到 ViewModel
    var localServers by remember { mutableStateOf(dnsServers) }
    var draggingServer by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableStateMapOf<String, Int>() }

    LaunchedEffect(dnsServers, draggingServer) {
        if (draggingServer == null) {
            localServers = dnsServers
        }
    }

    val currentServersState = rememberUpdatedState(localServers)
    val persistedServersState = rememberUpdatedState(dnsServers)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { AppSnackbarHost(snackbar) },
        // 外层（MainActivity 的）Scaffold 已处理系统栏/底栏 inset，这里清零杜绝双重 pad
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BackTopBar(
                title = stringResource(R.string.dns_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState(), enabled = draggingServer == null)
                .imePadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))

            // 组 1：上游 DNS 服务器列表（扁平 16dp 圆角容器，零描边、零阴影、零分割线）
            GroupedSection(
                modifier = Modifier.animateContentSize(animationSpec = tween(durationMillis = 200)),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                if (localServers.isEmpty()) {
                    Text(
                        text = stringResource(R.string.dns_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    )
                } else {
                    localServers.forEachIndexed { index, server ->
                        key(server) {
                            val isDragging = draggingServer == server
                            val dragModifier =
                                Modifier
                                    .pointerInput(server) {
                                        detectDragGestures(
                                            onDragStart = {
                                                draggingServer = server
                                                dragOffsetY = 0f
                                                haptics.heavy()
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                dragOffsetY += dragAmount.y
                                                val list = currentServersState.value
                                                val fromIndex = list.indexOf(server)
                                                if (fromIndex == -1) return@detectDragGestures

                                                if (fromIndex < list.lastIndex) {
                                                    val nextItem = list[fromIndex + 1]
                                                    val nextHeight = rowHeights[nextItem] ?: defaultRowHeightPx
                                                    if (dragOffsetY > nextHeight * 0.5f) {
                                                        val updated = list.toMutableList()
                                                        updated[fromIndex] = nextItem
                                                        updated[fromIndex + 1] = server
                                                        localServers = updated
                                                        dragOffsetY -= nextHeight
                                                        haptics.toggle(true)
                                                        return@detectDragGestures
                                                    }
                                                }

                                                if (fromIndex > 0) {
                                                    val prevItem = list[fromIndex - 1]
                                                    val prevHeight = rowHeights[prevItem] ?: defaultRowHeightPx
                                                    if (dragOffsetY < -prevHeight * 0.5f) {
                                                        val updated = list.toMutableList()
                                                        updated[fromIndex] = prevItem
                                                        updated[fromIndex - 1] = server
                                                        localServers = updated
                                                        dragOffsetY += prevHeight
                                                        haptics.toggle(true)
                                                    }
                                                }
                                            },
                                            onDragEnd = {
                                                val finalOrder = currentServersState.value
                                                draggingServer = null
                                                dragOffsetY = 0f
                                                if (finalOrder != persistedServersState.value) {
                                                    onSetDnsServers(finalOrder)
                                                }
                                            },
                                            onDragCancel = {
                                                val finalOrder = currentServersState.value
                                                draggingServer = null
                                                dragOffsetY = 0f
                                                if (finalOrder != persistedServersState.value) {
                                                    onSetDnsServers(finalOrder)
                                                }
                                            },
                                        )
                                    }

                            ServerRow(
                                server = server,
                                isDragging = isDragging,
                                dragOffsetY = if (isDragging) dragOffsetY else 0f,
                                dragHandleModifier = dragModifier,
                                onMeasured = { height -> rowHeights[server] = height },
                                onEdit = { editingIndex = index },
                                onDelete = {
                                    val next = dnsServers - server
                                    localServers = next
                                    onSetDnsServers(next)
                                },
                                onMoveUp =
                                    if (index > 0) {
                                        {
                                            val list = currentServersState.value
                                            val fromIndex = list.indexOf(server)
                                            if (fromIndex > 0) {
                                                val updated = list.toMutableList()
                                                updated[fromIndex] = list[fromIndex - 1]
                                                updated[fromIndex - 1] = server
                                                localServers = updated
                                                onSetDnsServers(updated)
                                                haptics.toggle(true)
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                onMoveDown =
                                    if (index < localServers.lastIndex) {
                                        {
                                            val list = currentServersState.value
                                            val fromIndex = list.indexOf(server)
                                            if (fromIndex in 0 until list.lastIndex) {
                                                val updated = list.toMutableList()
                                                updated[fromIndex] = list[fromIndex + 1]
                                                updated[fromIndex + 1] = server
                                                localServers = updated
                                                onSetDnsServers(updated)
                                                haptics.toggle(true)
                                            }
                                        }
                                    } else {
                                        null
                                    },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))

            // 组 2：快捷操作容器（独立扁平 16dp 圆角容器，零描边、零阴影、零分割线）
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clickable { showAddDialog = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.dns_add_server),
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.sp,
                            ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                val canResetToDefaults = dnsServers != DnsServers.DEFAULT_SERVERS
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clickable(enabled = canResetToDefaults) {
                                haptics.toggle(false)
                                onResetDnsServers()
                                scope.launch {
                                    snackbar.showSnackbar(context.getString(R.string.dns_reset_done))
                                }
                            }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dns_reset_default),
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = FontWeight.Normal,
                                letterSpacing = 0.sp,
                            ),
                        color =
                            if (canResetToDefaults) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            },
                    )
                }
            }

            Text(
                text = stringResource(R.string.dns_hint),
                style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
            )

            // 预置快捷添加：点按加入，再点移除（开关式），已加入的带选中态与 ✓
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 4.dp),
            ) {
                DnsServers.PRESETS.forEach { (url, labelRes) ->
                    val added = url in dnsServers
                    val label = stringResource(labelRes)
                    InputChip(
                        selected = added,
                        onClick = {
                            haptics.toggle(!added)
                            onSetDnsServers(
                                if (added) dnsServers - url else dnsServers + url,
                            )
                        },
                        label = { Text(label) },
                        leadingIcon =
                            if (added) {
                                {
                                    Icon(
                                        AppIcons.Check,
                                        stringResource(R.string.dns_preset_added_cd, label),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }

        if (showAddDialog) {
            DnsEditDialog(
                title = stringResource(R.string.dns_add_server),
                initialValue = "",
                existingServers = dnsServers,
                editingIndex = -1,
                onDismiss = { showAddDialog = false },
                onConfirm = { newUrl ->
                    onSetDnsServers(dnsServers + newUrl)
                    showAddDialog = false
                },
            )
        }

        val activeIndex = editingIndex
        if (activeIndex != null && activeIndex in dnsServers.indices) {
            DnsEditDialog(
                title = stringResource(R.string.dns_edit_title),
                initialValue = dnsServers[activeIndex],
                existingServers = dnsServers,
                editingIndex = activeIndex,
                onDismiss = { editingIndex = null },
                onConfirm = { newUrl ->
                    onSetDnsServers(
                        dnsServers.toMutableList().apply { set(activeIndex, newUrl) },
                    )
                    editingIndex = null
                },
            )
        }
    }
}

/**
 * 上游行（极简无协议标签）：
 * 左侧拖拽手柄（支持上下拖动调整优先级）+ 中间等宽 DNS 地址 + 右侧轻量编辑与删除图标。
 */
@Composable
internal fun ServerRow(
    server: String,
    isDragging: Boolean,
    dragOffsetY: Float,
    dragHandleModifier: Modifier,
    onMeasured: (Int) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val deleteLabel = stringResource(R.string.common_delete_item, server)
    val editLabel = stringResource(R.string.common_edit_item, server)
    val moveUpLabel = stringResource(R.string.dns_a11y_move_up)
    val moveDownLabel = stringResource(R.string.dns_a11y_move_down)
    val secondaryIconTint = appSecondaryIconTint()
    val reorderActions =
        if (isDragging) {
            emptyList()
        } else {
            buildList {
                if (onMoveUp != null) {
                    add(
                        CustomAccessibilityAction(moveUpLabel) {
                            onMoveUp()
                            true
                        },
                    )
                }
                if (onMoveDown != null) {
                    add(
                        CustomAccessibilityAction(moveDownLabel) {
                            onMoveDown()
                            true
                        },
                    )
                }
            }
        }
    val rowBg by animateColorAsState(
        targetValue =
            if (isDragging) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                Color.Transparent
            },
        animationSpec = tween(durationMillis = 120),
        label = "dnsRowDragBg",
    )
    val rowElevation = if (isDragging) 6.dp else 0.dp
    val rowShape = RoundedCornerShape(12.dp)

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .zIndex(if (isDragging) 1f else 0f)
                .onSizeChanged { onMeasured(it.height) }
                .graphicsLayer {
                    translationY = dragOffsetY
                    scaleX = if (isDragging) 1.015f else 1f
                    scaleY = if (isDragging) 1.015f else 1f
                },
        shape = rowShape,
        color = rowBg,
        tonalElevation = 0.dp,
        shadowElevation = rowElevation,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .clip(rowShape)
                    .clickable(enabled = !isDragging, onClickLabel = editLabel, onClick = onEdit)
                    .then(
                        if (reorderActions.isNotEmpty()) {
                            Modifier.semantics { customActions = reorderActions }
                        } else {
                            Modifier
                        },
                    ).padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier =
                    dragHandleModifier
                        .size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DragIndicatorIcon,
                    contentDescription = stringResource(R.string.dns_drag_reorder_cd),
                    tint =
                        if (isDragging) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            secondaryIconTint
                        },
                    modifier = Modifier.size(18.dp),
                )
            }

            Text(
                text = server,
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp, horizontal = 4.dp),
            )

            IconButton(
                onClick = onEdit,
                enabled = !isDragging,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = editLabel,
                    tint = secondaryIconTint,
                    modifier = Modifier.size(16.dp),
                )
            }

            IconButton(
                onClick = onDelete,
                enabled = !isDragging,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = deleteLabel,
                    tint = secondaryIconTint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DnsEditDialog(
    title: String,
    initialValue: String,
    existingServers: List<String>,
    editingIndex: Int,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var fieldValue by remember(initialValue) {
        mutableStateOf(TextFieldValue(initialValue, selection = TextRange(initialValue.length)))
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }
    val haptics = rememberHaptics()
    val dupMsg = stringResource(R.string.dns_dup_snack)
    val invalidMsg = stringResource(R.string.dns_invalid_snack)

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    fun validate(raw: String): String? {
        val v = raw.trim()
        if (v.isEmpty()) return null
        val isDup = existingServers.withIndex().any { (idx, item) -> idx != editingIndex && item == v }
        return when {
            isDup -> dupMsg
            !DnsServers.isValid(v) -> invalidMsg
            else -> null
        }
    }

    fun trySubmit() {
        val v = fieldValue.text.trim()
        if (v.isEmpty()) {
            haptics.reject()
            return
        }
        val err = validate(v)
        if (err != null) {
            errorMessage = err
            haptics.reject()
            return
        }
        onConfirm(v)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.sp,
                    ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = fieldValue,
                    onValueChange = { next ->
                        fieldValue = next
                        errorMessage = validate(next.text)
                    },
                    label = { Text(stringResource(R.string.dns_add)) },
                    placeholder = {
                        Text(
                            text = DnsServers.DEFAULT_SERVER,
                            fontFamily = FontFamily.Monospace,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    isError = errorMessage != null,
                    supportingText = errorMessage?.let { err -> { Text(err) } },
                    textStyle =
                        MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { trySubmit() }),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("tls://", "https://", "udp://", "tcp://").forEach { prefix ->
                        AssistChip(
                            onClick = {
                                val updated = applyQuickPrefix(fieldValue.text, prefix)
                                fieldValue = TextFieldValue(updated, selection = TextRange(updated.length))
                                errorMessage = validate(updated)
                            },
                            label = {
                                Text(
                                    prefix,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::trySubmit,
                enabled = fieldValue.text.isNotBlank(),
            ) { Text(stringResource(R.string.common_ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

/**
 * 官方 Material `drag_indicator` 24px 路径数据（项目仅依赖 material-icons-core，未引入 extended）。
 */
private val DragIndicatorIcon: ImageVector by lazy {
    ImageVector
        .Builder(
            name = "DragIndicator",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData =
                PathParser()
                    .parsePathString(
                        "M11 18c0 1.1-.9 2-2 2s-2-.9-2-2 .9-2 2-2 2 .9 2 2zm-2-8c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0-6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm6 4c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z",
                    ).toNodes(),
            fill = SolidColor(Color.Black),
        ).build()
}
