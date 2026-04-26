package com.example.chat.core.orchestrator

import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.RoleManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 响应生成阶段处理器
 * 职责：组装 prompt、调用 LLM、决定是否执行工具、返回响应
 *
 * 此处理器是管道的最后一个阶段，返回最终响应
 *
 * 设计原则：
 * - 不直接依赖 MCPManager，工具列表从 context.tools 传入
 * - 不直接构建 prompt，委托给专门的 PromptBuilder
 * - 工具执行逻辑在 ResponseGenerator 内部，orchestrator 只负责调用
 */
@Singleton
class ResponseGenerationStageHandler @Inject constructor(
    private val responseGenerator: ResponseGenerator,
    private val roleManager: RoleManager
) : PipelineStageHandler {

    override val stageName: String = "ResponseGeneration"

    override suspend fun process(context: PipelineContext): PipelineStage {
        val startTime = System.currentTimeMillis()

        // 1. 获取当前角色
        val role = roleManager.getRole(context.roleId)
            ?: roleManager.getActiveRole()
            ?: throw IllegalStateException("No active role found")

        // 2. 构建 GenerationRequest
        val request = buildGenerationRequest(context, role)

        // 3. 生成响应
        val response = try {
            responseGenerator.generateAndLog(request, generateMessageId(context))
        } catch (e: Exception) {
            return PipelineStage.Failed(
                context,
                e,
                stageName
            )
        }

        val elapsedMs = System.currentTimeMillis() - startTime

        val updatedContext = context.copy(
            metadata = context.metadata.copy(
                responseGenerationTimeMs = elapsedMs,
                totalTimeMs = System.currentTimeMillis() - context.metadata.startTimeMs
            )
        )

        return PipelineStage.ResponseGenerated(updatedContext, response)
    }

    /**
     * 构建生成请求
     * 将 PipelineContext 转换为 ResponseGenerator 所需的格式
     */
    private fun buildGenerationRequest(
        context: PipelineContext,
        role: com.example.chat.core.role.BotRole
    ): GenerationRequest {
        return GenerationRequest(
            intent = context.intent!!,
            context = context.context!!,
            role = role,
            constraints = com.example.chat.core.response.GenerationConstraints(
                maxTokens = role.defaultModel.maxTokens,
                temperature = role.defaultModel.temperature
            ),
            imageData = context.imageData,
            tools = context.tools.ifEmpty { null },
            userEmotionState = context.userEmotion,
            botEmotionState = context.botEmotion,
            messageId = generateMessageId(context)
        )
    }

    private fun generateMessageId(context: PipelineContext): String {
        return "${context.sessionId}_${System.currentTimeMillis()}"
    }
}