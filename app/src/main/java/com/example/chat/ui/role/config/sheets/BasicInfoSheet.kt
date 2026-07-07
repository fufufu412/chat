package com.example.chat.ui.role.config.sheets

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.ui.role.config.components.LabeledField
import com.example.chat.ui.role.config.components.SheetScaffold
import com.example.chat.ui.role.config.components.outlinedFieldColors

/**
 * Sheet: 基本信息
 */
@Composable
fun BasicInfoSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(config.name) }
    var description by remember { mutableStateOf(config.description) }
    var background by remember { mutableStateOf(config.background) }

    SheetScaffold(
        title = "基本信息",
        onDismiss = onDismiss,
        onConfirm = {
            onConfirm(
                config.copy(
                    name = name.ifBlank { "未命名角色" },
                    description = description,
                    background = background
                )
            )
        }
    ) {
        LabeledField("名称") {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                singleLine = true
            )
        }
        LabeledField("描述") {
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                maxLines = 2
            )
        }
        LabeledField("背景故事") {
            OutlinedTextField(
                value = background,
                onValueChange = { background = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 80.dp),
                shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(),
                maxLines = 5
            )
        }
    }
}
