package com.example.chat.core.orchestrator

import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.UserInput
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 意图识别阶段处理器
 * 职责：调用 IntentRecognizer 识别用户意图
 *
 * 此处理器不直接依赖 MCPManager，工具信息通过 PipelineContext.tools 传入
 */
@Singleton
class IntentRecognitionStageHandler @Inject constructor(
    private val intentRecognizer: IntentLLMRecognizer
) : PipelineStageHandler {

    override val stageName: String = "IntentRecognition"

    override suspend fun process(context: PipelineContext): PipelineStage {
        val startTime = System.currentTimeMillis()

        val input = UserInput(
            text = context.rawInput,
            imageData = context.imageData,
            sessionId = context.sessionId,
            userId = context.userId
        )

        val intentResult: IntentResult = try {
            intentRecognizer.recognize(input)
        } catch (e: Exception) {
            // 意图识别失败时返回默认 CHAT 意图
            IntentResult.defaultChat(context.rawInput)
        }

        val elapsedMs = System.currentTimeMillis() - startTime

        val updatedContext = context.copy(
            intent = intentResult,
            metadata = context.metadata.copy(
                intentRecognitionTimeMs = elapsedMs
            )
        )

        return PipelineStage.IntentRecognized(updatedContext)
    }
}