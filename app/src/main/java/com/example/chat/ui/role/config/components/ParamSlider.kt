package com.example.chat.ui.role.config.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * 带描述和滑块标签的参数调节组件
 */
@Composable
fun ParamSlider(
    label: String,
    description: String,
    value: Int,
    lowLabel: String,
    highLabel: String,
    tint: Color,
    onValueChange: (Float) -> Unit
) {
    Surface(shape = RoundedCornerShape(12.dp), color = MorandiColors.SurfaceVariant) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                    Text(description, fontSize = 11.sp, color = MorandiColors.TextSecondary)
                }
                Text("$value%", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = tint)
            }
            Slider(
                value = value.toFloat(),
                onValueChange = onValueChange,
                valueRange = 0f..100f,
                steps = 19,
                colors = SliderDefaults.colors(
                    thumbColor = tint,
                    activeTrackColor = tint,
                    inactiveTrackColor = MorandiColors.SliderTrack
                )
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(lowLabel, fontSize = 11.sp, color = MorandiColors.TextHint)
                Text(highLabel, fontSize = 11.sp, color = MorandiColors.TextHint)
            }
        }
    }
}
