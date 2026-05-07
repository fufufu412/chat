package com.example.chat.core.prompt

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt Runtime 门面类
 *
 * 统一的 Prompt 管理入口，整合：
 * - 模板加载
 * - 变量解析
 * - 模板渲染
 */
@Singleton
class PromptRuntime @Inject constructor(
    private val templateLoader: PromptTemplateLoader,
    private val templateEngine: PromptTemplateEngine,
    private val variableResolver: PromptVariableResolver
) {
    companion object {
        private const val TAG = "PromptRuntime"

        // 预定义的模板 ID
        const val INTENT_RECOGNITION = "intent_recognition"
        const val EMOTION_ANALYSIS = "emotion_analysis"
        const val IMAGE_ENHANCE = "image_enhance"
        const val CHAT_SYSTEM = "chat_system"
        const val CHAT_SIMPLE = "chat_simple"
    }

    /**
     * 初始化 Prompt Runtime
     */
    suspend fun initialize(): Result<Unit> {
        Log.i(TAG, "Initializing Prompt Runtime...")
        return templateLoader.initialize().also {
            Log.i(TAG, "Prompt Runtime initialized: ${templateLoader.getStats()}")
        }
    }

    /**
     * 渲染意图识别 Prompt
     */
    fun renderIntentPrompt(
        inputText: String,
        availableTools: List<String> = emptyList()
    ): RenderResult {
        val template = templateLoader.getTemplate(INTENT_RECOGNITION)
            ?: return RenderResult(false, "", listOf("模板不存在: $INTENT_RECOGNITION"))

        val context = variableResolver.resolveIntentContext(inputText, availableTools)
        return templateEngine.render(template, context)
    }

    /**
     * 渲染情感分析 Prompt
     */
    fun renderEmotionPrompt(
        text: String,
        context: String? = null
    ): RenderResult {
        val template = templateLoader.getTemplate(EMOTION_ANALYSIS)
            ?: return RenderResult(false, "", listOf("模板不存在: $EMOTION_ANALYSIS"))

        val emotionContext = variableResolver.resolveEmotionContext(text, context)
        return templateEngine.render(template, emotionContext)
    }

    /**
     * 渲染图片增强 Prompt
     */
    fun renderImageEnhancePrompt(
        userPrompt: String,
        style: String = "",
        quality: String = "standard",
        size: String = "1024x1024"
    ): RenderResult {
        val template = templateLoader.getTemplate(IMAGE_ENHANCE)
            ?: return RenderResult(false, "", listOf("模板不存在: $IMAGE_ENHANCE"))

        val context = variableResolver.resolveImageContext(userPrompt, style, quality, size)
        return templateEngine.render(template, context)
    }

    /**
     * 渲染聊天系统 Prompt
     */
    fun renderChatPrompt(
        templateId: String,
        context: Map<String, Any>
    ): RenderResult {
        val template = templateLoader.getTemplate(templateId)
            ?: return RenderResult(false, "", listOf("模板不存在: $templateId"))

        return templateEngine.render(template, context)
    }

    /**
     * 使用自定义模板渲染
     */
    fun render(
        templateId: String,
        context: Map<String, Any>
    ): RenderResult {
        val template = templateLoader.getTemplate(templateId)
            ?: return RenderResult(false, "", listOf("模板不存在: $templateId"))

        return templateEngine.render(template, context)
    }

    /**
     * 直接渲染模板字符串
     */
    fun renderString(
        templateString: String,
        context: Map<String, Any>
    ): RenderResult {
        return templateEngine.render(templateString, context)
    }

    /**
     * 获取模板
     */
    fun getTemplate(id: String): PromptTemplate? {
        return templateLoader.getTemplate(id)
    }

    /**
     * 获取分类下所有模板
     */
    fun getTemplatesByCategory(category: PromptCategory): List<PromptTemplate> {
        return templateLoader.getTemplatesByCategory(category)
    }

    /**
     * 检查模板是否存在
     */
    fun hasTemplate(id: String): Boolean {
        return templateLoader.hasTemplate(id)
    }

    /**
     * 重新加载模板
     */
    suspend fun reload(): Result<Unit> {
        return templateLoader.reload()
    }

    /**
     * 获取统计信息
     */
    fun getStats(): TemplateStats {
        return templateLoader.getStats()
    }
}
