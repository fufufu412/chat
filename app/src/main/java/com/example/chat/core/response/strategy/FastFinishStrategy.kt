package com.example.chat.core.response.strategy

import com.example.chat.core.personality.ResponseLengthType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.RolePersonalizerResponse.SummaryContext
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.ResponseLength

/**
 * FastFinish 策略
 *
 * 处理 【question】： 前缀的场景——用户的问题直接由润色器生成回答，
 * 不经过工具执行。回复需要简洁，符合角色设定。
 */
object FastFinishStrategy : PersonalizerStrategy {

    override val taskTemplateId: String = PromptRuntime.FAST_FINISH_TASK

    private const val PREFIX = "【question】："

    override fun StringBuilder.appendTaskInstructions(context: SummaryContext) {
        appendLine("## 任务")
        appendLine("用户问了你一个问题，请用你的角色人格和说话风格来回答。")
        appendLine()
        appendLine("## 规则")
        appendLine("- 用你的角色身份和说话风格来回答用户的问题")
        appendLine("- 像在和朋友聊天一样自然")
        appendLine("- 保持简洁，符合你的角色设定")
        appendLine("- 情感和人格影响表达方式")
    }

    override fun StringBuilder.appendContentToReply(rawAnswer: String) {
        val question = rawAnswer.removePrefix(PREFIX)
        appendLine()
        appendLine("## 用户的问题")
        appendLine(question)
    }

    override fun StringBuilder.appendStyleRules(role: BotRole, config: RolePersonalityConfig?) {
        appendLine("- 默认回复长度：${describeResponseLength(role.personality.responseLength)}")
        config?.let {
            appendLine("- 配置回复长度：${describeConfigResponseLength(it.responseLength)}")
        }
    }

    private fun describeResponseLength(length: ResponseLength): String = when (length) {
        ResponseLength.SHORT -> "简短回复，通常 1-2 句；只保留关键结论和必要数据"
        ResponseLength.MEDIUM -> "适中回复，通常 2-4 句；自然说明关键数据"
        ResponseLength.LONG -> "详细回复，可分点展开；保留更多解释和建议"
    }

    private fun describeConfigResponseLength(length: ResponseLengthType): String = when (length) {
        ResponseLengthType.SHORT -> "简短回复，通常 1-2 句；避免追加无关寒暄或追问"
        ResponseLengthType.MEDIUM -> "适中回复，通常 2-4 句"
        ResponseLengthType.LONG -> "详细回复，可充分展开"
    }
}
