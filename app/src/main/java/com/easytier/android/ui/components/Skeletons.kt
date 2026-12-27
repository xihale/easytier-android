package com.easytier.android.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * 统一的渐进式占位呼吸动画：在 surfaceContainerHigh 与 surfaceContainerHighest 之间
 * 做低眩光慢速插值，避免硬切闪烁，也避免每帧创建渐变 Shader 带来的开销。
 */
@Composable
fun rememberSkeletonPulseColor(
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    highlightColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
): Color {
    val transition = rememberInfiniteTransition(label = "skeleton_pulse")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "skeleton_pulse_progress",
    )
    return lerp(baseColor, highlightColor, progress)
}

/** 通用骨架占位色块，尺寸与目标内容对齐以消除加载完成时的布局跳动。 */
@Composable
fun SkeletonBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(6.dp),
    color: Color = rememberSkeletonPulseColor(),
) {
    Box(
        modifier =
            modifier
                .clip(shape)
                .background(color),
    )
}

/** 模拟分组表单卡片（标签 + 输入框占位），用于配置编辑器等异步加载表单页。 */
@Composable
fun SkeletonFormSection(
    fieldCount: Int = 3,
    modifier: Modifier = Modifier,
) {
    val placeholderColor = rememberSkeletonPulseColor()
    Column(modifier = modifier.fillMaxWidth()) {
        SkeletonBox(
            modifier =
                Modifier
                    .padding(horizontal = 4.dp, vertical = 10.dp)
                    .width(88.dp)
                    .height(12.dp),
            shape = RoundedCornerShape(5.dp),
            color = placeholderColor,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                repeat(fieldCount) { index ->
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SkeletonBox(
                            modifier =
                                Modifier
                                    .width(if (index % 2 == 0) 96.dp else 120.dp)
                                    .height(12.dp),
                            shape = RoundedCornerShape(5.dp),
                            color = placeholderColor,
                        )
                        SkeletonBox(
                            modifier =
                                Modifier
                                    .fillMaxWidth(if (index == fieldCount - 1) 0.72f else 1f)
                                    .height(40.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = placeholderColor,
                        )
                    }
                    if (index < fieldCount - 1) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 模拟分应用代理列表项（40dp 图标 + 名称/包名 + 勾选框占位），严格对齐 InstalledAppRow 高度。 */
@Composable
fun SkeletonAppRow(
    modifier: Modifier = Modifier,
    nameFraction: Float = 0.42f,
    packageFraction: Float = 0.65f,
) {
    val placeholderColor = rememberSkeletonPulseColor()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SkeletonBox(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(10.dp),
                color = placeholderColor,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SkeletonBox(
                    modifier =
                        Modifier
                            .fillMaxWidth(nameFraction)
                            .height(14.dp),
                    shape = RoundedCornerShape(5.dp),
                    color = placeholderColor,
                )
                SkeletonBox(
                    modifier =
                        Modifier
                            .fillMaxWidth(packageFraction)
                            .height(11.dp),
                    shape = RoundedCornerShape(5.dp),
                    color = placeholderColor,
                )
            }
            SkeletonBox(
                modifier = Modifier.size(20.dp),
                shape = RoundedCornerShape(5.dp),
                color = placeholderColor,
            )
        }
    }
}

/** 模拟 TOML 代码预览行占位，保留与代码区一致的内边距与行高节奏。 */
@Composable
fun SkeletonCodeLines(
    modifier: Modifier = Modifier,
    lineCount: Int = 9,
    color: Color = rememberSkeletonPulseColor(),
) {
    val widths = listOf(0.58f, 0.82f, 0.66f, 0.44f, 0.76f, 0.90f, 0.52f, 0.71f, 0.38f)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(lineCount) { idx ->
            SkeletonBox(
                modifier =
                    Modifier
                        .fillMaxWidth(widths[idx % widths.size])
                        .height(12.dp),
                shape = RoundedCornerShape(4.dp),
                color = color,
            )
        }
    }
}

/** 模拟二维码生成时的固定尺寸占位框，避免位图就绪时弹窗高度跳动。 */
@Composable
fun SkeletonQrPlaceholder(modifier: Modifier = Modifier) {
    val placeholderColor = rememberSkeletonPulseColor()
    Box(
        modifier =
            modifier
                .size(200.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(20.dp),
    ) {
        // 三个定位角方块占位，贴合真实二维码轮廓
        SkeletonBox(
            modifier =
                Modifier
                    .size(44.dp)
                    .align(Alignment.TopStart),
            shape = RoundedCornerShape(8.dp),
            color = placeholderColor,
        )
        SkeletonBox(
            modifier =
                Modifier
                    .size(44.dp)
                    .align(Alignment.TopEnd),
            shape = RoundedCornerShape(8.dp),
            color = placeholderColor,
        )
        SkeletonBox(
            modifier =
                Modifier
                    .size(44.dp)
                    .align(Alignment.BottomStart),
            shape = RoundedCornerShape(8.dp),
            color = placeholderColor,
        )
        Column(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .graphicsLayer { alpha = 0.85f },
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SkeletonBox(Modifier.size(16.dp), RoundedCornerShape(4.dp), placeholderColor)
                SkeletonBox(Modifier.size(16.dp), RoundedCornerShape(4.dp), placeholderColor)
                SkeletonBox(Modifier.size(16.dp), RoundedCornerShape(4.dp), placeholderColor)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SkeletonBox(Modifier.size(16.dp), RoundedCornerShape(4.dp), placeholderColor)
                SkeletonBox(Modifier.size(16.dp), RoundedCornerShape(4.dp), placeholderColor)
            }
        }
        Spacer(Modifier.height(0.dp))
    }
}
