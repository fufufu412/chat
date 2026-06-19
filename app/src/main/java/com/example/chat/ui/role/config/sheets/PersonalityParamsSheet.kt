package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.chat.core.personality.CareStyleType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.components.LabeledPercentageSlider
import com.example.chat.ui.role.config.components.LabeledField
import com.example.chat.ui.role.config.components.MorandiChip
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * Sheet: 性格参数 — 4 个百分比滑块调节
 *
 * 使用 ui/components/PercentageSlider 中的 LabeledPercentageSlider：
 * - 自定义颜色（每个滑块不同 tint）
 * - 拖动时显示气泡
 * - 端点圆点刻度
 * - 数值在右侧大字号显示
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalityParamsSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var warmth by remember { mutableStateOf(config.warmthLevel) }
    var liveliness by remember { mutableStateOf(config.livelinessLevel) }
    var maturity by remember { mutableStateOf(config.maturityLevel) }
    var proactiveness by remember { mutableStateOf(config.proactiveness) }
    var careStyle by remember { mutableStateOf(config.careStyle) }

    SheetScaffold(
        title = "性格参数",
        onDismiss = onDismiss,
        onConfirm = {
            onConfirm(
                config.copy(
                    warmthLevel = warmth,
                    livelinessLevel = liveliness,
                    maturityLevel = maturity,
                    proactiveness = proactiveness,
                    careStyle = careStyle
                )
            )
        }
    ) {
        LabeledPercentageSlider(
            label = "温柔程度",
            description = "决定角色的亲和力",
            value = warmth,
            lowLabel = "冷淡疏远",
            highLabel = "温柔体贴",
            tint = MorandiColors.Primary,
            onValueChange = { warmth = it }
        )
        LabeledPercentageSlider(
            label = "活泼程度",
            description = "决定角色的活跃度",
            value = liveliness,
            lowLabel = "沉稳内敛",
            highLabel = "活泼外向",
            tint = MorandiColors.Secondary,
            onValueChange = { liveliness = it }
        )
        LabeledPercentageSlider(
            label = "成熟程度",
            description = "决定角色的稳重感",
            value = maturity,
            lowLabel = "可爱撒娇",
            highLabel = "成熟稳重",
            tint = MorandiColors.AccentWarm,
            onValueChange = { maturity = it }
        )
        LabeledPercentageSlider(
            label = "关心主动性",
            description = "决定角色的主动程度",
            value = proactiveness,
            lowLabel = "被动回应",
            highLabel = "主动关心",
            tint = MorandiColors.CaringTint,
            onValueChange = { proactiveness = it }
        )

        // 关心风格 — 用 LabeledField 与上方滑块标题保持同一视觉语言
        LabeledField(
            label = "关心风格",
            hint = "决定角色主动关心的方式"
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "主动关心" to CareStyleType.PROACTIVE,
                    "适度关心" to CareStyleType.MODERATE,
                    "被动回应" to CareStyleType.RESPONSIVE,
                    "不主动关心" to CareStyleType.NONE
                ).forEach { (label, type) ->
                    MorandiChip(text = label, selected = careStyle == type, onClick = { careStyle = type })
                }
            }
        }
    }
}
