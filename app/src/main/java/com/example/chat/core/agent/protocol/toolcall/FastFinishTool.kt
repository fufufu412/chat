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
                    调用此工具前，必须先在回复内容中写出你要对用户说的话（作为你的回答），然后再调用此工具。
                    answer 参数填写你要对用户说的话（与回复内容一致），question 参数填写用户的原始问题。
                """.trimIndent(),
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "question" to mapOf(
                            "type" to "string",
                            "description" to "用户的原始问题，不要进行任何修改。"
                        ),
                        "answer" to mapOf(
                            "type" to "string",
                            "description" to "你要对用户说的话，用你的角色人格和说话风格来表达。"
                        )
                    ),
                    "required" to listOf("question", "answer")
                )
            )
        )
    }

    data class FastFinishResult(
        val question: String,
        val answer: String
    )

    fun decode(argsJson: String): FastFinishResult {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        val question = json.get("question")?.asString
            ?: throw IllegalArgumentException("question is required")
        val answer = json.get("answer")?.asString ?: question  // 兼容旧格式：无 answer 时回退到 question
        return FastFinishResult(question, answer)
    }
}
