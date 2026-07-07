package com.example.chat.ui.role.config.components

import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.example.chat.ui.role.config.theme.MorandiColors

/**
 * OutlinedTextField 的统一颜色配置
 */
@Composable
fun outlinedFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MorandiColors.Primary,
    unfocusedBorderColor = MorandiColors.Divider,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = MorandiColors.SurfaceVariant,
    cursorColor = MorandiColors.Primary
)
