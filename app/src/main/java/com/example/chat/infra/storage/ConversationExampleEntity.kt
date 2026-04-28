package com.example.chat.infra.storage

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.chat.core.emotion.model.EmotionType
import java.util.UUID

/**
 * 对话示例实体
 *
 * 存储角色的对话示例，用于 Few-shot learning
 */
@Entity(
    tableName = "conversation_examples",
    indices = [
        Index(value = ["roleId"]),
        Index(value = ["priority"])
    ]
)
data class ConversationExampleEntity(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),

    /**
     * 关联角色 ID
     */
    val roleId: String,

    /**
     * 用户消息示例
     */
    val userMessage: String,

    /**
     * Bot 回复示例
     */
    val botResponse: String,

    /**
     * 触发情绪类型列表（JSON 数组）
     * 例如：["SADNESS", "GRIEF"]
     */
    val triggerEmotions: String? = null,

    /**
     * 场景/上下文描述
     */
    val context: String? = null,

    /**
     * 标签列表（JSON 数组）
     * 例如：["greeting", "casual", "emotional"]
     */
    val tags: String? = null,

    /**
     * 优先级（越小越优先）
     */
    val priority: Int = 100,

    /**
     * 创建时间戳
     */
    val createdAt: Long = System.currentTimeMillis(),

    /**
     * 更新时间戳
     */
    val updatedAt: Long = System.currentTimeMillis(),

    /**
     * 示例来源
     */
    val source: String = ExampleSource.USER_DEFINED.name
)

/**
 * 示例来源枚举
 */
enum class ExampleSource {
    BUILTIN,        // 内置示例
    USER_DEFINED,   // 用户自定义
    IMPORTED        // 导入的示例
}

/**
 * 对话示例数据类（业务层）
 */
data class ConversationExample(
    val id: String = UUID.randomUUID().toString(),
    val roleId: String,
    val userMessage: String,
    val botResponse: String,
    val triggerEmotions: List<EmotionType> = emptyList(),
    val context: String? = null,
    val tags: List<String> = emptyList(),
    val priority: Int = 100,
    val source: ExampleSource = ExampleSource.USER_DEFINED
)

/**
 * Entity 与 Model 的转换扩展
 */
fun ConversationExampleEntity.toModel(): ConversationExample {
    return ConversationExample(
        id = this.id,
        roleId = this.roleId,
        userMessage = this.userMessage,
        botResponse = this.botResponse,
        triggerEmotions = parseEmotionList(this.triggerEmotions),
        context = this.context,
        tags = parseStringList(this.tags),
        priority = this.priority,
        source = ExampleSource.valueOf(this.source)
    )
}

fun ConversationExample.toEntity(): ConversationExampleEntity {
    return ConversationExampleEntity(
        id = this.id,
        roleId = this.roleId,
        userMessage = this.userMessage,
        botResponse = this.botResponse,
        triggerEmotions = serializeEmotionList(this.triggerEmotions),
        context = this.context,
        tags = serializeStringList(this.tags),
        priority = this.priority,
        source = this.source.name
    )
}

/**
 * 解析情绪列表 JSON
 */
private fun parseEmotionList(json: String?): List<EmotionType> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        // 简单解析：["SADNESS", "GRIEF"] -> List<EmotionType>
        json.removeSurrounding("[", "]")
            .split(",")
            .mapNotNull { part ->
                val trimmed = part.trim().removeSurrounding("\"")
                try {
                    EmotionType.valueOf(trimmed)
                } catch (e: IllegalArgumentException) {
                    null
                }
            }
    } catch (e: Exception) {
        emptyList()
    }
}

/**
 * 序列化情绪列表为 JSON
 */
private fun serializeEmotionList(emotions: List<EmotionType>): String? {
    if (emotions.isEmpty()) return null
    return "[${emotions.joinToString(",") { "\"${it.name}\"" }}]"
}

/**
 * 解析字符串列表 JSON
 */
private fun parseStringList(json: String?): List<String> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        json.removeSurrounding("[", "]")
            .split(",")
            .map { it.trim().removeSurrounding("\"") }
            .filter { it.isNotBlank() }
    } catch (e: Exception) {
        emptyList()
    }
}

/**
 * 序列化字符串列表为 JSON
 */
private fun serializeStringList(list: List<String>): String? {
    if (list.isEmpty()) return null
    return "[${list.joinToString(",") { "\"$it\"" }}]"
}
