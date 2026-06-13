package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Divider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * Sheet: 预览 — 展示生成的角色 promptTemplate
 */
@Composable
fun PreviewSheet(config: RolePersonalityConfig, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MorandiColors.Surface,
        shadowElevation = 16.dp,
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.7f)
    ) {
        Column {
            // 顶部把手
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MorandiColors.Divider)
            )

            // 标题行
            Row(
                modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "角色设定预览",
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    color = MorandiColors.TextPrimary
                )
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = MorandiColors.TextSecondary)
                }
            }

            Divider(color = MorandiColors.Divider, thickness = 0.5.dp)

            // 内容
            val scroll = rememberScrollState()
            Text(
                text = config.generatePromptTemplate(),
                modifier = Modifier
                    .verticalScroll(scroll)
                    .padding(20.dp),
                fontSize = 13.sp,
                color = MorandiColors.TextPrimary,
                lineHeight = 20.sp
            )
        }
    }
}
