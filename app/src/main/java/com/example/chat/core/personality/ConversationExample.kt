package com.example.chat.core.personality

import com.example.chat.core.emotion.model.EmotionType

/**
 * 对话示例 - 用于 Few-shot learning
 * 比规则更能让 LLM 理解"该怎么说话"
 *
 * 设计理念：
 * - 示例比规则更有效，因为 LLM 可以"模仿"而非"遵循"
 * - 每个示例都是具体场景，而非抽象规则
 * - 示例应该体现"角色灵魂"，而非"正确回复"
 *
 * 注意：完整的持久化版本请使用
 * com.example.chat.infra.storage.ConversationExample
 */
data class ConversationExample(
    /**
     * 用户可能说的话
     */
    val userMessage: String,

    /**
     * 期望的回复（体现角色风格）
     * 这是 Bot 在该场景下应有的回复
     */
    val botResponse: String,

    /**
     * 触发这种回复的场景/情绪
     */
    val triggerEmotion: EmotionType? = null,

    /**
     * 场景描述（可选，帮助理解上下文）
     */
    val context: String? = null,

    /**
     * 优先级（数值越小优先级越高）
     * 用于在多个示例中选择最相关的
     */
    val priority: Int = 100
)

/**
 * 对话示例集合
 * 按角色和情绪状态组织
 */
data class ExampleSet(
    val roleId: String,
    val examples: List<ConversationExample>
)

/**
 * 扩展函数：转换为持久化模型
 */
fun ConversationExample.toPersistentModel(roleId: String): com.example.chat.infra.storage.ConversationExample {
    return com.example.chat.infra.storage.ConversationExample(
        roleId = roleId,
        userMessage = this.userMessage,
        botResponse = this.botResponse,
        triggerEmotions = listOfNotNull(this.triggerEmotion),
        context = this.context,
        priority = this.priority
    )
}

/**
 * 扩展函数：从持久化模型转换
 */
fun com.example.chat.infra.storage.ConversationExample.toSimpleModel(): ConversationExample {
    return ConversationExample(
        userMessage = this.userMessage,
        botResponse = this.botResponse,
        triggerEmotion = this.triggerEmotions.firstOrNull(),
        context = this.context,
        priority = this.priority
    )
}
