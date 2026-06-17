package com.example.chat.ui.role.config.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * 标签 + 输入框的通用布局
 */
@Composable
fun LabeledField(label: String, hint: String? = null, content: @Composable () -> Unit) {
    Column {
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
        if (hint != null) Text(hint, fontSize = 11.sp, color = MorandiColors.TextSecondary)
        Spacer(Modifier.height(4.dp))
        content()
    }
}
