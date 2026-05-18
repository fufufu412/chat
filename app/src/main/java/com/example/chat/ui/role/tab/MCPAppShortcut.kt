package com.example.chat.ui.role.tab

import java.util.UUID

/**
 * MCP 小程序快捷方式数据模型
 */
data class MCPAppShortcut(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val serverId: String,
    val toolName: String,
    val iconColor: Int,
    val iconUri: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)
