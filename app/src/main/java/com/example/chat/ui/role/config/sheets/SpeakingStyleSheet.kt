package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.core.personality.ResponseLengthType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.components.LabeledField
import com.example.chat.ui.role.config.components.MorandiChip
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.components.outlinedFieldColors
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * Sheet: 说话风格 — 语气词/口头禅/回复长度/Emoji
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeakingStyleSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var toneKeywords by remember { mutableStateOf(config.toneKeywords.joinToString(" ")) }
    var catchphrases by remember { mutableStateOf(config.catchphrases.joinToString(" ")) }
    var responseLength by remember { mutableStateOf(config.responseLength) }
    var useEmoji by remember { mutableStateOf(config.useEmoji) }

    SheetScaffold(
        title = "说话风格",
        onDismiss = onDismiss,
        onConfirm = {
            onConfirm(
                config.copy(
                    toneKeywords = toneKeywords.split(Regex("\\s+")).filter { it.isNotBlank() },
                    catchphrases = catchphrases.split(Regex("\\s+")).filter { it.isNotBlank() },
                    responseLength = responseLength,
                    useEmoji = useEmoji
                )
            )
        }
    ) {
        LabeledField("常用语气词", hint = "用空格分隔，如：嗯 好的 呢") {
            OutlinedTextField(
                value = toneKeywords,
                onValueChange = { toneKeywords = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                singleLine = true
            )
        }
        LabeledField("口头禅", hint = "标志性用语，如：哼 才不是呢") {
            OutlinedTextField(
                value = catchphrases,
                onValueChange = { catchphrases = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                singleLine = true
            )
        }
        LabeledField("回复长度") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "简短" to ResponseLengthType.SHORT,
                    "适中" to ResponseLengthType.MEDIUM,
                    "详细" to ResponseLengthType.LONG
                ).forEach { (label, type) ->
                    MorandiChip(text = label, selected = responseLength == type, onClick = { responseLength = type })
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text("使用 Emoji", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                Text("开启后可在情绪风格中设置频率", fontSize = 11.sp, color = MorandiColors.TextSecondary)
            }
            Switch(
                checked = useEmoji,
                onCheckedChange = { useEmoji = it },
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MorandiColors.Primary,
                    checkedThumbColor = MorandiColors.Surface
                )
            )
        }
    }
}
