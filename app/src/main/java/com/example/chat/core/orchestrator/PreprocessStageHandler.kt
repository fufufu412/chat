package com.example.chat.core.orchestrator

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 预处理阶段处理器
 * 职责：输入清洗、ASR结果处理、分句、纠错
 */
@Singleton
class PreprocessStageHandler @Inject constructor() : PipelineStageHandler {

    override val stageName: String = "Preprocess"

    override suspend fun process(context: PipelineContext): PipelineStage {
        val input = context.rawInput.trim()

        // 检查是否为空输入
        if (input.isEmpty()) {
            return PipelineStage.Failed(
                context,
                IllegalArgumentException("Empty input"),
                stageName
            )
        }

        // 预处理结果
        val processedInput = preprocessInput(input)

        val updatedContext = context.copy(
            rawInput = processedInput,
            metadata = context.metadata.copy(
                startTimeMs = System.currentTimeMillis()
            )
        )

        return PipelineStage.Preprocessed(updatedContext)
    }

    /**
     * 输入预处理
     */
    private fun preprocessInput(input: String): String {
        var result = input

        // 1. 去除多余空白
        result = result.replace(Regex("\\s+"), " ")

        // 2. 去除控制字符
        result = result.replace(Regex("[\\x00-\\x1F\\x7F]"), "")

        // 3. 规范化标点（中文场景）
        result = result
            .replace("，", ",")
            .replace("。", ".")
            .replace("！", "!")
            .replace("？", "?")

        // TODO: 更多预处理规则可根据需求添加
        // - 拼写纠错
        // - ASR 后处理（如"你好的" -> "你好"）
        // - 敏感词过滤

        return result
    }
}