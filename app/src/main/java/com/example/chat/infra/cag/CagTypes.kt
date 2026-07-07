package com.example.chat.infra.cag

import kotlinx.serialization.Serializable

/**
 * CAG 协议共享枚举
 * 镜像 Rust 端 cag-common/src/types.rs
 */

@Serializable
enum class AgentType {
    Claude,
    Gemini,
    Codex,
    Mcp,
    OpenAI
}

@Serializable
enum class AgentCapability {
    Streaming,
    ToolCalls,
    Permissions,
    MultiTurn,
    Shell,
    Mcp,
    Skill
}

@Serializable
enum class AgentStatus {
    Starting,
    Running,
    Idle,
    WaitingPermission,
    Stopped,
    Crashed
}

@Serializable
enum class ProcessStream {
    Stdout,
    Stderr
}

@Serializable
enum class PermissionLevel {
    AutoAllow,
    RequireConfirm,
    Deny
}
