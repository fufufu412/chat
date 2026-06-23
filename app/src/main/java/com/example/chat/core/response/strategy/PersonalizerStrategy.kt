package com.example.chat.core.response.strategy

import com.example.chat.core.response.RolePersonalizerResponse.SummaryContext
import com.example.chat.core.role.BotRole
import com.example.chat.core.personality.RolePersonalityConfig

/**
 * 润色器策略接口
 *
 * 封装 fastFinish 和 toolResult 两种场景的差异化 prompt 构建逻辑。
 * 共享逻辑（情感、行为、上下文、记忆）由 RolePersonalizerResponse 本身负责。
 */
interface PersonalizerStrategy {

    /** 策略对应的任务指令模板 ID；为空则走 appendTaskInstructions 兜底 */
    val taskTemplateId: String get() = ""

    /** 构建模板渲染所需的变量 Map */
    fun buildTemplateVariables(context: SummaryContext): Map<String, Any> = emptyMap()

    /** 构建任务说明部分（## 任务 + ## 规则） */
    fun StringBuilder.appendTaskInstructions(context: SummaryContext)

    /** 构建要回复的内容部分（## 要回复的内容 或 ## 用户的问题） */
    fun StringBuilder.appendContentToReply(rawAnswer: String)

    /** 构建角色风格特有规则（回复长度限制、信息完整性等） */
    fun StringBuilder.appendStyleRules(role: BotRole, config: RolePersonalityConfig?)
}

/**
 * 策略工厂：根据 rawAnswer 前缀选择策略
 */
object PersonalizerStrategyFactory {

    private const val FAST_FINISH_PREFIX = "【question】："

    fun create(rawAnswer: String): PersonalizerStrategy {
        // 优先检测表情包消息：fast_finish 中包含表情包结构化信息
        if (rawAnswer.startsWith(FAST_FINISH_PREFIX) && EmojiStickerStrategy.isEmojiMessage(rawAnswer)) {
            return EmojiStickerStrategy
        }
        return if (rawAnswer.startsWith(FAST_FINISH_PREFIX)) {
            FastFinishStrategy
        } else {
            ToolResultStrategy
        }
    }
}
