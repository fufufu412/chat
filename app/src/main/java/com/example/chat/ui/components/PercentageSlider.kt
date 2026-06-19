package com.example.chat.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.role.config.theme.MorandiColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 现代化简约风百分比滑动框
 *
 * 设计要点：
 * - 细圆角轨道（6dp 高），左侧渐变填充进度
 * - 大圆 thumb（22dp）带阴影，松手后吸附到 step 的倍数
 * - thumb 顶部浮起数值气泡（仅拖动时显示，带引线）
 * - 左右端点圆点刻度
 * - 颜色完全可定制，未激活部分用主色 12% 透明
 *
 * @param value 当前百分比 0-100
 * @param onValueChange 拖动结束后的回调（吸附到 step）
 * @param tint 主题色（用于轨道填充、thumb、数值气泡）
 * @param valueRange 取值范围
 * @param step 吸附步长，默认 5
 * @param showBubble 是否显示拖动气泡
 * @param trackHeight 轨道高度
 * @param thumbDiameter thumb 直径
 * @param enabled 是否启用
 */
@Composable
fun PercentageSlider(
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MorandiColors.Primary,
    valueRange: IntRange = 0..100,
    step: Int = 5,
    showBubble: Boolean = true,
    trackHeight: Dp = 6.dp,
    thumbDiameter: Dp = 22.dp,
    enabled: Boolean = true
) {
    val min = valueRange.first
    val max = valueRange.last
    val range = (max - min).coerceAtLeast(1)
    val scope = rememberCoroutineScope()

    // 当前比例（0-1），用于绘制
    val fraction = (value - min).toFloat() / range.toFloat()
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val animatedFraction = remember { Animatable(fraction) }

    // 当 value 从外部改变时同步动画
    LaunchedEffect(value) {
        if (dragFraction == null) {
            animatedFraction.snapTo((value - min).toFloat() / range.toFloat())
        }
    }

    val displayFraction = dragFraction ?: animatedFraction.value
    val isDragging = dragFraction != null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .pointerInput(enabled, min, max, step) {
                detectTapGestures { offset ->
                    if (!enabled) return@detectTapGestures
                    val newFrac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    val newValue = (min + newFrac * range).roundToInt()
                    onValueChange(snapToStep(newValue, step, min, max))
                }
            }
            .pointerInput(enabled, min, max, step) {
                detectDragGestures(
                    onDragStart = { offset ->
                        if (!enabled) return@detectDragGestures
                        dragFraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        val f = dragFraction
                        if (f != null) {
                            val newValue = (min + f * range).roundToInt()
                            val snapped = snapToStep(newValue, step, min, max)
                            onValueChange(snapped)
                            scope.launch {
                                animatedFraction.snapTo((snapped - min).toFloat() / range.toFloat())
                            }
                        }
                        dragFraction = null
                    },
                    onDragCancel = { dragFraction = null },
                    onDrag = { change, _ ->
                        if (!enabled) return@detectDragGestures
                        change.consume()
                        dragFraction = (change.position.x / size.width.toFloat())
                            .coerceIn(0f, 1f)
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(48.dp)) {
            val trackY = size.height / 2f
            val trackHalfHeight = trackHeight.toPx() / 2f
            val thumbR = thumbDiameter.toPx() / 2f
            val leftBound = thumbR
            val rightBound = size.width - thumbR
            val trackWidth = rightBound - leftBound
            val centerX = leftBound + displayFraction * trackWidth

            // 1) 整条未激活轨道
            drawLine(
                color = tint.copy(alpha = 0.12f),
                start = Offset(leftBound, trackY),
                end = Offset(rightBound, trackY),
                strokeWidth = trackHeight.toPx(),
                cap = StrokeCap.Round
            )
            // 2) 已激活轨道（从左端渐变到 centerX）
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(tint.copy(alpha = 0.7f), tint),
                    startX = leftBound,
                    endX = centerX
                ),
                start = Offset(leftBound, trackY),
                end = Offset(centerX, trackY),
                strokeWidth = trackHeight.toPx(),
                cap = StrokeCap.Round
            )
            // 3) 左右端点圆点
            drawCircle(
                color = tint.copy(alpha = 0.3f),
                radius = trackHalfHeight + 1f,
                center = Offset(leftBound, trackY)
            )
            drawCircle(
                color = tint.copy(alpha = 0.3f),
                radius = trackHalfHeight + 1f,
                center = Offset(rightBound, trackY)
            )
            // 4) thumb — 白色圆形 + 主色描边
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(centerX, trackY)
            )
            drawCircle(
                color = tint,
                radius = thumbR,
                center = Offset(centerX, trackY),
                style = Stroke(width = 2.dp.toPx())
            )
            // 5) 中心小圆点强调
            drawCircle(
                color = tint,
                radius = 3.dp.toPx(),
                center = Offset(centerX, trackY)
            )

            // 6) 拖动时浮起气泡
            if (showBubble && isDragging) {
                val bubbleRadius = 16.dp.toPx()
                val bubbleCenterY = trackY - thumbR - bubbleRadius - 4.dp.toPx()
                // 引线
                drawLine(
                    color = tint,
                    start = Offset(centerX, trackY - thumbR - 2.dp.toPx()),
                    end = Offset(centerX, bubbleCenterY + bubbleRadius - 2.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
                // 气泡圆角矩形
                val bubbleSize = Size(bubbleRadius * 2.2f, bubbleRadius * 1.5f)
                val bubbleTopLeft = Offset(
                    centerX - bubbleSize.width / 2f,
                    bubbleCenterY - bubbleSize.height / 2f
                )
                drawRoundRect(
                    color = tint,
                    topLeft = bubbleTopLeft,
                    size = bubbleSize,
                    cornerRadius = CornerRadius(
                        bubbleRadius * 0.6f,
                        bubbleRadius * 0.6f
                    )
                )
                // 气泡内数值
                val displayValue = (min + displayFraction * range).roundToInt()
                drawContext.canvas.nativeCanvas.apply {
                    val paint = android.graphics.Paint().apply {
                        color = android.graphics.Color.WHITE
                        textSize = 12.sp.toPx()
                        textAlign = android.graphics.Paint.Align.CENTER
                        isAntiAlias = true
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    }
                    val text = "$displayValue%"
                    val fontMetrics = paint.fontMetrics
                    val textY = bubbleCenterY - (fontMetrics.ascent + fontMetrics.descent) / 2f
                    drawText(text, centerX, textY, paint)
                }
            }
        }
    }
}

/**
 * 吸附到 step 的倍数
 */
private fun snapToStep(value: Int, step: Int, min: Int, max: Int): Int {
    if (step <= 1) return value.coerceIn(min, max)
    val snapped = ((value + step / 2) / step) * step
    return snapped.coerceIn(min, max)
}

/**
 * 完整带标签和数值的滑动框
 *
 * 包含：标签 / 描述 / 当前数值 / 滑动条 / 端点提示
 */
@Composable
fun LabeledPercentageSlider(
    label: String,
    description: String,
    value: Int,
    lowLabel: String,
    highLabel: String,
    tint: Color,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: IntRange = 0..100,
    step: Int = 5,
    showBubble: Boolean = true
) {
    Column(modifier = modifier) {
        // 标签行：仅在 label 非空时显示，避免空 Text 导致布局异常
        if (label.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        label,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MorandiColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (description.isNotBlank()) {
                        Text(
                            description,
                            fontSize = 11.sp,
                            color = MorandiColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    "$value%",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = tint,
                    maxLines = 1
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        PercentageSlider(
            value = value,
            onValueChange = onValueChange,
            tint = tint,
            valueRange = valueRange,
            step = step,
            showBubble = showBubble
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(lowLabel, fontSize = 11.sp, color = MorandiColors.TextHint)
            Text(highLabel, fontSize = 11.sp, color = MorandiColors.TextHint)
        }
    }
}
