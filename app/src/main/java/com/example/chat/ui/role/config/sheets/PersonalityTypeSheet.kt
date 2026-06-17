package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.core.personality.PersonalityType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.components.MorandiChip
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.theme.MorandiColors
import com.example.chat.ui.role.config.util.matchesPreset

/**
 * Sheet: 性格类型 — 选择预设模板
 *
 * 使用 FlowRow 让 6 个 chip 在宽度不足时自然换行，
 * 避免 "自定义" 被挤到第二行但只显示部分。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalityTypeSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var localConfig by remember { mutableStateOf(config) }

    SheetScaffold(
        title = "性格类型",
        onDismiss = onDismiss,
        onConfirm = { onConfirm(localConfig) }
    ) {
        Text("选择预设模板，快速设定角色性格", fontSize = 13.sp, color = MorandiColors.TextSecondary)

        val presets = listOf(
            "温柔姐姐" to PersonalityType.WARM_SISTER,
            "活泼可爱" to PersonalityType.PLAYFUL_CUTE,
            "冷淡酷" to PersonalityType.COLD_COOL,
            "成熟导师" to PersonalityType.MATURE_MENTOR,
            "粘人撒娇" to PersonalityType.NEEDY_CLINGY
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { (name, _) ->
                val preset = RolePersonalityConfig.PRESETS[name]
                val isSelected = preset != null && matchesPreset(localConfig, preset)
                MorandiChip(
                    text = name,
                    selected = isSelected,
                    onClick = {
                        if (preset != null) {
                            localConfig = localConfig.copy(
                                personalityType = preset.personalityType,
                                warmthLevel = preset.warmthLevel,
                                livelinessLevel = preset.livelinessLevel,
                                maturityLevel = preset.maturityLevel,
                                proactiveness = preset.proactiveness,
                                canExpressAnger = preset.canExpressAnger,
                                canExpressSadness = preset.canExpressSadness,
                                canExpressVulnerability = preset.canExpressVulnerability,
                                toneKeywords = preset.toneKeywords,
                                careStyle = preset.careStyle,
                                responseLength = preset.responseLength,
                                useEmoji = preset.useEmoji,
                                happyStyle = preset.happyStyle,
                                sadStyle = preset.sadStyle,
                                angryStyle = preset.angryStyle,
                                caringStyle = preset.caringStyle
                            )
                        }
                    }
                )
            }
            MorandiChip(
                text = "自定义",
                selected = presets.none { (name, _) ->
                    RolePersonalityConfig.PRESETS[name]?.let { p ->
                        matchesPreset(localConfig, p)
                    } == true
                },
                onClick = { /* 自定义模式，不应用预设 */ }
            )
        }
    }
}
