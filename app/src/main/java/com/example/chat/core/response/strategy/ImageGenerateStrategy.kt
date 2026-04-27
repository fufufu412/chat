package com.example.chat.core.response.strategy

import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片生成策略 - 处理图片生成意图
 */
@Singleton
class ImageGenerateStrategy @Inject constructor(
    private val imageResponseGenerator: ImageResponseGenerator
) : ResponseStrategy {

    override val supportedIntent: IntentType = IntentType.IMAGE_GENERATE

    override suspend fun generate(request: GenerationRequest): StrategyResult {
        val response = imageResponseGenerator.generateImageResponse(request)
        return StrategyResult(
            response = response,
            modelUsed = "image-generation"
        )
    }
}