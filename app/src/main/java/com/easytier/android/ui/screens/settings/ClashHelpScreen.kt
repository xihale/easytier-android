package com.easytier.android.ui.screens.settings

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.BackgroundPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

private data class ClashInputs(
    val socks5Enabled: Boolean,
    val socks5Port: Int,
    val cidrs: List<String>,
    val zones: List<String>,
    val hasRunningInstance: Boolean,
    val savedConfigsSummary: String = "",
    val directRules: String = "",
)

/**
 * Clash 对接页：
 * 1. 路由覆写（实时生成 YAML + 柔和等宽高亮代码面板）
 * 2. 防止回环（分应用排除 / 端点直连规则）
 * 3. 后台常驻（电池优化白名单 + 自启动）
 * 4. 排障速查
 */
@Composable
fun ClashHelpScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    var batteryWhitelisted by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        batteryWhitelisted = BackgroundPermission.isIgnoringBatteryOptimizations(context)
    }
    val batteryLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) {
            batteryWhitelisted = BackgroundPermission.isIgnoringBatteryOptimizations(context)
        }

    var snippet by remember { mutableStateOf("") }
    var directRules by remember { mutableStateOf("") }
    var socks5Enabled by remember { mutableStateOf(true) }
    var detectedRoutes by remember { mutableStateOf(false) }

    // 片段随配置按需生成：进入 STARTED 后才监听，提取路由/DNS 特征并 distinctUntilChanged，
    // 避免 2 秒一次的流量字节计数器跳动触发高开销的 YAML 语法树与字符串重复生成。
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        val container = EasyTierApp.get().container
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(
                container.settingsRepository.settings,
                container.engine.topologyStates,
                container.networksRepository.networks,
            ) { settings, states, networks ->
                val running =
                    states.values
                        .mapNotNull { it as? InstanceState.Running }
                        .map { it.info }
                val saved = networks.map { it.config }
                val cidrs = ClashRouteGenerator.collectCidrs(running, saved)
                val zones = ClashRouteGenerator.collectDnsZones(saved)
                val direct = ClashRouteGenerator.buildDirectRules(saved)
                ClashInputs(
                    socks5Enabled = settings.enableSocks5,
                    socks5Port = settings.socks5Port,
                    cidrs = cidrs,
                    zones = zones,
                    hasRunningInstance = running.isNotEmpty(),
                    savedConfigsSummary = direct,
                    directRules = direct,
                )
            }.distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { inputs ->
                    socks5Enabled = inputs.socks5Enabled
                    detectedRoutes = inputs.cidrs.isNotEmpty() || inputs.zones.isNotEmpty()
                    snippet = ClashRouteGenerator.generate(inputs.socks5Port, inputs.cidrs, inputs.zones)
                    directRules = inputs.directRules
                }
        }
    }

    fun copy(
        text: String,
        message: String,
    ) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("clash", text)))
            snackbar.showSnackbar(message)
        }
    }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.common_back),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    stringResource(R.string.clash_help_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // Soft primary-tinted info banner (12dp radius, zero border)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        stringResource(R.string.clash_help_import_intro),
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                lineHeight = 20.sp,
                                letterSpacing = 0.sp,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        stringResource(R.string.clash_help_intro_note),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                lineHeight = 18.sp,
                                letterSpacing = 0.sp,
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!socks5Enabled) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.clash_help_socks5_off_hint),
                    style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    color = LocalStatusColors.current.warning,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // --- 1. 路由覆写 ---
            Spacer(Modifier.height(20.dp))
            ClashSectionLabel(stringResource(R.string.clash_help_section_import))
            ClashGroupCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (snippet.isNotEmpty()) {
                        YamlCodePanel(
                            header = "proxies & rules",
                            code = snippet,
                            onCopy = {
                                copy(snippet, context.getString(R.string.clash_help_copied_snippet))
                            },
                        )
                    }
                    if (snippet.isNotEmpty() && !detectedRoutes) {
                        Text(
                            stringResource(R.string.clash_help_no_cidr_hint),
                            style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                            color = LocalStatusColors.current.warning,
                        )
                    }
                }
            }

            // --- 2. 防止回环 ---
            Spacer(Modifier.height(24.dp))
            ClashSectionLabel(stringResource(R.string.clash_help_section_loop))
            ClashGroupCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.clash_help_loop_plan_a_title),
                                style =
                                    MaterialTheme.typography.titleSmall.copy(
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = 0.sp,
                                    ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            PillBadge(
                                text = stringResource(R.string.clash_help_loop_plan_a_badge),
                                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                labelColor = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            stringResource(R.string.clash_help_loop_plan_a),
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    letterSpacing = 0.sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (directRules.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.clash_help_loop_plan_b_title),
                                    style =
                                        MaterialTheme.typography.titleSmall.copy(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            letterSpacing = 0.sp,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    stringResource(R.string.clash_help_loop_plan_b),
                                    style =
                                        MaterialTheme.typography.bodySmall.copy(
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp,
                                            letterSpacing = 0.sp,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            YamlCodePanel(
                                header = "direct rules",
                                code = directRules,
                                onCopy = {
                                    copy(directRules, context.getString(R.string.clash_help_copied_rules))
                                },
                            )
                        }
                    }
                }
            }

            // --- 3. 后台常驻 ---
            Spacer(Modifier.height(24.dp))
            ClashSectionLabel(stringResource(R.string.clash_help_section_background))
            ClashGroupCard {
                val requestWhitelist: () -> Unit = {
                    val intent =
                        BackgroundPermission.requestIgnoreIntent(context)
                            ?: BackgroundPermission.appDetailsIntent(context)
                    batteryLauncher.launch(intent)
                }
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    ClashActionRow(
                        title = stringResource(R.string.clash_help_battery_title),
                        subtitle =
                            stringResource(
                                if (batteryWhitelisted) {
                                    R.string.clash_help_battery_ok
                                } else {
                                    R.string.clash_help_battery_missing
                                },
                            ),
                        icon = AppIcons.Shield,
                        onClick = if (!batteryWhitelisted) requestWhitelist else null,
                        trailing = {
                            if (batteryWhitelisted) {
                                PillBadge(
                                    text = stringResource(R.string.clash_help_battery_badge),
                                    containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                    labelColor = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                FilledTonalButton(
                                    onClick = requestWhitelist,
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.common_turn_on),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        },
                    )
                    ClashActionRow(
                        title = stringResource(R.string.clash_help_autostart_title),
                        subtitle = stringResource(R.string.clash_help_autostart_hint),
                        icon = Icons.Filled.Settings,
                        onClick = {
                            context.startActivity(BackgroundPermission.appDetailsIntent(context))
                        },
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                    )
                }
            }

            // --- 4. 排障速查 ---
            Spacer(Modifier.height(24.dp))
            ClashSectionLabel(stringResource(R.string.clash_help_section_faq))
            ClashGroupCard {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    TroubleshootItem(
                        title = stringResource(R.string.clash_help_faq_deadline_title),
                        body = stringResource(R.string.clash_help_faq_deadline_body),
                        monospaceTitle = true,
                    )
                    TroubleshootItem(
                        title = stringResource(R.string.clash_help_faq_refused_title),
                        body = stringResource(R.string.clash_help_faq_refused_body),
                        monospaceTitle = true,
                    )
                    TroubleshootItem(
                        title = stringResource(R.string.clash_help_faq_vpn_lost_title),
                        body = stringResource(R.string.clash_help_faq_vpn_lost_body),
                        monospaceTitle = false,
                    )
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun ClashSectionLabel(title: String) {
    Text(
        text = title,
        style =
            MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
            ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )
}

@Composable
private fun ClashGroupCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        content = { Column(content = content) },
    )
}

@Composable
private fun ClashActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: (() -> Unit)?,
    trailing: @Composable () -> Unit,
) {
    val modifier =
        if (onClick != null) {
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing()
    }
}

/**
 * 柔和语法高亮代码面板：顶栏标题 + primary 色「复制」文字按钮 + surfaceContainerLow 12dp 代码区。
 */
@Composable
private fun YamlCodePanel(
    header: String,
    code: String,
    onCopy: () -> Unit,
) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }
    val statusColors = LocalStatusColors.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val fgColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val keyColor = if (isDark) Color(0xFF93C5FD) else Color(0xFF1D4ED8)
    val valueColor = if (isDark) Color(0xFF5EEAD4) else Color(0xFF0F766E)
    val literalColor = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)

    val actionTint by animateColorAsState(
        targetValue = if (copied) statusColors.success else MaterialTheme.colorScheme.primary,
        animationSpec = tween(durationMillis = 180),
        label = "copyActionTint",
    )
    val highlighted =
        remember(code, isDark, fgColor, mutedColor, keyColor, valueColor, literalColor) {
            highlightClashYaml(
                text = code,
                fg = fgColor,
                muted = mutedColor,
                key = keyColor,
                value = valueColor,
                literal = literalColor,
            )
        }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = header,
                style =
                    MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = {
                    copied = true
                    onCopy()
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text(
                    text = stringResource(if (copied) R.string.common_copied else R.string.common_copy),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.sp,
                        ),
                    color = actionTint,
                )
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = fgColor,
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            SelectionContainer {
                Text(
                    highlighted,
                    style =
                        TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                            fontSize = 12.5.sp,
                            lineHeight = 19.sp,
                            color = fgColor,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/**
 * Clash YAML 片段与规则高亮：
 * - 注释行：灰斜体
 * - 规则行（含逗号）：规则类型主蓝、目标正文色、策略青绿加粗、附加参数琥珀
 * - 键值行（含冒号）：键名主蓝、布尔/数值/IP 琥珀、字符串值青绿
 */
private fun highlightClashYaml(
    text: String,
    fg: Color,
    muted: Color,
    key: Color,
    value: Color,
    literal: Color,
): AnnotatedString {
    val builder = AnnotatedString.Builder(text.length)
    builder.append(text)
    var lineStart = 0
    val n = text.length

    while (lineStart < n) {
        var lineEnd = text.indexOf('\n', lineStart)
        if (lineEnd == -1) lineEnd = n

        var cur = lineStart
        while (cur < lineEnd && (text[cur] == ' ' || text[cur] == '\t')) cur++

        if (cur < lineEnd) {
            if (text[cur] == '#') {
                builder.addStyle(
                    SpanStyle(color = muted, fontStyle = FontStyle.Italic),
                    cur,
                    lineEnd,
                )
            } else {
                if (text.startsWith("- ", cur)) {
                    builder.addStyle(SpanStyle(color = muted), cur, cur + 1)
                    cur += 2
                    while (cur < lineEnd && text[cur] == ' ') cur++
                }
                val commaIdx = text.indexOf(',', cur).takeIf { it in cur until lineEnd }
                val colonIdx = text.indexOf(':', cur).takeIf { it in cur until lineEnd }

                if (commaIdx != null) {
                    var segStart = cur
                    var segIndex = 0
                    while (segStart <= lineEnd) {
                        val nextComma =
                            text
                                .indexOf(',', segStart)
                                .takeIf { it in segStart until lineEnd } ?: lineEnd
                        val segStyle =
                            when (segIndex) {
                                0 -> SpanStyle(color = key, fontWeight = FontWeight.Medium)
                                1 -> SpanStyle(color = fg)
                                2 -> SpanStyle(color = value, fontWeight = FontWeight.SemiBold)
                                else -> SpanStyle(color = literal)
                            }
                        if (nextComma > segStart) {
                            builder.addStyle(segStyle, segStart, nextComma)
                        }
                        if (nextComma < lineEnd) {
                            builder.addStyle(SpanStyle(color = muted), nextComma, nextComma + 1)
                        }
                        segStart = nextComma + 1
                        segIndex++
                    }
                } else if (colonIdx != null) {
                    val valStart = (colonIdx + 1).coerceAtMost(lineEnd)
                    val valueTrimmed = text.substring(valStart, lineEnd).trim()
                    builder.addStyle(
                        SpanStyle(
                            color = key,
                            fontWeight = if (valueTrimmed.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        cur,
                        colonIdx,
                    )
                    builder.addStyle(SpanStyle(color = muted), colonIdx, colonIdx + 1)
                    if (valueTrimmed.isNotEmpty()) {
                        val valStyle =
                            if (
                                valueTrimmed == "true" ||
                                valueTrimmed == "false" ||
                                valueTrimmed.first().isDigit()
                            ) {
                                SpanStyle(color = literal)
                            } else {
                                SpanStyle(color = value)
                            }
                        builder.addStyle(valStyle, valStart, lineEnd)
                    }
                }
            }
        }
        lineStart = lineEnd + 1
    }
    return builder.toAnnotatedString()
}

@Composable
private fun TroubleshootItem(
    title: String,
    body: String,
    monospaceTitle: Boolean,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            title,
            style =
                MaterialTheme.typography.titleSmall.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = if (monospaceTitle) FontFamily.Monospace else null,
                    fontFeatureSettings = if (monospaceTitle) "tnum" else null,
                    letterSpacing = 0.sp,
                ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            body,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    letterSpacing = 0.sp,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
