package com.easytier.android.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.easytier.android.R
import com.easytier.android.util.Format

/** 极简双线面积速率图（下行 primary / 上行 tertiary，无噪点网格线，平滑贝塞尔曲线 + 末端锚点）。 */
@Composable
fun RateChart(
    rxHistory: List<Long>,
    txHistory: List<Long>,
    modifier: Modifier = Modifier,
    maxPoints: Int = 60,
    contentDescription: String? = null,
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.tertiary
    val baselineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val chartDescription =
        contentDescription
            ?: if (rxHistory.isEmpty() && txHistory.isEmpty()) {
                stringResource(R.string.a11y_rate_chart_empty)
            } else {
                val latestRx = rxHistory.lastOrNull() ?: 0L
                val latestTx = txHistory.lastOrNull() ?: 0L
                stringResource(
                    R.string.a11y_rate_chart_summary,
                    Format.bps(latestRx),
                    Format.bps(latestTx),
                )
            }

    val strokeWidthPx = with(LocalDensity.current) { 2.dp.toPx() }
    val lineStroke =
        remember(strokeWidthPx) {
            Stroke(width = strokeWidthPx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
    val linePath = remember { Path() }
    val areaPath = remember { Path() }
    val rxBrush =
        remember(lineColor) {
            Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.16f), Color.Transparent))
        }
    val txBrush =
        remember(secondary) {
            Brush.verticalGradient(listOf(secondary.copy(alpha = 0.09f), Color.Transparent))
        }

    // 两条曲线共用一个量程（取各自最大值的较大者），平滑过渡量程跳变
    val rawMax =
        remember(rxHistory, txHistory, maxPoints) {
            val rxOffset = (rxHistory.size - maxPoints).coerceAtLeast(0)
            var rxMax = 0L
            for (i in rxOffset until rxHistory.size) {
                val v = rxHistory[i]
                if (v > rxMax) rxMax = v
            }
            val txOffset = (txHistory.size - maxPoints).coerceAtLeast(0)
            var txMax = 0L
            for (i in txOffset until txHistory.size) {
                val v = txHistory[i]
                if (v > txMax) txMax = v
            }
            maxOf(rxMax, txMax).coerceAtLeast(1024L).toFloat()
        }
    val maxV by animateFloatAsState(
        targetValue = rawMax,
        animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
        label = "rateChartMaxScale",
    )

    Canvas(
        modifier
            .fillMaxWidth()
            .height(104.dp)
            .semantics { this.contentDescription = chartDescription },
    ) {
        val n = maxOf(rxHistory.size, txHistory.size)
        // 仅保留极轻底线承托面积图，不绘制水平网格线以保持 Instrument 风格纯净
        drawLine(
            color = baselineColor,
            start = Offset(0f, size.height),
            end = Offset(size.width, size.height),
            strokeWidth = 0.75.dp.toPx(),
        )
        if (n == 0) return@Canvas

        val topPad = 6.dp.toPx()
        val usableHeight = (size.height - topPad).coerceAtLeast(1f)
        val dotRadius = 3.dp.toPx()
        val haloRadius = 6.dp.toPx()

        drawSeries(txHistory, secondary, txBrush, maxPoints, maxV, usableHeight, dotRadius, haloRadius, linePath, areaPath, lineStroke)
        drawSeries(rxHistory, lineColor, rxBrush, maxPoints, maxV, usableHeight, dotRadius, haloRadius, linePath, areaPath, lineStroke)
    }
}

private fun DrawScope.drawSeries(
    series: List<Long>,
    color: Color,
    brush: Brush?,
    maxPoints: Int,
    maxV: Float,
    usableHeight: Float,
    dotRadius: Float,
    haloRadius: Float,
    linePath: Path,
    areaPath: Path,
    lineStroke: Stroke,
) {
    if (series.isEmpty()) return
    val startIdx = (series.size - maxPoints).coerceAtLeast(0)
    val count = series.size - startIdx
    if (count == 0) return
    if (count == 1) {
        val v = series[startIdx]
        val ratio = (v.toFloat() / maxV).coerceIn(0f, 1f)
        val center = Offset(size.width * 0.5f, size.height - ratio * usableHeight * 0.92f)
        drawCircle(color.copy(alpha = 0.22f), radius = haloRadius, center = center)
        drawCircle(color, radius = dotRadius, center = center)
        return
    }
    val step = size.width / (count - 1).coerceAtLeast(1)
    linePath.reset()
    var prevX = 0f
    var prevY = size.height
    for (i in 0 until count) {
        val v = series[startIdx + i]
        val ratio = (v.toFloat() / maxV).coerceIn(0f, 1f)
        val x = i * step
        val y = size.height - ratio * usableHeight * 0.92f
        if (i == 0) {
            linePath.moveTo(x, y)
        } else {
            // 水平中点控制点的三次贝塞尔：平滑过渡且严格单调不越界
            val midX = (prevX + x) * 0.5f
            linePath.cubicTo(midX, prevY, midX, y, x, y)
        }
        prevX = x
        prevY = y
    }
    if (brush != null) {
        areaPath.reset()
        areaPath.addPath(linePath)
        areaPath.lineTo(prevX, size.height)
        areaPath.lineTo(0f, size.height)
        areaPath.close()
        drawPath(areaPath, brush)
    }
    drawPath(
        linePath,
        color,
        style = lineStroke,
    )
    // 末端采样点锚点
    val endCenter = Offset(prevX, prevY)
    drawCircle(color.copy(alpha = 0.22f), radius = haloRadius, center = endCenter)
    drawCircle(color, radius = dotRadius, center = endCenter)
}

/**
 * 紧凑单线延迟折线图（基于 RateChart 风格）：平滑三次贝塞尔曲线 + 渐变面积 + 末端锚点。
 */
@Composable
fun LatencySparkline(
    samples: List<Long>,
    lineColor: Color,
    modifier: Modifier = Modifier,
    maxPoints: Int = 30,
    contentDescription: String? = null,
) {
    val baselineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val chartDescription =
        contentDescription
            ?: if (samples.isEmpty()) {
                stringResource(R.string.a11y_latency_chart_empty)
            } else {
                val startIdx = (samples.size - maxPoints).coerceAtLeast(0)
                var minSample = Long.MAX_VALUE
                var maxSample = Long.MIN_VALUE
                for (i in startIdx until samples.size) {
                    val v = samples[i]
                    if (v < minSample) minSample = v
                    if (v > maxSample) maxSample = v
                }
                stringResource(
                    R.string.a11y_latency_chart_summary,
                    samples.last(),
                    minSample,
                    maxSample,
                )
            }
    val strokeWidthPx = with(LocalDensity.current) { 2.dp.toPx() }
    val lineStroke =
        remember(strokeWidthPx) {
            Stroke(width = strokeWidthPx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
    val linePath = remember { Path() }
    val areaPath = remember { Path() }
    val areaBrush =
        remember(lineColor) {
            Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.18f), Color.Transparent))
        }

    val rawMax =
        remember(samples, maxPoints) {
            val offset = (samples.size - maxPoints).coerceAtLeast(0)
            var peak = 0L
            for (i in offset until samples.size) {
                val v = samples[i]
                if (v > peak) peak = v
            }
            peak.coerceAtLeast(20L).toFloat()
        }
    val maxV by animateFloatAsState(
        targetValue = rawMax,
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "latencySparklineMaxScale",
    )

    Canvas(
        modifier
            .fillMaxWidth()
            .height(72.dp)
            .semantics { this.contentDescription = chartDescription },
    ) {
        drawLine(
            color = baselineColor,
            start = Offset(0f, size.height),
            end = Offset(size.width, size.height),
            strokeWidth = 0.75.dp.toPx(),
        )
        if (samples.isEmpty()) return@Canvas

        val topPad = 6.dp.toPx()
        val usableHeight = (size.height - topPad).coerceAtLeast(1f)
        val dotRadius = 3.dp.toPx()
        val haloRadius = 6.dp.toPx()

        if (samples.size == 1) {
            val ratio = (samples[0].toFloat() / maxV).coerceIn(0f, 1f)
            val center = Offset(size.width * 0.5f, size.height - ratio * usableHeight * 0.92f)
            drawCircle(lineColor.copy(alpha = 0.22f), radius = haloRadius, center = center)
            drawCircle(lineColor, radius = dotRadius, center = center)
            return@Canvas
        }

        drawSeries(
            series = samples,
            color = lineColor,
            brush = areaBrush,
            maxPoints = maxPoints,
            maxV = maxV,
            usableHeight = usableHeight,
            dotRadius = dotRadius,
            haloRadius = haloRadius,
            linePath = linePath,
            areaPath = areaPath,
            lineStroke = lineStroke,
        )
    }
}
