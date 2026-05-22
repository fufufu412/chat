package com.example.chat.core.prompt

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.Sender
import com.example.chat.core.role.BotRole
import com.example.chat.core.response.LocationInfo
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt 变量解析器
 *
 * 负责从运行时上下文中提取变量值，供模板引擎使用
 */
@Singleton
class PromptVariableResolver @Inject constructor() {

    companion object {
        // 时间格式化器
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")
        private val WEEKDAY_FORMATTER = DateTimeFormatter.ofPattern("EEEE")
        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm")
    }

    /**
     * 解析意图识别上下文
     *
     * @param inputText 用户输入文本
     * @param availableTools 可用工具列表
     * @param historyMessages 历史对话消息（短期记忆）
     */
    fun resolveIntentContext(
        inputText: String,
        availableTools: List<String> = emptyList(),
        historyMessages: List<Message> = emptyList()
    ): Map<String, Any> {
        val hasHistory = historyMessages.isNotEmpty()
        val conversationHistory = if (hasHistory) {
            buildConversationHistory(historyMessages)
        } else {
            ""
        }

        return mutableMapOf<String, Any>(
            "inputText" to inputText,
            "availableTools" to availableTools,
            "toolsInfo" to buildToolsInfo(availableTools),
            "hasHistory" to hasHistory,
            "conversationHistory" to conversationHistory
        )
    }

    /**
     * 构建对话历史字符串
     * 格式：用户: xxx\n助手: xxx
     */
    private fun buildConversationHistory(messages: List<Message>): String {
        return messages.joinToString("\n") { msg ->
            val role = when (msg.sender) {
                Sender.USER -> "用户"
                Sender.BOT -> "助手"
                Sender.TYPING -> "助手"
            }
            "$role: ${msg.content}"
        }
    }

    /**
     * 解析情感分析上下文
     */
    fun resolveEmotionContext(
        text: String,
        context: String? = null
    ): Map<String, Any> {
        return mutableMapOf<String, Any>(
            "text" to text,
            "hasContext" to !context.isNullOrBlank()
        ).apply {
            if (!context.isNullOrBlank()) {
                this["context"] = context
            }
        }
    }

    /**
     * 解析聊天上下文
     */
    fun resolveChatContext(
        role: BotRole,
        userEmotion: UserEmotionState? = null,
        botEmotion: BotEmotionState? = null,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap()
    ): Map<String, Any> {
        val context = mutableMapOf<String, Any>()

        // 角色信息
        context.putAll(resolveRoleContext(role))

        // 用户情感
        userEmotion?.let {
            context.putAll(resolveUserEmotionContext(it))
        }

        // Bot 情感
        botEmotion?.let {
            context.putAll(resolveBotEmotionContext(it))
        }

        // 位置信息
        locationInfo?.let {
            context.putAll(resolveLocationContext(it))
        }

        // 记忆片段
        if (memoryFragments.isNotEmpty()) {
            context["memoryFragments"] = memoryFragments
            context["hasMemory"] = true
        }

        // 行为参数
        context.putAll(behaviorParams)

        return context
    }

    /**
     * 解析角色上下文
     */
    fun resolveRoleContext(role: BotRole): Map<String, Any> {
        return mapOf(
            "roleName" to role.name,
            "rolePrompt" to role.promptTemplate,
            "hasCustomPrompt" to role.promptTemplate.isNotBlank()
        )
    }

    /**
     * 解析用户情感上下文
     */
    fun resolveUserEmotionContext(emotion: UserEmotionState): Map<String, Any> {
        return mapOf(
            "userEmotionType" to emotion.emotionType.name,
            "userEmotionLabel" to emotion.getEmotionLabel(),
            "userEmotionIntensity" to emotion.intensity,
            "userEmotionIntensityPercent" to (emotion.intensity * 100).toInt(),
            "userNeedsEmotionalResponse" to emotion.needsEmotionalResponse(),
            "userEmotionTextPreview" to emotion.textPreview
        )
    }

    /**
     * 解析 Bot 情感上下文
     */
    fun resolveBotEmotionContext(emotion: BotEmotionState): Map<String, Any> {
        return mapOf(
            "botAngerLevel" to emotion.angerLevel,
            "botSadnessLevel" to emotion.sadnessLevel,
            "botAnxietyLevel" to emotion.anxietyLevel,
            "botLonelinessLevel" to emotion.lonelinessLevel,
            "botJoyLevel" to emotion.joyLevel,
            "botIsLowMood" to emotion.isLowMood(),
            "botShouldUseColdResponse" to emotion.shouldUseColdResponse(),
            "botIsHighMood" to emotion.isHighMood()
        )
    }

    /**
     * 解析位置上下文
     */
    fun resolveLocationContext(location: LocationInfo): Map<String, Any> {
        val now = LocalDateTime.now()
        return mapOf(
            "currentTime" to now.format(DATE_TIME_FORMATTER),
            "currentWeekday" to now.format(WEEKDAY_FORMATTER),
            "currentHour" to now.format(TIME_FORMATTER),
            "hasLocation" to true,
            "locationAddress" to (location.address ?: location.city ?: "未知"),
            "locationCity" to (location.city ?: ""),
            "locationLatitude" to String.format("%.4f", location.latitude),
            "locationLongitude" to String.format("%.4f", location.longitude)
        )
    }

    /**
     * 解析图片生成上下文
     */
    fun resolveImageContext(
        userPrompt: String,
        style: String = "",
        quality: String = "standard",
        size: String = "1024x1024"
    ): Map<String, Any> {
        return mutableMapOf<String, Any>(
            "userPrompt" to userPrompt,
            "hasStyle" to style.isNotBlank(),
            "quality" to quality,
            "size" to size
        ).apply {
            if (style.isNotBlank()) {
                this["style"] = style
            }
        }
    }

    /**
     * 解析时间上下文
     */
    fun resolveTimeContext(): Map<String, Any> {
        val now = LocalDateTime.now()
        return mapOf(
            "currentTime" to now.format(DATE_TIME_FORMATTER),
            "currentWeekday" to now.format(WEEKDAY_FORMATTER),
            "currentHour" to now.format(TIME_FORMATTER),
            "currentYear" to now.year,
            "currentMonth" to now.monthValue,
            "currentDay" to now.dayOfMonth
        )
    }

    /**
     * 构建工具信息字符串
     */
    private fun buildToolsInfo(tools: List<String>): String {
        if (tools.isEmpty()) return ""
        return tools.joinToString("\n") { "- $it" }
    }

    /**
     * 合并多个上下文
     */
    fun mergeContexts(vararg contexts: Map<String, Any>): Map<String, Any> {
        val result = mutableMapOf<String, Any>()
        contexts.forEach { context ->
            result.putAll(context)
        }
        return result
    }
}
