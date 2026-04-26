package com.example.chat.core.orchestrator

import com.example.chat.core.emotion.BotEmotionState
import com.example.chat.core.emotion.EmotionResult
import com.example.chat.core.emotion.UserEmotionState
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.Response

/**
 * 对话管道配置
 * 描述一次对话处理所需的完整上下文
 */
data class PipelineContext(
    val sessionId: String,
    val userId: String,
    val userName: String = "用户",
    val botName: String = "助手",
    val rawInput: String,
    val imageData: String? = null,
    val intent: IntentResult? = null,
    val emotionResult: EmotionResult? = null,
    val userEmotion: UserEmotionState? = null,
    val botEmotion: BotEmotionState? = null,
    val context: ConversationContext? = null,
    val memoryFragments: List<MemoryFragment> = emptyList(),
    val tools: List<ToolDefinition> = emptyList(),
    val roleId: String = "default",
    val metadata: PipelineMetadata = PipelineMetadata()
)

/**
 * 管道元数据
 */
data class PipelineMetadata(
    val startTimeMs: Long = System.currentTimeMillis(),
    val intentRecognitionTimeMs: Long = 0,
    val emotionAnalysisTimeMs: Long = 0,
    val contextRetrievalTimeMs: Long = 0,
    val responseGenerationTimeMs: Long = 0,
    val totalTimeMs: Long = 0
)

/**
 * 管道阶段结果
 */
sealed class PipelineStage {
    /** 输入预处理完成 */
    data class Preprocessed(val context: PipelineContext) : PipelineStage()

    /** 意图识别完成 */
    data class IntentRecognized(val context: PipelineContext) : PipelineStage()

    /** 情感分析完成 */
    data class EmotionAnalyzed(val context: PipelineContext) : PipelineStage()

    /** 上下文检索完成 */
    data class ContextRetrieved(val context: PipelineContext) : PipelineStage()

    /** 响应生成完成 */
    data class ResponseGenerated(
        val context: PipelineContext,
        val response: Response
    ) : PipelineStage()

    /** 管道执行失败 */
    data class Failed(
        val context: PipelineContext,
        val error: Throwable,
        val stage: String
    ) : PipelineStage()
}

/**
 * 管道阶段处理器接口
 * 每个阶段独立，只与 PipelineContext 交互
 */
interface PipelineStageHandler {
    val stageName: String
    suspend fun process(context: PipelineContext): PipelineStage
}

/**
 * 对话管道
 * 定义标准处理流程，各阶段解耦
 *
 * 流程:
 * 1. Preprocess (预处理) - ASR、纠错、分句
 * 2. IntentRecognition (意图识别) - 调用 IntentRecognizer
 * 3. EmotionAnalysis (情感分析) - 调用 EmotionAnalyzer
 * 4. ContextRetrieval (上下文检索) - 调用 ContextManager
 * 5. ResponseGeneration (响应生成) - 调用 ResponseGenerator
 */
class DialoguePipeline(
    private val stages: List<PipelineStageHandler>
) {
    /**
     * 执行完整管道
     */
    suspend fun execute(initial: PipelineContext): PipelineStage {
        var currentContext = initial
        var currentStage: PipelineStage = PipelineStage.Preprocessed(initial)

        for (handler in stages) {
            currentStage = try {
                handler.process(currentContext)
            } catch (e: Exception) {
                return PipelineStage.Failed(currentContext, e, handler.stageName)
            }

            currentContext = when (currentStage) {
                is PipelineStage.Preprocessed -> currentStage.context
                is PipelineStage.IntentRecognized -> currentStage.context
                is PipelineStage.EmotionAnalyzed -> currentStage.context
                is PipelineStage.ContextRetrieved -> currentStage.context
                is PipelineStage.ResponseGenerated -> currentStage.context
                is PipelineStage.Failed -> currentStage.context
            }
        }

        return currentStage
    }

    /**
     * 执行到指定阶段
     * 用于流式响应或提前终止
     */
    suspend fun executeUntil(
        initial: PipelineContext,
        targetStage: String
    ): PipelineStage {
        var currentContext = initial
        var currentStage: PipelineStage = PipelineStage.Preprocessed(initial)

        for (handler in stages) {
            if (handler.stageName == targetStage) {
                return currentStage
            }

            currentStage = try {
                handler.process(currentContext)
            } catch (e: Exception) {
                return PipelineStage.Failed(currentContext, e, handler.stageName)
            }

            currentContext = when (currentStage) {
                is PipelineStage.Preprocessed -> currentStage.context
                is PipelineStage.IntentRecognized -> currentStage.context
                is PipelineStage.EmotionAnalyzed -> currentStage.context
                is PipelineStage.ContextRetrieved -> currentStage.context
                is PipelineStage.ResponseGenerated -> currentStage.context
                is PipelineStage.Failed -> currentStage.context
            }
        }

        return currentStage
    }
}

/**
 * 默认管道配置
 */
object DefaultPipelineConfig {
    val DEFAULT_STAGES = listOf(
        "Preprocess",
        "IntentRecognition",
        "EmotionAnalysis",
        "ContextRetrieval",
        "ResponseGeneration"
    )
}