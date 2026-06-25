package com.example.chat.core.prompt

import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt Runtime 门面类
 *
 * 统一的 Prompt 管理入口，整合：
 * - 模板加载
 * - 变量解析
 * - 模板渲染
 * - 渲染缓存
 *
 * 支持自动初始化：首次使用时自动加载模板
 */
@Singleton
class PromptRuntime @Inject constructor(
    private val templateLoader: PromptTemplateLoader,
    private val templateEngine: PromptTemplateEngine,
    private val variableResolver: PromptVariableResolver,
    private val renderCache: PromptRenderCache
) {
    companion object {
        private const val TAG = "PromptRuntime"

        // 预定义的模板 ID
        const val EMOTION_ANALYSIS = "emotion_analysis"
        const val BOT_EMOTION_ANALYSIS = "bot_emotion_analysis"
        const val IMAGE_ENHANCE = "image_enhance"

        // Agent 模板 ID（ReAct 引擎的 system prompt 拆层）
        const val AGENT_WORK_METHOD = "agent_work_method"          // 工作方式（finish/ask_user/delegate_tasks 等元工具约定）
        const val AGENT_CURRENT_ENVIRONMENT = "agent_current_environment"  // 当前环境（时间/位置/无障碍服务）

        // 行程调度模板 ID
        const val SCHEDULER_USER_REMINDER = "scheduler_user_reminder"       // 用户行程提醒
        const val SCHEDULER_AI_REMINDER = "scheduler_ai_reminder"           // AI角色行程提醒
        const val SCHEDULER_AI_DAILY_GENERATE = "scheduler_ai_daily_generate" // AI每日行程生成
        const val SCHEDULER_SELFIE_PROMPT = "scheduler_selfie_prompt"       // 自拍照片生成

        // 响应润色模板 ID
        const val TOOL_RESULT_TASK = "tool_result_task"
        const val TOOL_RESULT_IDENTITY_REFRAME = "tool_result_identity_reframe"
        const val FAST_FINISH_TASK = "fast_finish_task"
        const val EMOJI_STICKER_TASK = "emoji_sticker_task"

        // 静态子模板（不依赖动态变量，可跨会话缓存）
        val STATIC_TEMPLATES = setOf(
            AGENT_WORK_METHOD,
            FAST_FINISH_TASK,
            EMOJI_STICKER_TASK,
            TOOL_RESULT_IDENTITY_REFRAME
        )
    }

    // 初始化状态
    private var initialized = false
    private val initMutex = Mutex()

    /**
     * 初始化 Prompt Runtime
     * 幂等操作，多次调用只执行一次
     */
    suspend fun initialize(): Result<Unit> {
        if (initialized) return Result.success(Unit)

        return initMutex.withLock {
            if (initialized) return@withLock Result.success(Unit)

            Log.i(TAG, "Initializing Prompt Runtime...")
            val result = templateLoader.initialize()
            if (result.isSuccess) {
                initialized = true
                // 预热静态模板缓存
                warmupStaticCache()
                Log.i(TAG, "Prompt Runtime initialized: ${templateLoader.getStats()}")
            }
            result
        }
    }

    /**
     * 预热静态模板缓存
     */
    private fun warmupStaticCache() {
        STATIC_TEMPLATES.forEach { templateId ->
            val template = templateLoader.getTemplate(templateId) ?: return@forEach
            // 静态模板使用空上下文渲染
            val result = templateEngine.render(template, emptyMap())
            if (result.success) {
                renderCache.putStatic(templateId, result.result)
                Log.d(TAG, "Warmed up static cache: $templateId")
            }
        }
    }

    /**
     * 开始新会话
     * 清除上一会话的动态缓存，保留静态缓存
     */
    fun startNewSession(sessionId: String) {
        renderCache.startNewSession(sessionId)
        Log.d(TAG, "Started new session: $sessionId")
    }

    /**
     * 确保已初始化（挂起函数，会等待初始化完成）
     */
    suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            // 双重检查
            if (!initialized) {
                Log.w(TAG, "PromptRuntime auto-initializing on first use...")
                initialize()
            }
        }
    }

    /**
     * 确保已初始化（同步检查，用于非 suspend 函数）
     */
    private fun ensureInitializedSync() {
        if (!initialized) {
            Log.w(TAG, "PromptRuntime not initialized! Templates may not be loaded. " +
                "Call initialize() at app startup for best performance.")
        }
    }

    /**
     * 渲染情感分析 Prompt
     */
    fun renderEmotionPrompt(
        text: String,
        context: String? = null
    ): RenderResult {
        ensureInitializedSync()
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
        ensureInitializedSync()
        val template = templateLoader.getTemplate(IMAGE_ENHANCE)
            ?: return RenderResult(false, "", listOf("模板不存在: $IMAGE_ENHANCE"))

        val context = variableResolver.resolveImageContext(userPrompt, style, quality, size)
        return templateEngine.render(template, context)
    }

    /**
     * 使用自定义模板渲染（带缓存）
     */
    fun render(
        templateId: String,
        context: Map<String, Any>
    ): RenderResult {
        ensureInitializedSync()

        // 1. 检查静态缓存
        if (templateId in STATIC_TEMPLATES) {
            val staticResult = renderCache.getStatic(templateId)
            if (staticResult != null) {
                Log.v(TAG, "Using static cache for: $templateId")
                return RenderResult(true, staticResult)
            }
        }

        // 2. 检查动态缓存
        val cachedResult = renderCache.get(templateId, context)
        if (cachedResult != null) {
            return RenderResult(true, cachedResult)
        }

        // 3. 执行渲染
        val template = templateLoader.getTemplate(templateId)
            ?: return RenderResult(false, "", listOf("模板不存在: $templateId"))

        val result = templateEngine.render(template, context)

        // 4. 缓存成功结果
        if (result.success && templateId !in STATIC_TEMPLATES) {
            renderCache.put(templateId, context, result.result)
        }

        return result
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
        ensureInitializedSync()
        return templateLoader.getTemplate(id)
    }

    /**
     * 获取分类下所有模板
     */
    fun getTemplatesByCategory(category: PromptCategory): List<PromptTemplate> {
        ensureInitializedSync()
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
        return templateLoader.reload().also {
            if (it.isSuccess) {
                // 重新预热静态缓存
                warmupStaticCache()
                Log.i(TAG, "Prompt Runtime reloaded: ${templateLoader.getStats()}")
            }
        }
    }

    /**
     * 仅重试 Nacos 通道（用于 ConfigManager 初始化完成后兜底走 Nacos）
     *
     * 配合 AppInitializer 流程：
     * 1. initialize() 阶段 NacosConfig 未注入，走 assets
     * 2. ConfigManager.initialize() 完成后调本方法，重新走 Nacos
     * 3. 命中则覆盖现有 templates，未命中则保持 assets 内容不变
     */
    suspend fun retryLoadFromNacos(): Result<Unit> {
        return try {
            val hit = templateLoader.retryLoadFromNacosOnly()
            if (hit) {
                warmupStaticCache()
                Log.i(TAG, "Prompt Runtime Nacos 重试完成: ${templateLoader.getStats()}")
            } else {
                Log.i(TAG, "Prompt Runtime Nacos 重试未命中，保持 assets 内容")
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "Prompt Runtime Nacos 重试异常: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * 获取模板统计信息
     */
    fun getStats(): TemplateStats {
        return templateLoader.getStats()
    }

    /**
     * 获取缓存统计信息
     */
    fun getCacheStats(): CacheStats {
        return renderCache.getStats()
    }

    /**
     * 清除渲染缓存
     */
    fun clearCache() {
        renderCache.clear()
        Log.i(TAG, "Render cache cleared")
    }

    /**
     * 是否已初始化
     */
    fun isInitialized(): Boolean = initialized
}
