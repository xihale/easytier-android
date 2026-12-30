package com.easytier.android.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.easytier.android.R
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.OnSurfaceDark
import com.easytier.android.ui.theme.SwitchUncheckedTrack
import com.easytier.android.ui.theme.SwitchUncheckedTrackDark
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.LocalGlobalSecureWindowEnabled

/**
 * 触感反馈封装：只保留有信息量的三类（开关拨动、拒绝告警、阈值越过），兼容 API 24+。
 *
 * 工具类应用不发明触感：普通点击/成功操作均不震动（系统 UI 与 Material 组件在
 * 这些场景也不震动，且成功操作已有可见反馈），避免「比系统更吵」。
 * 直接调用单参数 [View.performHapticFeedback]，不传 `FLAG_IGNORE_GLOBAL_SETTING`，
 * 将系统「触摸反馈」开关与触感强度门控交给 Android 平台原生处理（走
 * USAGE_TOUCH 通道），保证与应用外的系统 UI 手感一致。
 */
class AppHaptics(
    private val view: View,
) {
    private fun perform(constant: Int) {
        view.performHapticFeedback(constant)
    }

    /** 开关切换：SwitchRow、圆形勾选框、主服务总开关。 */
    fun toggle(checked: Boolean) {
        val constant =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                if (checked) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
        perform(constant)
    }

    /** 拒绝/告警：输入校验失败、破坏性操作提醒。 */
    fun reject() {
        val constant =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
        perform(constant)
    }

    /** 重触/越过手势阈值：左滑删除越过阈值、长按复制。 */
    fun heavy() {
        val constant =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
        perform(constant)
    }
}

@Composable
fun rememberHaptics(): AppHaptics {
    val view = LocalView.current
    return remember(view) { AppHaptics(view) }
}

/**
 * Android TV / 键盘 D-pad 焦点描边修饰符：仅在获得焦点时绘制主色描边，
 * 触摸模式下保持透明无边框，不改变手机与平板的 Calm Instrument 视觉。
 *
 * 注意：需放在 clickable / toggleable / combinedClickable 等可获焦修饰符之前，
 * 以便 [onFocusChanged] 正确捕获其焦点状态。
 */
@Composable
fun Modifier.dpadFocusRing(
    shape: Shape = RoundedCornerShape(12.dp),
    borderWidth: Dp = 2.dp,
    focusColor: Color = MaterialTheme.colorScheme.primary,
    includeDescendants: Boolean = false,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) focusColor else Color.Transparent,
        animationSpec = tween(durationMillis = 150),
        label = "dpadFocusRingColor",
    )
    return this
        .onFocusChanged { state ->
            focused = if (includeDescendants) state.hasFocus else state.isFocused
        }.border(
            width = borderWidth,
            color = borderColor,
            shape = shape,
        )
}

/** 统一卡片外观：扁平纯净（无阴影、无描边），16dp 圆角，靠与画布的明度差自然分层。 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    content: @Composable () -> Unit,
) {
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    val elevation =
        CardDefaults.cardElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
            draggedElevation = 0.dp,
            disabledElevation = 0.dp,
        )
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier =
                modifier
                    .fillMaxWidth()
                    .dpadFocusRing(shape = MaterialTheme.shapes.large),
            shape = MaterialTheme.shapes.large,
            colors = colors,
            elevation = elevation,
        ) {
            content()
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = colors,
            elevation = elevation,
        ) {
            content()
        }
    }
}

/**
 * 统一 Switch 配色：去掉 Material 默认关闭态生硬的死灰描边，
 * 采用轻盈无边框轨道 + 纯白/高亮滑块（iOS / Things 3 风格），浅深双主题均满足 WCAG 2.1 AA 3.0:1 轨道对比度。
 */
@Composable
fun appSwitchColors(): SwitchColors {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return if (isDark) {
        SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = OnSurfaceDark,
            uncheckedTrackColor = SwitchUncheckedTrackDark,
            uncheckedBorderColor = Color.Transparent,
            disabledCheckedThumbColor = Color.White.copy(alpha = 0.6f),
            disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
            disabledUncheckedThumbColor = Color(0xFF6B7280),
            disabledUncheckedTrackColor = Color(0xFF1E2129),
            disabledUncheckedBorderColor = Color.Transparent,
        )
    } else {
        SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = SwitchUncheckedTrack,
            uncheckedBorderColor = Color.Transparent,
            disabledCheckedThumbColor = Color.White.copy(alpha = 0.8f),
            disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
            disabledUncheckedThumbColor = Color.White.copy(alpha = 0.7f),
            disabledUncheckedTrackColor = Color(0xFFEEF0F4),
            disabledUncheckedBorderColor = Color.Transparent,
        )
    }
}

/** 满足 WCAG 2.1 AA（>= 3.0:1）的次级交互图标着色，替代低透明度的 onSurfaceVariant。 */
@Composable
fun appSecondaryIconTint(): Color = MaterialTheme.colorScheme.onSurfaceVariant

/** 满足 WCAG 2.1 AA（>= 4.5:1）的全局 Snackbar 操作按钮着色。 */
@Composable
fun appSnackbarActionColor(): Color = MaterialTheme.colorScheme.onPrimaryContainer

private val GroupedListItemSingleShape = RoundedCornerShape(16.dp)
private val GroupedListItemFirstShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
private val GroupedListItemLastShape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)

/**
 * 懒加载分组列表单项容器：按首/中/尾位置选择 16dp 圆角，
 * 与 [GroupedSection] 保持一致的零分割线卡片视觉，同时兼容 LazyColumn 虚拟化。
 * 不在点击区外侧额外添加纵向留白，确保按压高亮/水波纹完整贴合卡片圆角边界。
 */
@Composable
fun GroupedListItemSurface(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    shadowElevation: Dp = 0.dp,
    shapeOverride: Shape? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape =
        shapeOverride
            ?: when {
                isFirst && isLast -> GroupedListItemSingleShape
                isFirst -> GroupedListItemFirstShape
                isLast -> GroupedListItemLastShape
                else -> RectangleShape
            }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = shadowElevation,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

/** 零分割线分组容器：纯净 surface 底色、16dp 圆角、无阴影、无描边，依靠留白分层。 */
@Composable
fun GroupedSection(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentPadding: PaddingValues = PaddingValues(vertical = 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
            content = content,
        )
    }
}

/** 设置子页分组标签（13sp Medium，轻量左缩进与底部留白）。 */
@Composable
fun SettingsSectionLabel(
    title: String,
    modifier: Modifier = Modifier,
) {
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
        modifier =
            modifier
                .padding(start = 4.dp, bottom = 8.dp)
                .semantics { heading() },
    )
}

/** 返回导航顶栏（返回图标按钮 + 标题 + 可选尾部操作，供二级设置页复用）。 */
@Composable
fun BackTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.dpadFocusRing(shape = CircleShape),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.common_back),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .weight(1f)
                    .semantics { heading() },
        )
        actions()
    }
}

/** 状态圆点（列表/节点状态统一指示）。pulse = true 时外圈呼吸光晕。 */
@Composable
fun StatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 10.dp,
    pulse: Boolean = false,
) {
    val animatedColor by animateColorAsState(
        targetValue = color,
        animationSpec = tween(durationMillis = 250),
        label = "statusDotColor",
    )
    if (!pulse) {
        Box(
            modifier
                .size(size)
                .background(animatedColor, CircleShape),
        )
    } else {
        PulsingStatusDot(animatedColor, modifier, size)
    }
}

val LocalSharedPulseProgress = compositionLocalOf<State<Float>?> { null }
private val StaticPulseProgress: State<Float> = mutableFloatStateOf(0f)

@Composable
fun SharedPulseProvider(
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val progress: State<Float> =
        if (enabled && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            val transition = rememberInfiniteTransition(label = "sharedPeerPulse")
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "sharedPeerPulseProgress",
            )
        } else {
            StaticPulseProgress
        }
    CompositionLocalProvider(LocalSharedPulseProgress provides progress) {
        content()
    }
}

/** 呼吸光晕：共享或本地 2200ms 缓动循环，外圈半径通过 graphicsLayer 扩张并自然消散至透明，不触发重新布局/测量。 */
@Composable
private fun PulsingStatusDot(
    color: Color,
    modifier: Modifier,
    size: Dp,
    animate: Boolean = true,
) {
    if (!animate) {
        Box(
            modifier
                .size(size)
                .background(color, CircleShape),
        )
        return
    }
    val sharedProgress = LocalSharedPulseProgress.current
    val progressState: State<Float> =
        if (sharedProgress != null) {
            sharedProgress
        } else {
            val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
            if (lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
                rememberInfiniteTransition(label = "statusDotPulse").animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec =
                        infiniteRepeatable(
                            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse,
                        ),
                    label = "statusDotPulseProgress",
                )
            } else {
                StaticPulseProgress
            }
        }
    // 外层固定为圆点尺寸：光晕溢出绘制，通过 graphicsLayer 变换不影响测量与布局
    Box(
        modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    val p = progressState.value
                    val scale = 1f + 0.8f * p
                    scaleX = scale
                    scaleY = scale
                    alpha = 0.25f * (1f - p * 0.6f)
                }.background(color, CircleShape),
        )
        Box(Modifier.fillMaxSize().background(color, CircleShape))
    }
}

/** 紧凑胶囊标签（替代 Material Chip：无交互、无 32dp 最小高度）。 */
@Composable
fun PillBadge(
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    labelColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = RoundedCornerShape(50),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, null, tint = labelColor, modifier = Modifier.size(12.dp))
            }
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                color = labelColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = if (icon != null) 4.dp else 0.dp),
            )
        }
    }
}

/** 分组标题（13sp Medium，中性色，轻字距）。可选 trailing 与标题同行居中对齐。 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val titleStyle =
        MaterialTheme.typography.bodySmall.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
        )
    if (trailing == null) {
        Text(
            title,
            style = titleStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                modifier
                    .padding(top = 20.dp, bottom = 8.dp)
                    .semantics { heading() },
        )
    } else {
        Row(
            modifier.padding(top = 8.dp, bottom = 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = titleStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.weight(1f))
            trailing()
        }
    }
}

/** 居中空状态（72dp 圆形容器图标/加载指示器 + 标题 + 引导文案 + 可选操作按钮）。 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    hint: String? = null,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.padding(horizontal = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(72.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(32.dp),
                    strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    icon,
                    null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        if (hint != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/** 全局 Snackbar：MD3 默认反色（inverseSurface）在深色模式是浅底、观感割裂，改为跟随主题的容器色。 */
@Composable
fun AppSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(hostState, modifier) { data ->
        Snackbar(
            snackbarData = data,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            actionColor = appSnackbarActionColor(),
        )
    }
}

/** 信息条目（标签 + 值）。monospace = false 用于文本型值（中文等），等宽字体会回退系统字体导致观感不齐。 */
@Composable
fun InfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    monospace: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            value,
            style =
                if (monospace) {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    )
                } else {
                    MaterialTheme.typography.bodyMedium
                },
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 顶栏内联搜索框：返回按钮退出搜索、自动获焦、一键清空、软键盘 Search 收起键盘。
 */
@Composable
fun InlineSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val textState = rememberTextFieldState(initialText = query)
    val currentQuery by rememberUpdatedState(query)
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            focusRequester.requestFocus()
        }
    }
    LaunchedEffect(query) {
        if (textState.text.toString() != query) {
            textState.setTextAndPlaceCursorAtEnd(query)
        }
    }
    LaunchedEffect(textState) {
        snapshotFlow { textState.text.toString() }.collect { text ->
            if (text != currentQuery) {
                currentOnQueryChange(text)
            }
        }
    }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                keyboard?.hide()
                onClose()
            },
            modifier = Modifier.dpadFocusRing(shape = CircleShape),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
        }
        Surface(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        state = textState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle =
                            MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        onKeyboardAction = { keyboard?.hide() },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier =
                            Modifier
                                .size(48.dp)
                                .dpadFocusRing(shape = CircleShape),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.common_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 可切换内联搜索栏的顶栏容器：在常规顶栏 [content] 与 [InlineSearchBar] 之间淡入淡出过渡，
 * 关闭搜索时先调用 [onCloseSearch] 再清空查询词。
 */
@Composable
fun SearchableTopBar(
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String = "searchableTopBarMode",
    content: @Composable () -> Unit,
) {
    AnimatedContent(
        targetState = searchActive,
        modifier = modifier,
        transitionSpec = {
            fadeIn(tween(160, easing = FastOutSlowInEasing)) togetherWith
                fadeOut(tween(120))
        },
        label = label,
    ) { searching ->
        if (searching) {
            InlineSearchBar(
                query = query,
                onQueryChange = onQueryChange,
                onClose = {
                    onCloseSearch()
                    onQueryChange("")
                },
                placeholder = placeholder,
            )
        } else {
            content()
        }
    }
}

/**
 * 可折叠分组卡片：标题行可点按展开/收起，右侧展示非零已改计数胶囊 + 旋转箭头。
 */
@Composable
fun CollapsibleCardSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    modifiedCount: Int = 0,
    content: @Composable ColumnScope.() -> Unit,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "collapsibleChevron",
    )
    val stateDesc =
        stringResource(
            if (expanded) R.string.common_expanded else R.string.common_collapsed,
        )
    AppCard(modifier = modifier) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .dpadFocusRing(shape = MaterialTheme.shapes.large)
                        .semantics { stateDescription = stateDesc }
                        .clickable(role = Role.Button, onClick = onToggle)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                if (modifiedCount > 0) {
                    PillBadge(
                        text = stringResource(R.string.editor_modified_count, modifiedCount),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Icon(
                    imageVector = AppIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .size(20.dp)
                            .rotate(chevronRotation),
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
            ) {
                Column(Modifier.padding(bottom = 8.dp)) {
                    content()
                }
            }
        }
    }
}

/** 统一底部弹窗容器：跳过半展开态、顶部 24dp 圆角、纯净 surfaceContainerLowest 底色与统一样式拖拽条。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val globalSecure = LocalGlobalSecureWindowEnabled.current
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        modifier = modifier.statusBarsPadding(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        properties =
            ModalBottomSheetProperties(
                shouldDismissOnBackPress = true,
                securePolicy = if (globalSecure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
            ),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        },
        content = {
            GlobalSecureWindowEffect()
            if (snackbarHostState != null) {
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        content()
                    }
                    AppSnackbarHost(
                        hostState = snackbarHostState,
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding(),
                    )
                }
            } else {
                content()
            }
        },
    )
}
