package com.example.chat.ui.official.fitness.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.chat.ui.official.fitness.theme.FitnessColors
import java.util.Calendar

/**
 * 周统计图表卡片 - Grafana Dashboard 风格
 */
@Composable
fun WeeklyChartCard(
    dailySteps: List<Int>,
    totalSteps: Int,
    averageSteps: Int,
    modifier: Modifier = Modifier
) {
    val weekDays = listOf("一", "二", "三", "四", "五", "六", "日")
    val maxSteps = (dailySteps.maxOrNull() ?: 1).coerceAtLeast(1)

    // 获取当前星期几 (1=周一, 7=周日, 转换为0-6索引)
    val calendar = Calendar.getInstance()
    val currentDayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
    // Calendar.DAY_OF_WEEK: 1=周日, 2=周一, ..., 7=周六
    // 转换为我们的索引: 0=周一, 1=周二, ..., 6=周日
    val todayIndex = if (currentDayOfWeek == Calendar.SUNDAY) 6 else currentDayOfWeek - 2

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        // 标题
        Text(
            text = "本周统计",
            style = MaterialTheme.typography.titleMedium,
            color = FitnessColors.TextPrimary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp, bottom = 12.dp)
        )

        // 内容卡片 - 背景与主界面一致
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = FitnessColors.Background
            ),
            elevation = CardDefaults.cardElevation(
                defaultElevation = 0.dp
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                // 统计摘要 - 文字：步数 格式（移到表格上方）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    // 本周总步数
                    Text(
                        text = "本周总步数：$totalSteps",
                        style = MaterialTheme.typography.bodyMedium,
                        color = FitnessColors.TextPrimary,
                        fontWeight = FontWeight.Medium
                    )

                    // 日均步数
                    Text(
                        text = "日均步数：$averageSteps",
                        style = MaterialTheme.typography.bodyMedium,
                        color = FitnessColors.TextPrimary,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 柱状图区域（带虚线网格）
                WeeklyBarChartWithGrid(
                    dailySteps = dailySteps,
                    weekDays = weekDays,
                    maxSteps = maxSteps,
                    todayIndex = todayIndex
                )
            }
        }
    }
}

/**
 * 周柱状图组件 - 带虚线网格
 */
@Composable
fun WeeklyBarChartWithGrid(
    dailySteps: List<Int>,
    weekDays: List<String>,
    maxSteps: Int,
    todayIndex: Int,
    modifier: Modifier = Modifier
) {
    // 找出最高值的索引（用于高亮）
    val maxValueIndex = dailySteps.indexOf(dailySteps.maxOrNull())

    // 计算Y轴刻度值
    val yMaxValue = if (maxSteps > 0) {
        // 向上取整到最近的1000
        ((maxSteps / 1000) + 1) * 1000
    } else 10000

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(160.dp)  // 增大20dp
    ) {
        // 虚线网格背景
        Canvas(
            modifier = Modifier.fillMaxSize()
        ) {
            val chartHeight = size.height - 20.dp.toPx() // 底部留空间给星期标签
            val chartWidth = size.width

            // 绘制水平虚线（4条线，分5个区间）
            val lineCount = 4
            for (i in 1..lineCount) {
                val y = chartHeight * (1 - i.toFloat() / (lineCount + 1))
                drawLine(
                    color = FitnessColors.Divider,
                    start = Offset(0f, y),
                    end = Offset(chartWidth, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(
                        intervals = floatArrayOf(4.dp.toPx(), 4.dp.toPx())
                    )
                )
            }
        }

        // 柱状图
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)  // 增大20dp
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            dailySteps.forEachIndexed { index, steps ->
                val isToday = index == todayIndex
                val isMax = index == maxValueIndex && steps > 0

                WeeklyBarColumn(
                    steps = steps,
                    maxSteps = maxSteps,
                    dayLabel = weekDays[index],
                    isToday = isToday,
                    isMax = isMax,
                    index = index
                )
            }
        }
    }
}

/**
 * 单个柱状图列
 */
@Composable
fun WeeklyBarColumn(
    steps: Int,
    maxSteps: Int,
    dayLabel: String,
    isToday: Boolean,
    isMax: Boolean,
    index: Int,
    modifier: Modifier = Modifier
) {
    // 动画高度比例
    val animatedHeightRatio by animateFloatAsState(
        targetValue = if (maxSteps > 0) (steps.toFloat() / maxSteps) else 0f,
        animationSpec = tween(
            durationMillis = 600 + index * 50, // 交错动画
            easing = FastOutSlowInEasing
        ),
        label = "barHeight"
    )

    Column(
        modifier = modifier
            .width(32.dp)
            .fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        // 步数标签（有数据的天数都显示）
        if (steps > 0) {
            Text(
                text = steps.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = if (isToday) FitnessColors.Primary else FitnessColors.TextSecondary,
                fontWeight = if (isToday) FontWeight.Medium else FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        // 柱状图
        AnimatedBar(
            heightRatio = animatedHeightRatio,
            isToday = isToday,
            isMax = isMax
        )

        Spacer(modifier = Modifier.height(8.dp))

        // 星期标签
        Text(
            text = dayLabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (isToday) FitnessColors.Primary else FitnessColors.TextSecondary,
            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal
        )
    }
}

/**
 * 动画柱状图
 */
@Composable
fun AnimatedBar(
    heightRatio: Float,
    isToday: Boolean,
    isMax: Boolean,
    modifier: Modifier = Modifier
) {
    val maxHeight = 100.dp  // 增大柱状图最大高度
    val animatedHeight by animateDpAsState(
        targetValue = (maxHeight * heightRatio).coerceAtLeast(4.dp),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "barHeight"
    )

    // 渐变颜色
    val gradient = when {
        isToday -> Brush.linearGradient(
            colors = listOf(
                FitnessColors.PrimaryDark,
                FitnessColors.Primary
            )
        )
        isMax -> Brush.linearGradient(
            colors = listOf(
                FitnessColors.Primary,
                FitnessColors.PrimaryLight
            )
        )
        else -> Brush.linearGradient(
            colors = listOf(
                FitnessColors.BarDefault,
                FitnessColors.BarHighlight.copy(alpha = 0.6f)
            )
        )
    }

    Box(
        modifier = modifier
            .width(24.dp)
            .height(animatedHeight)
            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
            .background(gradient)
    )
}

// Preview
@Composable
fun WeeklyChartCardPreview() {
    WeeklyChartCard(
        dailySteps = listOf(6500, 7200, 8100, 5800, 9200, 4500, 8542),
        totalSteps = 47842,
        averageSteps = 6835
    )
}