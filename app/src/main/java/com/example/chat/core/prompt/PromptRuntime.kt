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
        const val CHAT_SYSTEM = "chat_system"
        const val CHAT_SIMPLE = "chat_simple"

        // 聊天子模板 ID
        const val CHAT_LOCATION_TIME = "chat_location_time"
        const val CHAT_CORE_IDENTITY = "chat_core_identity"
        const val CHAT_PERSONALITY_TRAITS = "chat_personality_traits"
        const val CHAT_DYNAMIC_PROFILE = "chat_dynamic_profile"
        const val CHAT_BEHAVIOR_PARAMS = "chat_behavior_params"
        const val CHAT_MEMORY_HINTS = "chat_memory_hints"
        const val CHAT_EXAMPLES = "chat_examples"
        const val CHAT_PRONOUN_GUIDANCE = "chat_pronoun_guidance"
        const val CHAT_STYLE_GUIDANCE = "chat_style_guidance"
        const val CHAT_TOOL_CONTEXT = "chat_tool_context"
        const val CHAT_DEPTH_PROMPT = "chat_depth_prompt"
        const val CHAT_PHI = "chat_phi"

        // Agent 模板 ID
        const val AGENT_SUMMARIZE = "agent_summarize"     // Agent 结果归纳模板（角色润色）

        // 行程调度模板 ID
        const val SCHEDULER_USER_REMINDER = "scheduler_user_reminder"       // 用户行程提醒
        const val SCHEDULER_AI_REMINDER = "scheduler_ai_reminder"           // AI角色行程提醒
        const val SCHEDULER_AI_DAILY_GENERATE = "scheduler_ai_daily_generate" // AI每日行程生成
        const val SCHEDULER_SELFIE_PROMPT = "scheduler_selfie_prompt"       // 自拍照片生成

        // SubAgent 模板 ID
        const val SUBAGENT_SYSTEM = "subagent_system"

        // 响应润色模板 ID
        const val TOOL_RESULT_TASK = "tool_result_task"
        const val TOOL_RESULT_IDENTITY_REFRAME = "tool_result_identity_reframe"
        const val FAST_FINISH_TASK = "fast_finish_task"
        const val EMOJI_STICKER_TASK = "emoji_sticker_task"

        // 静态子模板（不依赖动态变量，可跨会话缓存）
        val STATIC_TEMPLATES = setOf(
            CHAT_STYLE_GUIDANCE,
            CHAT_PRONOUN_GUIDANCE,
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
     * 渲染聊天系统 Prompt
     */
    fun renderChatPrompt(
        templateId: String,
        context: Map<String, Any>
    ): RenderResult {
        return render(templateId, context)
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

    /**
     * 渲染聊天系统 Prompt（组合多个子模板）
     *
     * @param context 包含所有子模板所需变量的上下文
     * @return 渲染结果
     */
    fun renderChatSystemPrompt(context: ChatPromptContext): RenderResult {
        ensureInitializedSync()

        val sections = mutableMapOf<String, String>()
        val errors = mutableListOf<String>()

        // 1. 渲染位置时间部分
        val locationTimeResult = render(CHAT_LOCATION_TIME, context.toLocationTimeContext())
        if (locationTimeResult.success) {
            sections["locationTimeSection"] = locationTimeResult.result
        } else {
            errors.addAll(locationTimeResult.errors)
        }

        // 2. 渲染核心身份部分
        val identityResult = render(CHAT_CORE_IDENTITY, context.toIdentityContext())
        if (identityResult.success) {
            sections["coreIdentitySection"] = identityResult.result
        } else {
            errors.addAll(identityResult.errors)
        }

        // 2.5 渲染性格特质部分（可选）
        if (context.hasPersonalityData()) {
            val personalityResult = render(CHAT_PERSONALITY_TRAITS, context.toPersonalityTraitsContext())
            if (personalityResult.success) {
                sections["personalityTraitsSection"] = personalityResult.result
            }
        }

        // 2.6 渲染动态画像部分（可选）
        if (context.hasDynamicProfile()) {
            val dynamicResult = render(CHAT_DYNAMIC_PROFILE, context.toDynamicProfileContext())
            if (dynamicResult.success) {
                sections["dynamicProfileSection"] = dynamicResult.result
            }
        }

        // 3. 渲染行为参数部分（可选）
        if (context.hasBehaviorParams()) {
            val behaviorResult = render(CHAT_BEHAVIOR_PARAMS, context.toBehaviorContext())
            if (behaviorResult.success) {
                sections["behaviorSection"] = behaviorResult.result
            }
        }

        // 4. 渲染记忆线索部分（可选）
        if (context.hasMemory()) {
            val memoryResult = render(CHAT_MEMORY_HINTS, context.toMemoryContext())
            if (memoryResult.success) {
                sections["memorySection"] = memoryResult.result
            }
        }

        // 5. 渲染工具执行记录部分（可选）
        Log.d(TAG, "renderChatSystemPrompt: hasToolRecords=${context.hasToolRecords()}, toolRecords.size=${context.toolRecords.size}")
        if (context.hasToolRecords()) {
            val toolContext = context.toToolContextMap()
            Log.d(TAG, "renderChatSystemPrompt: toolContext=$toolContext")
            val toolResult = render(CHAT_TOOL_CONTEXT, toolContext)
            Log.d(TAG, "renderChatSystemPrompt: toolResult.success=${toolResult.success}, toolResult.result=${toolResult.result.take(100)}")
            if (toolResult.success) {
                sections["toolContextSection"] = toolResult.result
            } else {
                Log.w(TAG, "renderChatSystemPrompt: tool render failed: ${toolResult.errors}")
                errors.addAll(toolResult.errors)
            }
        }

        // 6. 渲染对话示例部分
        val examplesResult = render(CHAT_EXAMPLES, context.toExamplesContext())
        if (examplesResult.success) {
            sections["examplesSection"] = examplesResult.result
        }

        // 7. 渲染代词语义说明部分（静态缓存）
        val pronounResult = render(CHAT_PRONOUN_GUIDANCE, context.toPronounContext())
        if (pronounResult.success) {
            sections["pronounGuidanceSection"] = pronounResult.result
        } else {
            errors.addAll(pronounResult.errors)
        }

        // 8. 渲染对话风格指导部分（静态缓存）
        val styleResult = render(CHAT_STYLE_GUIDANCE, emptyMap())
        if (styleResult.success) {
            sections["styleGuidanceSection"] = styleResult.result
        } else {
            errors.addAll(styleResult.errors)
        }

        // 9. 渲染 PHI（Post-History Instructions）— 最终约束
        val phiResult = render(CHAT_PHI, context.toPhiContext())
        if (phiResult.success) {
            sections["phiSection"] = phiResult.result
        }

        // 如果有错误，返回失败
        if (errors.isNotEmpty()) {
            return RenderResult(false, "", errors)
        }

        // 渲染主模板
        return render(CHAT_SYSTEM, sections)
    }

    /**
     * 渲染单个子模板
     */
    fun renderSubTemplate(templateId: String, context: Map<String, Any>): RenderResult {
        return render(templateId, context)
    }
}

/**
 * 聊天 Prompt 上下文
 * 封装所有聊天系统 Prompt 所需的变量
 */
data class ChatPromptContext(
    // 角色信息
    val roleName: String,
    val rolePrompt: String = "",
    val hasCustomPrompt: Boolean = false,

    // 位置时间
    val currentTime: String = "",
    val currentWeekday: String = "",
    val hasLocation: Boolean = false,
    val locationAddress: String = "",
    val locationLatitude: String = "",
    val locationLongitude: String = "",

    // 行为参数
    val isCold: Boolean = false,
    val isWarm: Boolean = false,
    val isMelancholy: Boolean = false,
    val isProtective: Boolean = false,
    val isPlayful: Boolean = false,
    val hasEmotionRecovered: Boolean = false,

    // 记忆
    val memoryFragments: List<String> = emptyList(),

    // 示例
    val examples: List<Map<String, String>> = emptyList(),

    // 工具执行记录（经去冗余过滤后的有效记录）
    val toolRecords: List<Map<String, String>> = emptyList(),

    // === 结构化性格数据（Phase 1 新增） ===

    // 性格特质描述列表
    val personalityTraits: List<String> = emptyList(),

    // 价值观 [{name, description}]
    val personalityValues: List<Map<String, String>> = emptyList(),

    // 兴趣爱好 [{category, items}]
    val personalityInterests: List<Map<String, String>> = emptyList(),

    // 小习惯 [{trigger, behavior}]
    val personalityQuirks: List<Map<String, String>> = emptyList(),

    // 说话风格描述
    val speakingStyleDesc: String = "",

    // 语气词/口头禅
    val toneKeywordsList: String = "",

    // 填充词
    val fillersList: String = "",

    // emoji 使用描述
    val emojiUsageDesc: String = "",

    // 关心风格描述
    val careStyleDesc: String = "",

    // 情绪边界描述列表
    val emotionBoundaries: List<String> = emptyList(),

    // 各情绪风格描述
    val happyStyleDesc: String = "",
    val sadStyleDesc: String = "",
    val angryStyleDesc: String = "",
    val caringStyleDesc: String = "",

    // 背景故事
    val backgroundStory: String = "",

    // === 动态画像数据（Phase 1 新增） ===
    val learnedTraits: List<String> = emptyList(),
    val behavioralPatterns: List<String> = emptyList(),
    val relationshipDescription: String = "",
    val userPreferencesDescription: String = "",

    // === 性格锚定（Phase 2 预留） ===
    val personalityAnchoring: String = "",

    // === 表情包总开关（来自 RolePersonalityConfig.useEmoji） ===
    // false 表示禁用 emoji；true 表示允许，由角色情绪频率决定
    val useEmoji: Boolean = false,

    // === 叙述化性格描述（替代条目列表，让 LLM 内化角色） ===
    val personalityProse: String = ""
) {
    fun hasBehaviorParams(): Boolean {
        return isCold || isWarm || isMelancholy || isProtective || isPlayful || hasEmotionRecovered
    }

    fun hasMemory(): Boolean = memoryFragments.isNotEmpty()

    fun hasToolRecords(): Boolean = toolRecords.isNotEmpty()

    fun hasPersonalityData(): Boolean {
        return personalityProse.isNotBlank() ||
                personalityTraits.isNotEmpty() ||
                personalityValues.isNotEmpty() ||
                personalityInterests.isNotEmpty() ||
                personalityQuirks.isNotEmpty() ||
                toneKeywordsList.isNotBlank() ||
                fillersList.isNotBlank() ||
                backgroundStory.isNotBlank()
    }

    fun hasDynamicProfile(): Boolean {
        return learnedTraits.isNotEmpty() ||
                behavioralPatterns.isNotEmpty() ||
                relationshipDescription.isNotBlank() ||
                userPreferencesDescription.isNotBlank()
    }

    fun toPersonalityTraitsContext(): Map<String, Any> = mapOf(
        "hasPersonalityProse" to personalityProse.isNotBlank(),
        "personalityProse" to personalityProse,
        "hasPersonalityTraits" to personalityTraits.isNotEmpty(),
        "personalityTraits" to personalityTraits,
        "hasPersonalityValues" to personalityValues.isNotEmpty(),
        "personalityValues" to personalityValues,
        "hasPersonalityInterests" to personalityInterests.isNotEmpty(),
        "personalityInterests" to personalityInterests,
        "hasPersonalityQuirks" to personalityQuirks.isNotEmpty(),
        "personalityQuirks" to personalityQuirks,
        "hasSpeakingStyle" to speakingStyleDesc.isNotBlank(),
        "speakingStyleDesc" to speakingStyleDesc,
        "hasToneKeywords" to toneKeywordsList.isNotBlank(),
        "toneKeywordsList" to toneKeywordsList,
        "hasFillers" to fillersList.isNotBlank(),
        "fillersList" to fillersList,
        "hasEmojiUsage" to emojiUsageDesc.isNotBlank(),
        "emojiUsageDesc" to emojiUsageDesc,
        "hasCareStyle" to careStyleDesc.isNotBlank(),
        "careStyleDesc" to careStyleDesc,
        "hasEmotionBoundaries" to emotionBoundaries.isNotEmpty(),
        "emotionBoundaries" to emotionBoundaries,
        "hasHappyStyle" to happyStyleDesc.isNotBlank(),
        "happyStyleDesc" to happyStyleDesc,
        "hasSadStyle" to sadStyleDesc.isNotBlank(),
        "sadStyleDesc" to sadStyleDesc,
        "hasAngryStyle" to angryStyleDesc.isNotBlank(),
        "angryStyleDesc" to angryStyleDesc,
        "hasCaringStyle" to caringStyleDesc.isNotBlank(),
        "caringStyleDesc" to caringStyleDesc,
        "hasBackground" to backgroundStory.isNotBlank(),
        "backgroundStory" to backgroundStory
    )

    fun toDynamicProfileContext(): Map<String, Any> = mapOf(
        "hasLearnedTraits" to learnedTraits.isNotEmpty(),
        "learnedTraits" to learnedTraits,
        "hasBehavioralPatterns" to behavioralPatterns.isNotEmpty(),
        "behavioralPatterns" to behavioralPatterns,
        "hasRelationship" to relationshipDescription.isNotBlank(),
        "relationshipDescription" to relationshipDescription,
        "hasUserPreferences" to userPreferencesDescription.isNotBlank(),
        "userPreferencesDescription" to userPreferencesDescription
    )

    fun toPhiContext(): Map<String, Any> = mapOf(
        "roleName" to roleName,
        "hasToneKeywords" to toneKeywordsList.isNotBlank(),
        "toneKeywordsList" to toneKeywordsList,
        "isRestrictedOutput" to (isCold || isMelancholy),
        "disallowEmoji" to !useEmoji
    )

    fun toDepthPromptContext(emotionStateSummary: String = ""): Map<String, Any> = mapOf(
        "roleName" to roleName,
        "hasPersonalityAnchoring" to personalityAnchoring.isNotBlank(),
        "personalityAnchoring" to personalityAnchoring,
        "hasEmotionState" to emotionStateSummary.isNotBlank(),
        "emotionStateSummary" to emotionStateSummary
    )

    fun toLocationTimeContext(): Map<String, Any> = mapOf(
        "currentTime" to currentTime,
        "currentWeekday" to currentWeekday,
        "hasLocation" to hasLocation,
        "locationAddress" to locationAddress,
        "locationLatitude" to locationLatitude,
        "locationLongitude" to locationLongitude
    )

    fun toIdentityContext(): Map<String, Any> = mapOf(
        "roleName" to roleName,
        "rolePrompt" to rolePrompt,
        "hasCustomPrompt" to hasCustomPrompt
    )

    fun toBehaviorContext(): Map<String, Any> = mapOf(
        "isCold" to isCold,
        "isWarm" to isWarm,
        "isMelancholy" to isMelancholy,
        "isProtective" to isProtective,
        "isPlayful" to isPlayful,
        "hasEmotionRecovered" to hasEmotionRecovered
    )

    fun toMemoryContext(): Map<String, Any> = mapOf(
        "hasMemory" to hasMemory(),
        "memoryFragments" to memoryFragments
    )

    fun toToolContextMap(): Map<String, Any> = mapOf(
        "hasToolRecords" to hasToolRecords(),
        "toolRecords" to toolRecords
    )

    fun toExamplesContext(): Map<String, Any> = mapOf(
        "examples" to examples,
        "hasNoExamples" to examples.isEmpty()
    )

    fun toPronounContext(): Map<String, Any> = mapOf(
        "roleName" to roleName
    )

    fun toSimpleContext(): Map<String, Any> = mapOf(
        "currentTime" to currentTime,
        "currentWeekday" to currentWeekday,
        "hasLocation" to hasLocation,
        "locationAddress" to locationAddress,
        "locationLatitude" to locationLatitude,
        "locationLongitude" to locationLongitude,
        "roleName" to roleName,
        "rolePrompt" to rolePrompt,
        "hasCustomPrompt" to hasCustomPrompt,
        "isCold" to isCold,
        "isWarm" to isWarm,
        "isMelancholy" to isMelancholy,
        "isProtective" to isProtective,
        "isPlayful" to isPlayful,
        "hasEmotionRecovered" to hasEmotionRecovered,
        "hasToolRecords" to hasToolRecords(),
        "toolRecords" to toolRecords,
        "disallowEmoji" to !useEmoji
    )
}
