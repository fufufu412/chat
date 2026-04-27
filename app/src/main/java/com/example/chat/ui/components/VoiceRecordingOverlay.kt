package com.example.chat.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.sp

/**
 * 语音录制浮层 UI - 微信风格设计
 * 支持实时显示识别文字
 */
@Composable
fun VoiceRecordingOverlay(
    isVisible: Boolean,
    duration: Int = 0,
    transcriptionText: String = "",  // 实时识别的文字
    modifier: Modifier = Modifier
) {
    if (!isVisible) return

    // 动画状态
    var waveformPhase by remember { mutableStateOf(0f) }
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")

    // 波形动画
    val waveformAnim by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "waveformAnim"
    )

    // 文字淡入动画
    val textAlpha by animateFloatAsState(
        targetValue = if (transcriptionText.isNotEmpty()) 1f else 0f,
        animationSpec = tween(200),
        label = "textAlpha"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
    ) {
        // 语音气泡 - 根据是否有文字调整高度
        VoiceBubble(
            duration = duration,
            waveformAnim = waveformAnim,
            transcriptionText = transcriptionText,
            textAlpha = textAlpha,
            modifier = Modifier.align(Alignment.Center)
        )

        // 底部提示
        RecordingHint(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 100.dp)
        )
    }
}

/**
 * 语音气泡组件
 */
@Composable
private fun VoiceBubble(
    duration: Int,
    waveformAnim: Float,
    transcriptionText: String,
    textAlpha: Float,
    modifier: Modifier = Modifier
) {
    // 格式化时间
    val minutes = duration / 60
    val seconds = duration % 60
    val timeText = String.format("%d:%02d", minutes, seconds)

    // 根据是否有文字调整气泡高度
    val bubbleHeight = if (transcriptionText.isNotEmpty()) 140.dp else 100.dp

    Box(
        modifier = modifier
            .width(260.dp)
            .height(bubbleHeight)
            .shadow(12.dp, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF7ED957),
                        Color(0xFF5CB846)
                    )
                )
            )
    ) {
        // 内容区域
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // 波形动画 - 当有文字时缩小
            if (transcriptionText.isEmpty()) {
                WaveformAnimation(
                    animProgress = waveformAnim,
                    modifier = Modifier.height(40.dp)
                )
            } else {
                // 有文字时显示小波形
                WaveformAnimation(
                    animProgress = waveformAnim,
                    modifier = Modifier.height(24.dp)
                )
            }

            // 时间显示
            Text(
                text = timeText,
                color = Color.White,
                fontSize = if (transcriptionText.isNotEmpty()) 16.sp else 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 6.dp)
            )

            // 实时识别文字显示
            if (transcriptionText.isNotEmpty()) {
                Text(
                    text = transcriptionText,
                    color = Color.White.copy(alpha = textAlpha),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth()
                )
            }
        }

        // 底部小三角
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = 8.dp)
                .size(16.dp)
                .clip(RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp))
                .background(Color(0xFF5CB846))
        )
    }
}

/**
 * 波形动画组件
 */
@Composable
private fun WaveformAnimation(
    animProgress: Float,
    modifier: Modifier = Modifier
) {
    val barCount = 8
    val barWidth = 4.dp
    val barSpacing = 8.dp

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(barSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(barCount) { index ->
            // 使用动画进度计算每个条的高度
            val phase = (animProgress + index * 0.1f) % 1f
            val heightFraction = when {
                phase < 0.25f -> phase * 4f
                phase < 0.5f -> 1f - (phase - 0.25f) * 4f
                phase < 0.75f -> (phase - 0.5f) * 4f
                else -> 1f - (phase - 0.75f) * 4f
            }

            // 基础高度 + 动画变化
            val baseHeight = 12.dp + 6.dp * (index % 3)
            val animatedHeight = baseHeight + 16.dp * heightFraction

            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(animatedHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.9f))
            )
        }
    }
}

/**
 * 底部提示
 */
@Composable
private fun RecordingHint(
    modifier: Modifier = Modifier
) {
    Text(
        text = "松开发送",
        color = Color.White,
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier
    )
}
