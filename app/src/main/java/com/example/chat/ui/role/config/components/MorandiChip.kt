package com.example.chat.ui.role.config.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * 莫兰迪风格 Chip（选项按钮）
 */
@Composable
fun MorandiChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    tint: Color = MorandiColors.Primary
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (selected) tint else MorandiColors.ChipUnselectedBg,
        border = if (!selected) ButtonDefaults.outlinedButtonBorder else null,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = if (selected) Color.White else MorandiColors.TextSecondary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}
