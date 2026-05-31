package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * Planner 快速完成工具
 *
 * 用于简单聊天问题（如"你是谁"、"你好"、"在吗"等），
 * 直接返回答案，跳过 Agent 执行流程，节省 token 和延迟。
 *
 * 与 FinishTool 的区别：
 * - FinishTool: Executor 阶段使用，在完成所有子任务后返回最终答案
 * - FastFinishTool: Planner 阶段使用，对于简单问题直接返回答案，跳过 Executor
 */
class FastFinishTool(
    private val gson: Gson = Gson()
) {
    companion object {
        private const val TAG = "FastFinishTool"
    }

    val name: String = "fast_finish"

    fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = """
                    快速完成简单聊天问题的回答。用于不需要调用工具的简单对话（如问候、自我介绍、闲聊）。
                """.trimIndent(),
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "question" to mapOf(
                            "type" to "string",
                            "description" to "用户的原始问题,不要进行任何修改。"
                        )
                    ),
                    "required" to listOf("question")
                )
            )
        )
    }

    data class FastFinishResult(
        val question: String
    )

    fun decode(argsJson: String): FastFinishResult {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        val question = json.get("question")?.asString
            ?: throw IllegalArgumentException("question is required")
        return FastFinishResult(question)
    }
}
