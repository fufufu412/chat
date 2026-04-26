package com.example.chat.core.orchestrator

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * 优化版对话管道
 * 支持可并行的阶段并行执行，提高处理效率
 *
 * 管道分为两个阶段组：
 * 1. 串行阶段：Preprocess → IntentRecognition（意图识别必须在情感分析和上下文检索之前）
 * 2. 并行阶段：EmotionAnalysis 和 ContextRetrieval（可以并行执行）
 * 3. 串行阶段：ResponseGeneration（必须在前两个并行组完成后执行）
 */
class OptimizedDialoguePipeline(
    private val preprocessHandler: PreprocessStageHandler,
    private val intentHandler: IntentRecognitionStageHandler,
    private val emotionHandler: EmotionAnalysisStageHandler,
    private val contextHandler: ContextRetrievalStageHandler,
    private val responseHandler: ResponseGenerationStageHandler
) {
    /**
     * 执行优化后的管道
     * EmotionAnalysis 和 ContextRetrieval 并行执行
     */
    suspend fun execute(initial: PipelineContext): PipelineStage {
        // 阶段 1: 预处理（串行）
        val preprocessStage = preprocessHandler.process(initial)
        val preprocessedContext = when (preprocessStage) {
            is PipelineStage.Preprocessed -> preprocessStage.context
            is PipelineStage.Failed -> return preprocessStage
            else -> return PipelineStage.Failed(
                initial,
                IllegalStateException("Unexpected stage from Preprocess"),
                "Preprocess"
            )
        }

        // 阶段 2: 意图识别（串行）
        val intentStage = intentHandler.process(preprocessedContext)
        val intentContext = when (intentStage) {
            is PipelineStage.IntentRecognized -> intentStage.context
            is PipelineStage.Failed -> return intentStage
            else -> return PipelineStage.Failed(
                preprocessedContext,
                IllegalStateException("Unexpected stage from IntentRecognition"),
                "IntentRecognition"
            )
        }

        // 阶段 3: 情感分析和上下文检索（并行）
        val parallelResult = coroutineScope {
            val emotionDeferred = async { emotionHandler.process(intentContext) }
            val contextDeferred = async { contextHandler.process(intentContext) }

            val emotionStage = emotionDeferred.await()
            val contextStage = contextDeferred.await()

            Pair(emotionStage, contextStage)
        }

        // 检查并行阶段结果
        val emotionContext = when (val stage = parallelResult.first) {
            is PipelineStage.EmotionAnalyzed -> stage.context
            is PipelineStage.Failed -> return stage
            else -> return PipelineStage.Failed(
                intentContext,
                IllegalStateException("Unexpected stage from EmotionAnalysis"),
                "EmotionAnalysis"
            )
        }

        val finalContext = when (val stage = parallelResult.second) {
            is PipelineStage.ContextRetrieved -> stage.context
            is PipelineStage.Failed -> return stage
            else -> return PipelineStage.Failed(
                intentContext,
                IllegalStateException("Unexpected stage from ContextRetrieval"),
                "ContextRetrieval"
            )
        }

        // 合并两个并行阶段的结果到 finalContext
        // 注意：emotionContext 和 finalContext 可能各自有不同的更新
        // 这里简单取 finalContext，因为它包含了 context 阶段的更新
        // 如果 emotion 阶段有独立的数据需要保留，需要更精细的合并策略
        val mergedContext = finalContext.copy(
            // 确保情感数据被保留
            emotionResult = emotionContext.emotionResult,
            userEmotion = emotionContext.userEmotion,
            botEmotion = emotionContext.botEmotion,
            // 合并 metadata
            metadata = finalContext.metadata.copy(
                emotionAnalysisTimeMs = emotionContext.metadata.emotionAnalysisTimeMs,
                contextRetrievalTimeMs = finalContext.metadata.contextRetrievalTimeMs
            )
        )

        // 阶段 4: 响应生成（串行）
        val responseStage = responseHandler.process(mergedContext)

        return when (responseStage) {
            is PipelineStage.ResponseGenerated -> {
                // 更新总耗时
                val finalMetadata = responseStage.context.metadata.copy(
                    totalTimeMs = System.currentTimeMillis() - initial.metadata.startTimeMs
                )
                PipelineStage.ResponseGenerated(
                    responseStage.context.copy(metadata = finalMetadata),
                    responseStage.response
                )
            }
            is PipelineStage.Failed -> responseStage
            else -> PipelineStage.Failed(
                mergedContext,
                IllegalStateException("Unexpected stage from ResponseGeneration"),
                "ResponseGeneration"
            )
        }
    }
}