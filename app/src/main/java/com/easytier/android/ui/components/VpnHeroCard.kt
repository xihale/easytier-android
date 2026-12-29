package com.easytier.android.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors

/**
 * 扁平服务状态面板（"Calm Instrument"）：取代旧深蓝渐变 Hero 横幅。
 * 纯净 surface 圆角面板（16dp），无渐变、无描边、无背景装饰线、无竖分割线。
 * - 顶行：状态指示（启动中转圈 / 运行中绿点呼吸 / 离线黄点 / 停止灰点）+ 简洁状态文案 + 标准 Switch。
 * - 展开主行：24sp SemiBold 等宽 tabular-nums 虚拟 IPv4。
 * - 展开底行：3 列均匀排布的等宽轻量指标，靠留白呼吸。
 */
@Composable
fun ServiceHeroCard(
    lifecycleState: ServiceLifecycleState,
    statusText: String,
    headline: String?,
    stats: List<String>,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val haptics = rememberHaptics()
    val serviceLabel = stringResource(R.string.hero_service_cd)
    val statusColors = LocalStatusColors.current
    val shape = MaterialTheme.shapes.large
    val isActive = lifecycleState != ServiceLifecycleState.Stopped
    val dotColor =
        when (lifecycleState) {
            ServiceLifecycleState.Running -> statusColors.success
            ServiceLifecycleState.Offline -> statusColors.warning
            ServiceLifecycleState.Starting -> statusColors.warning
            ServiceLifecycleState.Stopped -> MaterialTheme.colorScheme.outline
        }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .dpadFocusRing(
                    shape = shape,
                    includeDescendants = onClick == null,
                ).clip(shape)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier.size(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (lifecycleState == ServiceLifecycleState.Starting) {
                            CircularProgressIndicator(
                                modifier =
                                    Modifier
                                        .size(12.dp)
                                        .testTag("hero_connecting_indicator"),
                                strokeWidth = 1.8.dp,
                                color = statusColors.warning,
                            )
                        } else {
                            StatusDot(
                                color = dotColor,
                                size = 8.dp,
                                pulse = lifecycleState == ServiceLifecycleState.Running,
                                modifier = Modifier.testTag("hero_status_dot_${lifecycleState.name.lowercase()}"),
                            )
                        }
                    }
                    AnimatedContent(
                        targetState = statusText,
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                        label = "heroStatusText",
                    ) { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color =
                                if (isActive) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Switch(
                    checked = isActive,
                    onCheckedChange = {
                        haptics.toggle(it)
                        onToggle(it)
                    },
                    colors = appSwitchColors(),
                    modifier =
                        Modifier
                            .dpadFocusRing(shape = CircleShape)
                            .semantics { contentDescription = serviceLabel },
                )
            }

            AnimatedVisibility(
                visible = headline != null,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
            ) {
                val displayHeadline = headline.orEmpty()
                val isIpLike = displayHeadline.contains('.') && displayHeadline.length < 21
                Column {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = displayHeadline,
                        style =
                            MaterialTheme.typography.headlineSmall.copy(
                                fontSize = 24.sp,
                                lineHeight = 30.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.2).sp,
                                fontFamily = if (isIpLike) FontFamily.Monospace else null,
                                fontFeatureSettings = if (isIpLike) "tnum" else null,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            AnimatedVisibility(
                visible = stats.isNotEmpty(),
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    stats.forEachIndexed { index, text ->
                        HeroStatColumn(
                            text = text,
                            icon = heroStatIcon(index),
                            iconContentDescription = heroStatIconContentDescription(index),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

/** 按顺序为统计列配图标：[Work、ArrowUpward、ArrowDownward]，超出数量不配。 */
private fun heroStatIcon(index: Int): ImageVector? =
    when (index) {
        0 -> AppIcons.Work
        1 -> AppIcons.ArrowUpward
        2 -> AppIcons.ArrowDownward
        else -> null
    }

/** 为上行/下行方向箭头提供 TalkBack 语义标签，避免读屏丢失收发方向。 */
@Composable
private fun heroStatIconContentDescription(index: Int): String? =
    when (index) {
        1 -> stringResource(R.string.a11y_hero_stat_tx)
        2 -> stringResource(R.string.a11y_hero_stat_rx)
        else -> null
    }

/** 单列轻量遥测指标：单色小图标 + 等宽 tnum 文本，无竖线分隔。 */
@Composable
private fun HeroStatColumn(
    text: String,
    icon: ImageVector?,
    iconContentDescription: String?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = iconContentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = text,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
