package com.example.chat.core.agent.model

enum class ToolScope {
    LOCAL,
    MCP,
    ALL;

    companion object {
        fun fromString(value: String): ToolScope {
            return when (value.lowercase()) {
                "local" -> LOCAL
                "mcp" -> MCP
                "all" -> ALL
                else -> ALL
            }
        }
    }
}
