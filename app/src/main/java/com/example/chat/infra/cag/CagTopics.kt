package com.example.chat.infra.cag

/**
 * CAG MQTT Topic 工具
 *
 * 镜像 Rust 端 cag-protocol/src/topics.rs 的 TopicBuilder。
 *
 * Topic 模板：`chatapp/users/{userId}/{suffix}`
 * suffix ∈ { command, event, permission, notification, heartbeat, presence }
 */
object CagTopics {

    private const val PREFIX = "chatapp/users"

    fun command(userId: String): String = "$PREFIX/$userId/command"
    fun event(userId: String): String = "$PREFIX/$userId/event"
    fun permission(userId: String): String = "$PREFIX/$userId/permission"
    fun notification(userId: String): String = "$PREFIX/$userId/notification"
    fun heartbeat(userId: String): String = "$PREFIX/$userId/heartbeat"
    fun presence(userId: String): String = "$PREFIX/$userId/presence"

    /**
     * 解析 CAG topic，提取 userId 和后缀。
     * 格式非法时返回 null。
     */
    fun parse(topic: String): Parsed? {
        val parts = topic.split('/')
        if (parts.size < 4) return null
        if (parts[0] != "chatapp" || parts[1] != "users") return null
        val userId = parts[2]
        val suffix = parts[3]
        if (suffix !in ALLOWED_SUFFIXES) return null
        return Parsed(userId, suffix)
    }

    data class Parsed(val userId: String, val suffix: String)

    private val ALLOWED_SUFFIXES = setOf(
        "command", "event", "permission", "notification", "heartbeat", "presence"
    )
}
