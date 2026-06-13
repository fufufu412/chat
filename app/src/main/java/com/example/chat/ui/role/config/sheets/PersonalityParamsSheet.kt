package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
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
import com.example.chat.core.personality.CareStyleType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.components.MorandiChip
import com.example.chat.ui.role.config.components.ParamSlider
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * Sheet: 性格参数 — 滑块调节
 */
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
        ParamSlider(
            "温柔程度", "决定角色的亲和力",
            warmth, "冷淡疏远", "温柔体贴",
            MorandiColors.Primary
        ) { warmth = (it / 5 * 5).toInt().coerceIn(0, 100) }
        ParamSlider(
            "活泼程度", "决定角色的活跃度",
            liveliness, "沉稳内敛", "活泼外向",
            MorandiColors.Secondary
        ) { liveliness = (it / 5 * 5).toInt().coerceIn(0, 100) }
        ParamSlider(
            "成熟程度", "决定角色的稳重感",
            maturity, "可爱撒娇", "成熟稳重",
            MorandiColors.AccentWarm
        ) { maturity = (it / 5 * 5).toInt().coerceIn(0, 100) }
        ParamSlider(
            "关心主动性", "决定角色的主动程度",
            proactiveness, "被动回应", "主动关心",
            MorandiColors.CaringTint
        ) { proactiveness = (it / 5 * 5).toInt().coerceIn(0, 100) }

        // 关心风格
        Text("关心风格", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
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
