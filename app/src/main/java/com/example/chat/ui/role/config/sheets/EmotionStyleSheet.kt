package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.core.personality.EmotionStyleConfig
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.components.LabeledField
import com.example.chat.ui.role.config.components.MorandiChip
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.components.outlinedFieldColors
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * Sheet: 情绪风格 — 分别配置四种情绪下的回复风格
 *
 * 修复：切换情绪 chip 时先保存当前编辑，避免数据丢失
 */
@Composable
fun EmotionStyleSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var localConfig by remember { mutableStateOf(config) }
    var currentEmotion by remember { mutableStateOf("happy") }

    val currentStyle = when (currentEmotion) {
        "happy" -> localConfig.happyStyle
        "sad" -> localConfig.sadStyle
        "angry" -> localConfig.angryStyle
        "caring" -> localConfig.caringStyle
        else -> localConfig.happyStyle
    }

    var responseStyle by remember(currentEmotion) { mutableStateOf(currentStyle.responseStyle) }
    var toneKw by remember(currentEmotion) { mutableStateOf(currentStyle.toneKeywords.joinToString(" ")) }
    var emojiFreq by remember(currentEmotion) { mutableStateOf(currentStyle.emojiFrequency) }

    /**
     * 保存当前情绪的编辑内容到 localConfig
     * 在切换 chip 和最终确认时调用
     */
    fun saveCurrentEdit() {
        val newStyle = EmotionStyleConfig(
            toneKeywords = toneKw.split(Regex("\\s+")).filter { it.isNotBlank() },
            responseStyle = responseStyle,
            emojiFrequency = emojiFreq
        )
        localConfig = when (currentEmotion) {
            "happy" -> localConfig.copy(happyStyle = newStyle)
            "sad" -> localConfig.copy(sadStyle = newStyle)
            "angry" -> localConfig.copy(angryStyle = newStyle)
            "caring" -> localConfig.copy(caringStyle = newStyle)
            else -> localConfig
        }
    }

    val emotionTint = when (currentEmotion) {
        "happy" -> MorandiColors.HappyTint
        "sad" -> MorandiColors.SadTint
        "angry" -> MorandiColors.AngryTint
        "caring" -> MorandiColors.CaringTint
        else -> MorandiColors.PrimaryLight
    }

    SheetScaffold(
        title = "情绪风格",
        onDismiss = onDismiss,
        onConfirm = {
            saveCurrentEdit()
            onConfirm(localConfig)
        }
    ) {
        // 情绪切换芯片
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
        ) {
            listOf(
                "开心" to "happy",
                "难过" to "sad",
                "生气" to "angry",
                "安慰" to "caring"
            ).forEach { (label, key) ->
                MorandiChip(
                    text = label,
                    selected = currentEmotion == key,
                    tint = if (currentEmotion == key) emotionTint else MorandiColors.Primary,
                    onClick = {
                        saveCurrentEdit()
                        currentEmotion = key
                    }
                )
            }
        }

        LabeledField("回复风格") {
            OutlinedTextField(
                value = responseStyle,
                onValueChange = { responseStyle = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                singleLine = true
            )
        }
        LabeledField("语气词") {
            OutlinedTextField(
                value = toneKw,
                onValueChange = { toneKw = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                singleLine = true
            )
        }
        LabeledField("Emoji 频率") {
            Column {
                Slider(
                    value = emojiFreq.toFloat(),
                    onValueChange = { emojiFreq = it.toInt() },
                    valueRange = 0f..100f,
                    steps = 19,
                    colors = SliderDefaults.colors(
                        thumbColor = emotionTint,
                        activeTrackColor = emotionTint,
                        inactiveTrackColor = MorandiColors.SliderTrack
                    )
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("从不", fontSize = 11.sp, color = MorandiColors.TextHint)
                    Text("$emojiFreq%", fontSize = 13.sp, color = MorandiColors.TextPrimary, fontWeight = FontWeight.Medium)
                    Text("频繁", fontSize = 11.sp, color = MorandiColors.TextHint)
                }
            }
        }
    }
}
