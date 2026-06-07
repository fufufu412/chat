package com.example.chat.infra.image

/**
 * 图片生成策略接口
 * 不同的生图服务（豆包、OpenAI 兼容等）实现此接口
 */
interface ImageGenerationStrategy {

    /** 策略名称，用于日志和显示 */
    val strategyName: String

    /** 是否支持参考图（图生图） */
    fun supportsReferenceImages(): Boolean

    /**
     * 执行图片生成
     * @param prompt 增强后的提示词
     * @param params 图片生成参数
     * @param referenceImages 参考图列表（Base64 data URI 或 URL）
     * @return 生成结果
     */
    suspend fun generate(
        prompt: String,
        params: ImageParams,
        referenceImages: List<String> = emptyList()
    ): Result<GeneratedImage>
}
