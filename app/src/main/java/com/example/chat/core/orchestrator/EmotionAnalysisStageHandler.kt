package com.example.chat.core.orchestrator

import com.example.chat.core.emotion.EmotionAnalyzer
import com.example.chat.core.emotion.EmotionResult
import com.example.chat.core.emotion.UserEmotionState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 情感分析阶段处理器
 * 职责：分析用户情感状态，供后续响应生成使用
 *
 * 设计原则：
 * - 情感分析是可选的，可以通过配置跳过
 * - 分析结果存储在 context 中，响应生成阶段按需使用
 */
@Singleton
class EmotionAnalysisStageHandler @Inject constructor(
    private val emotionAnalyzer: EmotionAnalyzer
) : PipelineStageHandler {

    override val stageName: String = "EmotionAnalysis"

    override suspend fun process(context: PipelineContext): PipelineStage {
        // 如果没有意图结果，跳过情感分析
        val intent = context.intent ?: return PipelineStage.EmotionAnalyzed(context)

        val startTime = System.currentTimeMillis()

        // 根据意图类型决定是否需要详细情感分析
        val emotionResult: EmotionResult = when (intent.intent) {
            // CHAT 意图需要详细情感分析
            com.example.chat.core.intent.IntentType.CHAT -> {
                emotionAnalyzer.analyze(context.rawInput, context.metadata.toString())
            }
            // 其他意图简化为中性情感
            else -> EmotionResult.neutral()
        }

        val userEmotion: UserEmotionState = emotionAnalyzer.analyzeUserInput(context.rawInput)

        val elapsedMs = System.currentTimeMillis() - startTime

        val updatedContext = context.copy(
            emotionResult = emotionResult,
            userEmotion = userEmotion,
            metadata = context.metadata.copy(
                emotionAnalysisTimeMs = elapsedMs
            )
        )

        return PipelineStage.EmotionAnalyzed(updatedContext)
    }
}