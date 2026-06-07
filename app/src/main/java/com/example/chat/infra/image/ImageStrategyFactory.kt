package com.example.chat.infra.image

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片生成策略工厂
 * 根据 provider 名称返回对应的生图策略
 */
@Singleton
class ImageStrategyFactory @Inject constructor(
    private val doubaoImageService: DoubaoImageService,
    private val openAIImageService: OpenAIImageService
) {
    /**
     * 获取指定 provider 的图片生成策略
     * @param provider provider 名称（如 "doubao", "openai" 等）
     * @return 对应的策略实现，默认返回 OpenAI 兼容策略
     */
    fun getStrategy(provider: String?): ImageGenerationStrategy {
        return when (provider) {
            "doubao", "volcano", "ark" -> doubaoImageService
            else -> openAIImageService  // "openai" 及所有第三方兼容平台
        }
    }
}
