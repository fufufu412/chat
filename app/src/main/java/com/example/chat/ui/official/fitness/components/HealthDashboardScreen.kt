package com.example.chat.ui.official.fitness.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.chat.ui.official.fitness.getDefaultHealthAdvices
import com.example.chat.ui.official.fitness.theme.FitnessColors

/**
 * 运动健康主页面
 */
@Composable
fun HealthDashboardScreen(
    steps: Int,
    stepGoal: Int,
    distance: Float,
    calories: Int,
    activeMinutes: Int,
    weeklySteps: List<Int>,
    weeklyTotalSteps: Int,
    weeklyAverageSteps: Int,
    healthAdvices: List<HealthAdvice>,
    onBackClick: () -> Unit,
    onAdviceClick: (HealthAdvice) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 入场动画状态
    var isVisible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        isVisible = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        FitnessColors.Background,
                        FitnessColors.SurfaceVariant.copy(alpha = 0.5f),
                        FitnessColors.Background
                    )
                )
            )
    ) {
        // 顶部栏
        HealthTopBar(
            onBackClick = onBackClick
        )

        // 滚动内容
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            // 今日步数卡片 - 带入场动画
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(
                    animationSpec = tween(300, easing = FastOutSlowInEasing)
                ) + slideInVertically(
                    animationSpec = tween(300, easing = FastOutSlowInEasing),
                    initialOffsetY = { it / 4 }
                )
            ) {
                TodayStepsCard(
                    steps = steps,
                    stepGoal = stepGoal,
                    distance = distance,
                    calories = calories,
                    activeMinutes = activeMinutes
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 周统计卡片 - 带延迟入场动画
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(
                    animationSpec = tween(300, 100, FastOutSlowInEasing)
                ) + slideInVertically(
                    animationSpec = tween(300, 100, FastOutSlowInEasing),
                    initialOffsetY = { it / 4 }
                )
            ) {
                WeeklyChartCard(
                    dailySteps = weeklySteps,
                    totalSteps = weeklyTotalSteps,
                    averageSteps = weeklyAverageSteps
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 健康建议标题
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(
                    animationSpec = tween(300, 200, FastOutSlowInEasing)
                ) + slideInVertically(
                    animationSpec = tween(300, 200, FastOutSlowInEasing),
                    initialOffsetY = { it / 4 }
                )
            ) {
                Text(
                    text = "健康建议",
                    style = MaterialTheme.typography.titleMedium,
                    color = FitnessColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 健康建议列表 - 带交错入场动画
            healthAdvices.forEachIndexed { index, advice ->
                AnimatedVisibility(
                    visible = isVisible,
                    enter = fadeIn(
                        animationSpec = tween(300, 250 + index * 50, FastOutSlowInEasing)
                    ) + slideInVertically(
                        animationSpec = tween(300, 250 + index * 50, FastOutSlowInEasing),
                        initialOffsetY = { it / 4 }
                    )
                ) {
                    HealthAdviceCard(
                        advice = advice,
                        onClick = { onAdviceClick(advice) },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

/**
 * 顶部栏组件 - 与背景一致，标题居中
 */
@Composable
fun HealthTopBar(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 24.dp), // 与 OfficialAccountChatActivity 一致
        color = FitnessColors.Background,
        shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 返回按钮
            IconButton(
                onClick = onBackClick,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = FitnessColors.TextPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }

            // 标题 - 居中
            Text(
                text = "运动健康",
                style = MaterialTheme.typography.titleMedium,
                color = FitnessColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center
            )

            // 占位，保持标题居中
            Spacer(modifier = Modifier.size(48.dp))
        }
    }
}

// Preview
@Composable
fun HealthDashboardScreenPreview() {
    HealthDashboardScreen(
        steps = 8542,
        stepGoal = 10000,
        distance = 5800f,
        calories = 320,
        activeMinutes = 45,
        weeklySteps = listOf(6500, 7200, 8100, 5800, 9200, 4500, 8542),
        weeklyTotalSteps = 47842,
        weeklyAverageSteps = 6835,
        healthAdvices = getDefaultHealthAdvices(),
        onBackClick = {}
    )
}