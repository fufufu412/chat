package com.example.chat.ui.role.config.sheets

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.sp
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.components.EmotionSwitch
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * Sheet: 情感边界 — 控制角色可表达的情绪范围
 */
@Composable
fun EmotionBoundarySheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var canAnger by remember { mutableStateOf(config.canExpressAnger) }
    var canSadness by remember { mutableStateOf(config.canExpressSadness) }
    var canVulnerability by remember { mutableStateOf(config.canExpressVulnerability) }

    SheetScaffold(
        title = "情感边界",
        onDismiss = onDismiss,
        onConfirm = {
            onConfirm(
                config.copy(
                    canExpressAnger = canAnger,
                    canExpressSadness = canSadness,
                    canExpressVulnerability = canVulnerability
                )
            )
        }
    ) {
        Text("选择角色可以自然表达的情绪", fontSize = 13.sp, color = MorandiColors.TextSecondary)
        EmotionSwitch("可以表达愤怒", "生气时可以冷淡或表达不满", canAnger, MorandiColors.AngryTint) { canAnger = it }
        EmotionSwitch("可以表达悲伤", "难过时可以低落或沉默", canSadness, MorandiColors.SadTint) { canSadness = it }
        EmotionSwitch("可以表达脆弱", "可以撒娇或展现依赖", canVulnerability, MorandiColors.HappyTint) { canVulnerability = it }
    }
}
