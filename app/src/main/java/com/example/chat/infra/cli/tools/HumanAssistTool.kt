package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.tool.currentToolSessionId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 人工协助工具
 * 当 Agent 遇到无法独立完成的操作时，通过 Overlay 弹窗请求用户帮助
 */
@Tool(name = "HumanAssistTool", category = "人工协助")
class HumanAssistTool(private val context: Context) {

    companion object {
        private const val TAG = "HumanAssistTool"
    }

    /**
     * 请求用户协助
     * 通过全局 Overlay 弹窗向用户提问，等待用户回复后返回结果
     * 适用场景：需要用户确认操作、提供额外信息、选择方案
     *
     * 注意：每个任务最多请求 3 次，两次请求间隔至少 30 秒
     * 禁止询问密码、支付、银行卡等敏感信息
     */
    @ToolMethod(
        title = "请求用户协助",
        description = "向用户提问并等待回复。注意不要轻易询问，不要频繁使用，仅在当所有工具无法都无法解决、或是一个工具的调用有多个可能的参数时候，即需要用户确认或提供信息时使用。禁止询问敏感信息",
        category = "人工协助"
    )
    suspend fun askUser(
        @ToolParam("question", description = "要向用户提出的问题，需清晰简洁") question: String,
        @ToolParam("options", defaultValue = "", description = "可选项列表，用逗号分隔。留空则让用户自由输入") options: String,
        @ToolParam("context", defaultValue = "", description = "当前执行的上下文信息，帮助用户理解背景") contextInfo: String
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "Agent 请求用户协助: ${question.take(50)}")

            val optionList = if (options.isBlank()) {
                emptyList()
            } else {
                options.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            }

            val result = HumanAssistManager.askUser(
                // 从协程上下文取真实 sessionId（ToolExecutor.execute 入口已安装），
                // 兜底 "current" 兼容未走 ToolExecutor 的调用路径（如直接反射）
                sessionId = currentToolSessionId(),
                reason = AskUserReason.AGENT_ASK,
                question = question,
                options = optionList,
                context = contextInfo
            )

            if (result != null) {
                "用户回复: $result"
            } else {
                "用户未回复（超时或跳过），请自行决定下一步操作"
            }
        } catch (e: Exception) {
            Log.e(TAG, "请求用户协助失败", e)
            "错误: 请求用户协助失败 - ${e.message}"
        }
    }
}
