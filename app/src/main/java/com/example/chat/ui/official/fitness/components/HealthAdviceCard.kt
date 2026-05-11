package com.example.chat.ui.official.fitness.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.official.fitness.theme.FitnessColors

/**
 * 健康建议数据类
 */
data class HealthAdvice(
    val title: String,
    val content: String,
    val iconType: AdviceIconType,
    val iconColor: Color,
    val packageName: String? = null  // 可选：点击后打开的应用包名
)

/**
 * 图标类型枚举
 */
enum class AdviceIconType {
    WALK,
    WATER,
    SLEEP,
    HEART,
    FOOD
}

/**
 * 健康建议卡片组件
 */
@Composable
fun HealthAdviceCard(
    advice: HealthAdvice,
    onClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    // 点击缩放动画
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.98f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "scale"
    )

    Card(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) { onClick() },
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
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左侧图标
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                advice.iconColor.copy(alpha = 0.15f),
                                advice.iconColor.copy(alpha = 0.05f)
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                AdviceIcon(
                    iconType = advice.iconType,
                    color = advice.iconColor
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            // 中间内容
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = advice.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = FitnessColors.TextPrimary,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = advice.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = FitnessColors.TextSecondary,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

/**
 * 健康建议图标
 */
@Composable
fun AdviceIcon(
    iconType: AdviceIconType,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(22.dp)) {
        when (iconType) {
            AdviceIconType.WALK -> {
                // 步行图标
                val path = Path().apply {
                    // 头部
                    moveTo(size.width * 0.5f, size.height * 0.1f)
                    relativeMoveTo(0f, 0f)
                    // 身体
                    moveTo(size.width * 0.5f, size.height * 0.25f)
                    relativeLineTo(0f, size.height * 0.3f)
                    // 左腿
                    relativeMoveTo(0f, size.height * 0.3f)
                    relativeLineTo(-size.width * 0.2f, size.height * 0.35f)
                    // 右腿
                    moveTo(size.width * 0.5f, size.height * 0.55f)
                    relativeLineTo(size.width * 0.2f, size.height * 0.35f)
                    // 左臂
                    moveTo(size.width * 0.5f, size.height * 0.3f)
                    relativeLineTo(-size.width * 0.25f, size.height * 0.2f)
                    // 右臂
                    moveTo(size.width * 0.5f, size.height * 0.3f)
                    relativeLineTo(size.width * 0.25f, size.height * 0.15f)
                }
                drawPath(
                    path = path,
                    color = color,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 2.5.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round
                    )
                )
            }
            AdviceIconType.WATER -> {
                // 水滴图标
                val path = Path().apply {
                    moveTo(size.width * 0.5f, 0f)
                    cubicTo(
                        size.width * 0.3f, size.height * 0.35f,
                        size.width * 0.2f, size.height * 0.55f,
                        size.width * 0.3f, size.height * 0.75f
                    )
                    cubicTo(
                        size.width * 0.4f, size.height,
                        size.width * 0.6f, size.height,
                        size.width * 0.7f, size.height * 0.75f
                    )
                    cubicTo(
                        size.width * 0.8f, size.height * 0.55f,
                        size.width * 0.7f, size.height * 0.35f,
                        size.width * 0.5f, 0f
                    )
                }
                drawPath(
                    path = path,
                    color = color,
                    style = androidx.compose.ui.graphics.drawscope.Fill
                )
            }
            AdviceIconType.SLEEP -> {
                // 月亮图标
                val path = Path().apply {
                    moveTo(size.width * 0.7f, size.height * 0.1f)
                    arcTo(
                        rect = androidx.compose.ui.geometry.Rect(
                            left = 0f,
                            top = 0f,
                            right = size.width,
                            bottom = size.height
                        ),
                        startAngleDegrees = 45f,
                        sweepAngleDegrees = -270f,
                        forceMoveTo = true
                    )
                }
                drawPath(
                    path = path,
                    color = color,
                    style = androidx.compose.ui.graphics.drawscope.Fill
                )
            }
            AdviceIconType.HEART -> {
                // 心形图标
                val path = Path().apply {
                    moveTo(size.width * 0.5f, size.height * 0.85f)
                    cubicTo(
                        size.width * 0.15f, size.height * 0.55f,
                        0f, size.height * 0.35f,
                        size.width * 0.25f, size.height * 0.15f
                    )
                    cubicTo(
                        size.width * 0.4f, size.height * 0.05f,
                        size.width * 0.5f, size.height * 0.2f,
                        size.width * 0.5f, size.height * 0.3f
                    )
                    cubicTo(
                        size.width * 0.5f, size.height * 0.2f,
                        size.width * 0.6f, size.height * 0.05f,
                        size.width * 0.75f, size.height * 0.15f
                    )
                    cubicTo(
                        size.width, size.height * 0.35f,
                        size.width * 0.85f, size.height * 0.55f,
                        size.width * 0.5f, size.height * 0.85f
                    )
                }
                drawPath(
                    path = path,
                    color = color,
                    style = androidx.compose.ui.graphics.drawscope.Fill
                )
            }
            AdviceIconType.FOOD -> {
                // 食物图标（苹果）
                val path = Path().apply {
                    // 苹果主体
                    moveTo(size.width * 0.5f, size.height * 0.2f)
                    cubicTo(
                        size.width * 0.2f, size.height * 0.2f,
                        size.width * 0.1f, size.height * 0.5f,
                        size.width * 0.15f, size.height * 0.75f
                    )
                    cubicTo(
                        size.width * 0.2f, size.height,
                        size.width * 0.8f, size.height,
                        size.width * 0.85f, size.height * 0.75f
                    )
                    cubicTo(
                        size.width * 0.9f, size.height * 0.5f,
                        size.width * 0.8f, size.height * 0.2f,
                        size.width * 0.5f, size.height * 0.2f
                    )
                }
                drawPath(
                    path = path,
                    color = color,
                    style = androidx.compose.ui.graphics.drawscope.Fill
                )
                // 叶子
                drawArc(
                    color = color,
                    startAngle = -30f,
                    sweepAngle = -60f,
                    useCenter = false,
                    topLeft = Offset(size.width * 0.45f, size.height * 0.05f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.3f, size.height * 0.2f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                )
            }
        }
    }
}

// Preview
@Composable
fun HealthAdviceCardPreview() {
    Column {
        listOf(
            HealthAdvice(
                title = "保持运动",
                content = "每天步行10000步，有助于保持健康体重和心血管健康。",
                iconType = AdviceIconType.WALK,
                iconColor = FitnessColors.Primary
            ),
            HealthAdvice(
                title = "多喝水",
                content = "每天饮用8杯水，保持身体水分平衡，促进新陈代谢。",
                iconType = AdviceIconType.WATER,
                iconColor = Color(0xFF64B5F6)
            ),
            HealthAdvice(
                title = "规律作息",
                content = "保持7-8小时睡眠，早睡早起，让身体充分休息恢复。",
                iconType = AdviceIconType.SLEEP,
                iconColor = Color(0xFF9575CD)
            )
        ).forEach { advice ->
            HealthAdviceCard(advice = advice)
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}