package com.example.chat.core.prompt

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 深度锚定注入器
 *
 * 参考 SillyTavern 的 Depth Prompt 设计：
 * 在对话历史中间（depth=4）插入性格锚定提醒，
 * 防止长对话中角色人设漂移。
 *
 * 设计原理：
 * - LLM 对靠近输出位置的内容注意力更强
 * - 长对话中，系统提示词离最新消息越来越远，影响力衰减
 * - 在中间位置重新注入角色身份，相当于"中途提醒"
 * - 与 PHI（Post-History Instructions）配合，形成双重锚定
 */
@Singleton
class DepthPromptInjector @Inject constructor(
    private val promptRuntime: PromptRuntime
) {
    companion object {
        private const val TAG = "DepthPromptInjector"
        const val DEPTH_POSITION = 4        // 从最新消息往前数4条
        const val MIN_MESSAGES_FOR_DEPTH = 8 // 至少8条消息才注入
    }

    /**
     * 渲染深度锚定内容
     *
     * @param context ChatPromptContext，提供角色名和性格锚定信息
     * @param emotionStateSummary 当前情绪状态简短描述（可选）
     * @return 渲染后的深度锚定文本，失败时返回空字符串
     */
    fun renderDepthPrompt(
        context: ChatPromptContext,
        emotionStateSummary: String = ""
    ): String {
        val depthContext = context.toDepthPromptContext(emotionStateSummary)
        val result = promptRuntime.renderSubTemplate(
            PromptRuntime.CHAT_DEPTH_PROMPT,
            depthContext
        )
        return if (result.success) {
            result.result
        } else {
            Log.w(TAG, "Depth prompt 渲染失败: ${result.errors}")
            // 最小降级
            "[系统提醒] 你是${context.roleName}。请保持角色一致性。"
        }
    }

    /**
     * 判断是否应该注入深度锚定
     *
     * @param messageCount 当前对话消息数（不含系统消息）
     * @return 是否应该注入
     */
    fun shouldInject(messageCount: Int): Boolean {
        return messageCount >= MIN_MESSAGES_FOR_DEPTH
    }

    /**
     * 计算深度锚定的插入位置
     *
     * @param totalMessages 消息总数
     * @return 插入索引（0-based，从后往前数 depth 条）
     */
    fun getInsertIndex(totalMessages: Int): Int {
        if (totalMessages < MIN_MESSAGES_FOR_DEPTH) return -1
        return (totalMessages - DEPTH_POSITION).coerceAtLeast(0)
    }
}
