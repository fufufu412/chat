package com.example.chat.ui.official.fitness.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.official.fitness.theme.FitnessColors
import androidx.compose.ui.platform.LocalConfiguration

/**
 * 今日步数 Card - 左右布局，圆环占一半宽度
 * 面板高度 = 面板宽度的一半
 */
@Composable
fun TodayStepsCard(
    steps: Int,
    stepGoal: Int,
    distance: Float,
    calories: Int,
    activeMinutes: Int,
    modifier: Modifier = Modifier
) {
    // 动画进度
    val animatedProgress by animateFloatAsState(
        targetValue = if (stepGoal > 0) (steps.toFloat() / stepGoal).coerceIn(0f, 1f) else 0f,
        animationSpec = tween(
            durationMillis = 1000,
            easing = FastOutSlowInEasing
        ),
        label = "progress"
    )

    // 动画步数
    val animatedSteps by animateIntAsState(
        targetValue = steps,
        animationSpec = tween(
            durationMillis = 800,
            easing = FastOutSlowInEasing
        ),
        label = "steps"
    )

    // 计算卡片尺寸
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val cardWidth = screenWidth - 32.dp  // 减去左右 padding
    val cardHeight = cardWidth / 2 + 60.dp  // 增大面板高度
    // 圆环大小基于 0.618 部分的宽度计算，留出 padding
    val ringSize = (cardWidth * 0.618f) - 32.dp  // 圆环在 0.618 部分居中，留出边距

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        // 标题
        Text(
            text = "今日运动",
            style = MaterialTheme.typography.titleMedium,
            color = FitnessColors.TextPrimary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )

        // 内容卡片 - 背景与主界面一致
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .height(cardHeight - 40.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = FitnessColors.Background
            ),
            elevation = CardDefaults.cardElevation(
                defaultElevation = 0.dp
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧：进度环 + 目标信息（占 0.618 黄金比例）
                Column(
                    modifier = Modifier
                        .weight(0.618f)
                        .fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    // 进度环
                    Box(
                        modifier = Modifier.size(ringSize),
                        contentAlignment = Alignment.Center
                    ) {
                        StepProgressRing(
                            progress = animatedProgress,
                            size = ringSize,
                            strokeWidth = 12.dp  // 增大圆环条纹宽度
                        )

                        // 中心步数
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = animatedSteps.toString(),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontSize = (ringSize.value * 0.22).sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = FitnessColors.TextPrimary
                            )
                            Text(
                                text = "步",
                                style = MaterialTheme.typography.labelSmall,
                                color = FitnessColors.TextSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // 目标步数和进度
                    Text(
                        text = "目标 $stepGoal 步 · ${(animatedProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = FitnessColors.Primary,
                        fontWeight = FontWeight.Medium
                    )
                }

                // 右侧：统计信息（占 1-0.618 = 0.382）
                Column(
                    modifier = Modifier
                        .weight(0.382f)
                        .fillMaxHeight()
                        .padding(start = 8.dp),
                    verticalArrangement = Arrangement.SpaceEvenly
                ) {
                    // 三项统计 - 放大显示
                    StatItemLarge(
                        icon = { DistanceIcon() },
                        value = String.format("%.2f", distance / 1000),
                        unit = "公里",
                        iconColor = FitnessColors.Primary
                    )

                    StatItemLarge(
                        icon = { CaloriesIcon() },
                        value = calories.toString(),
                        unit = "千卡",
                        iconColor = FitnessColors.AccentWarm
                    )

                    StatItemLarge(
                        icon = { TimeIcon() },
                        value = activeMinutes.toString(),
                        unit = "分钟",
                        iconColor = FitnessColors.Accent
                    )
                }
            }
        }
    }
}

/**
 * 紧凑型统计项组件 - 左右结构
 */
@Composable
fun StatItemCompact(
    icon: @Composable () -> Unit,
    value: String,
    unit: String,
    iconColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(iconColor.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium
            ),
            color = FitnessColors.TextPrimary
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = unit,
            style = MaterialTheme.typography.labelSmall,
            color = FitnessColors.TextSecondary
        )
    }
}

/**
 * 大型统计项组件 - 放大显示
 */
@Composable
fun StatItemLarge(
    icon: @Composable () -> Unit,
    value: String,
    unit: String,
    iconColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(iconColor.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            ),
            color = FitnessColors.TextPrimary
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = unit,
            style = MaterialTheme.typography.bodyMedium,
            color = FitnessColors.TextSecondary
        )
    }
}

/**
 * 渐变进度环组件
 */
@Composable
fun StepProgressRing(
    progress: Float,
    size: androidx.compose.ui.unit.Dp = 100.dp,
    strokeWidth: androidx.compose.ui.unit.Dp = 8.dp,
    modifier: Modifier = Modifier
) {
    val gradient = Brush.linearGradient(
        colors = listOf(
            FitnessColors.ProgressGradientStart,
            FitnessColors.ProgressGradientEnd
        ),
        start = Offset(0f, 0f),
        end = Offset(size.value * 2, size.value * 2)
    )

    val backgroundGradient = Brush.linearGradient(
        colors = listOf(
            FitnessColors.SurfaceVariant,
            FitnessColors.SurfaceVariant.copy(alpha = 0.5f)
        )
    )

    Canvas(
        modifier = modifier.size(size)
    ) {
        val strokeWidthPx = strokeWidth.toPx()
        val radius = (size.toPx() - strokeWidthPx) / 2
        val center = Offset(size.toPx() / 2, size.toPx() / 2)

        // 背景圆环
        drawCircle(
            brush = backgroundGradient,
            radius = radius,
            center = center,
            style = Stroke(width = strokeWidthPx)
        )

        // 进度圆环（从顶部开始，顺时针）
        if (progress > 0) {
            val sweepAngle = 360f * progress
            drawArc(
                brush = gradient,
                startAngle = -90f,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = Offset(
                    center.x - radius,
                    center.y - radius
                ),
                size = Size(radius * 2, radius * 2),
                style = Stroke(
                    width = strokeWidthPx,
                    cap = StrokeCap.Round
                )
            )
        }
    }
}

// 图标组件
@Composable
fun DistanceIcon() {
    Canvas(modifier = Modifier.size(18.dp)) {
        val path = Path().apply {
            moveTo(0f, size.height * 0.7f)
            lineTo(size.width * 0.3f, size.height * 0.3f)
            lineTo(size.width * 0.7f, size.height * 0.6f)
            lineTo(size.width, size.height * 0.2f)
        }
        drawPath(
            path = path,
            color = FitnessColors.Primary,
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
fun CaloriesIcon() {
    Canvas(modifier = Modifier.size(18.dp)) {
        val path = Path().apply {
            moveTo(size.width * 0.5f, 0f)
            cubicTo(
                size.width * 0.3f, size.height * 0.3f,
                size.width * 0.2f, size.height * 0.5f,
                size.width * 0.3f, size.height * 0.8f
            )
            cubicTo(
                size.width * 0.4f, size.height,
                size.width * 0.6f, size.height,
                size.width * 0.7f, size.height * 0.8f
            )
            cubicTo(
                size.width * 0.8f, size.height * 0.5f,
                size.width * 0.7f, size.height * 0.3f,
                size.width * 0.5f, 0f
            )
        }
        drawPath(
            path = path,
            color = FitnessColors.AccentWarm,
            style = Fill
        )
    }
}

@Composable
fun TimeIcon() {
    Canvas(modifier = Modifier.size(18.dp)) {
        drawCircle(
            color = FitnessColors.Accent,
            radius = size.minDimension / 2 - 2.dp.toPx(),
            center = Offset(size.width / 2, size.height / 2),
            style = Stroke(width = 2.dp.toPx())
        )
        drawLine(
            color = FitnessColors.Accent,
            start = Offset(size.width / 2, size.height / 2),
            end = Offset(size.width / 2, size.height * 0.3f),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = FitnessColors.Accent,
            start = Offset(size.width / 2, size.height / 2),
            end = Offset(size.width * 0.7f, size.height / 2),
            strokeWidth = 1.5.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

// Preview
@Composable
fun TodayStepsCardPreview() {
    TodayStepsCard(
        steps = 8542,
        stepGoal = 10000,
        distance = 5800f,
        calories = 320,
        activeMinutes = 45
    )
}