package com.example.chat.core.orchestrator

import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 对话编排器
 * 对外暴露的顶层接口，协调各模块完成对话处理
 *
 * 设计原则：
 * 1. 对外隐藏管道细节，用户只需调用 process()
 * 2. 负责初始化 PipelineContext
 * 3. 注入必要的工具列表（MCP tools）
 * 4. 处理执行结果和错误
 *
 * 使用示例：
 * ```kotlin
 * val orchestrator = DialogueOrchestrator(...)
 *
 * val response = orchestrator.process(
 *     sessionId = "session_123",
 *     userId = "user_456",
 *     rawInput = "今天天气怎么样？"
 * )
 * ```
 */
@Singleton
class DialogueOrchestrator @Inject constructor(
    private val preprocessHandler: PreprocessStageHandler,
    private val intentHandler: IntentRecognitionStageHandler,
    private val emotionHandler: EmotionAnalysisStageHandler,
    private val contextHandler: ContextRetrievalStageHandler,
    private val responseHandler: ResponseGenerationStageHandler,
    private val mcpManager: MCPManager
) {
    // 优化版管道：EmotionAnalysis 和 ContextRetrieval 并行执行
    private val optimizedPipeline = OptimizedDialoguePipeline(
        preprocessHandler = preprocessHandler,
        intentHandler = intentHandler,
        emotionHandler = emotionHandler,
        contextHandler = contextHandler,
        responseHandler = responseHandler
    )

    /**
     * 处理对话输入，返回响应
     *
     * @param sessionId 会话 ID
     * @param userId 用户 ID
     * @param userName 用户昵称
     * @param botName 机器人昵称
     * @param rawInput 原始输入
     * @param imageData 可选的图片数据（Base64）
     * @param roleId 角色 ID，默认使用当前激活角色
     */
    suspend fun process(
        sessionId: String,
        userId: String,
        userName: String = "用户",
        botName: String = "助手",
        rawInput: String,
        imageData: String? = null,
        roleId: String = "default"
    ): DialogueResult {
        // 1. 获取可用工具列表
        val tools = getAvailableTools()

        // 2. 构建初始上下文
        val initialContext = PipelineContext(
            sessionId = sessionId,
            userId = userId,
            userName = userName,
            botName = botName,
            rawInput = rawInput,
            imageData = imageData,
            tools = tools,
            roleId = roleId
        )

        // 3. 执行管道（使用优化版：情感分析和上下文检索并行）
        val stage = optimizedPipeline.execute(initialContext)

        // 4. 处理结果
        return when (stage) {
            is PipelineStage.ResponseGenerated -> {
                DialogueResult.Success(
                    response = stage.response,
                    metadata = stage.context.metadata
                )
            }
            is PipelineStage.Failed -> {
                DialogueResult.Error(
                    message = stage.error.message ?: "Unknown error",
                    stage = stage.stage,
                    metadata = stage.context.metadata
                )
            }
            else -> {
                DialogueResult.Error(
                    message = "Pipeline did not complete",
                    stage = "Unknown",
                    metadata = initialContext.metadata
                )
            }
        }
    }

    /**
     * 获取可用的 MCP 工具列表
     */
    private fun getAvailableTools(): List<ToolDefinition> {
        return try {
            mcpManager.getEnabledToolDefinitions()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 执行指定阶段并返回中间结果
     * 可用于调试或流式处理
     */
    suspend fun executeUntil(
        sessionId: String,
        userId: String,
        rawInput: String,
        targetStage: String
    ): PipelineStage {
        val initialContext = PipelineContext(
            sessionId = sessionId,
            userId = userId,
            rawInput = rawInput,
            tools = getAvailableTools()
        )

        return pipeline.executeUntil(initialContext, targetStage)
    }
}

/**
 * 对话处理结果
 */
sealed class DialogueResult {
    data class Success(
        val response: Response,
        val metadata: PipelineMetadata
    ) : DialogueResult()

    data class Error(
        val message: String,
        val stage: String,
        val metadata: PipelineMetadata
    ) : DialogueResult()
}