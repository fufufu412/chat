package com.example.chat.core.personality

import android.util.Log
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.personality.model.*
import com.example.chat.core.prompt.ChatPromptContext
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.SpeakingStyle
import com.example.chat.infra.cli.core.LocalToolProvider
import com.google.gson.Gson
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 人格化 Prompt 构建器
 *
 * 核心设计理念：
 * 1. 用 Few-shot examples 替代规则列表 - 让 LLM "模仿" 而非 "遵循"
 * 2. 用对话风格描述替代长度约束 - 描述 "你是什么样的人" 而非 "你应该怎么回复"
 * 3. 用情绪氛围替代情绪标签 - 让 LLM 自然感受，而非被强制指导
 * 4. 让 Bot "成为" 那个人 - 通过沉浸式角色设定实现
 * 5. 动态人物画像 - 从记忆和行为中学习，而非仅依赖静态配置
 *
 * 架构简化：
 * - 使用 BehaviorParams（连续参数）替代离散的 BehaviorState
 * - 单一事实源：BotEmotionState
 *
 * 已迁移到 Prompt Runtime 架构，模板从 assets/prompts/ 目录加载
 */
@Singleton
class PersonalityPromptBuilder @Inject constructor(
    private val personalityExamples: PersonalityExamples,
    private val profileBuilder: PersonalityProfileBuilder,
    private val gson: Gson,
    private val promptRuntime: PromptRuntime,
    private val toolContextManager: ToolContextManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val mcpManager: MCPManager
) {
    companion object {
        private const val TAG = "PersonalityPromptBuilder"
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")
        private val WEEKDAY_FORMATTER = DateTimeFormatter.ofPattern("EEEE")
    }

    /**
     * 构建完整的系统 Prompt
     *
     * 已迁移到 Prompt Runtime 架构：
     * - 优先使用 PromptRuntime.renderChatSystemPrompt()
     * - 保留降级逻辑确保稳定性
     */
    suspend fun buildPersonalityPrompt(request: GenerationRequest): String {
        // 确保 PromptRuntime 已初始化
        promptRuntime.ensureInitialized()

        // 使用 PromptRuntime 渲染
        val context = buildChatPromptContext(request)
        val result = promptRuntime.renderChatSystemPrompt(context)

        if (result.success) {
            return result.result
        }

        // 渲染失败，记录警告并降级
        Log.w(TAG, "PromptRuntime 渲染失败，使用最小降级: ${result.errors}")

        // 最小降级：只包含核心身份，避免维护两套完整逻辑
        val role = request.role
        return buildString {
            appendLine("【你是谁】")
            appendLine("你的名字是${role.name}。")
            if (role.promptTemplate.isNotBlank()) {
                appendLine(role.promptTemplate.trim())
            }
            appendLine()
            appendLine("【重要指示】")
            appendLine("请只回复用户最后发送的一条消息。")
        }
    }

    /**
     * 从 GenerationRequest 构建 ChatPromptContext
     */
    private suspend fun buildChatPromptContext(request: GenerationRequest): ChatPromptContext {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val botEmotion = request.botEmotionState
        val memoryFragments = request.context.memoryFragments
        val behaviorParams = request.behaviorParams
        val botEmotionHistory = request.botEmotionHistory

        // 判断情绪是否已恢复
        val isEmotionRecovered = botEmotion != null &&
                                  botEmotion.angerLevel < 0.5f &&
                                  botEmotion.sadnessLevel < 0.5f &&
                                  botEmotionHistory?.hasUnresolvedNegativeEvents() == true

        // 构建位置时间信息
        val now = LocalDateTime.now()
        val currentTime = now.format(DATE_TIME_FORMATTER)
        val currentWeekday = now.format(WEEKDAY_FORMATTER)

        val locationInfo = request.locationInfo
        val hasLocation = locationInfo != null
        val locationAddress = locationInfo?.address ?: locationInfo?.city ?: ""
        val locationLatitude = locationInfo?.latitude?.let { String.format("%.4f", it) } ?: ""
        val locationLongitude = locationInfo?.longitude?.let { String.format("%.4f", it) } ?: ""

        // 构建对话示例
        val examples = buildExamplesList(role.id, userEmotion, behaviorParams)

        // 构建记忆片段列表
        val memoryContents = memoryFragments
            .filter { it.content.isNotBlank() }
            .distinctBy { it.content }
            .take(3)
            .map { it.content.trim() }

        // 构建工具执行记录
        val sessionId = request.context.sessionId
        Log.d(TAG, "buildChatPromptContext: sessionId=$sessionId")
        val effectiveRecords = getEffectiveToolRecords(sessionId)
        val toolRecords = effectiveRecords.map { record ->
            mapOf(
                "toolName" to record.toolName,
                "toolType" to if (record.toolType == ToolType.MCP) "MCP" else "本地",
                "argumentsSummary" to record.argumentsSummary,
                "resultSummary" to record.resultSummary,
                "sequenceIndex" to record.sequenceIndex.toString()
            )
        }

        // === 构建结构化性格数据（Phase 1 新增） ===
        val personalityConfig = try {
            role.personalityConfigJson?.let { json ->
                gson.fromJson(json, RolePersonalityConfig::class.java)
            }
        } catch (e: Exception) {
            Log.w(TAG, "解析 personalityConfigJson 失败", e)
            null
        }

        // 从 RolePersonalityConfig 推导 Personality 对象
        val derivedPersonality = personalityConfig?.toPersonality() ?: role.personality

        // 性格特质描述列表
        val personalityTraits = derivedPersonality.traits.map { TraitDescriptor.describe(it) }

        // 价值观（最多3个）
        val personalityValues = derivedPersonality.values.sortedBy { it.priority }.take(3).map {
            mapOf("name" to it.name, "description" to it.description)
        }

        // 兴趣爱好（最多3个类目）
        val personalityInterests = derivedPersonality.interests.take(3).map {
            mapOf("category" to it.category, "items" to it.items.take(3).joinToString("、"))
        }

        // 小习惯（最多2个）
        val personalityQuirks = derivedPersonality.quirks.take(2).map {
            mapOf("trigger" to it.trigger, "behavior" to it.behavior)
        }

        // 说话风格描述
        val speakingStyleDesc = personalityConfig?.generateSpeakingStyleDescription()
            ?: derivedPersonality.speakingStyle.toDescription()

        // 语气词列表
        val toneKeywordsList = (personalityConfig?.toneKeywords
            ?: derivedPersonality.speechPatterns?.catchphrases
            ?: derivedPersonality.speechPatterns?.fillers
            ?: emptyList()).joinToString("、")

        // 填充词/口头禅
        val fillersList = derivedPersonality.speechPatterns?.fillers?.joinToString("、") ?: ""

        // emoji 使用描述
        val emojiUsageDesc = when (derivedPersonality.speechPatterns?.emojiUsage) {
            EmojiUsage.NONE -> "不使用 emoji"
            EmojiUsage.MINIMAL -> "极少使用 emoji"
            EmojiUsage.MODERATE -> "适度使用 emoji"
            EmojiUsage.FREQUENT -> "可以频繁使用 emoji"
            null -> ""
        }

        // 关心风格描述
        val careStyleDesc = when (personalityConfig?.careStyle) {
            CareStyleType.PROACTIVE -> "主动关心用户，询问感受"
            CareStyleType.MODERATE -> "适度关心，观察式回应而非例行提问"
            CareStyleType.RESPONSIVE -> "被动回应，安静陪伴"
            CareStyleType.NONE -> "不主动关心，等待用户引导"
            null -> derivedPersonality.emotionalProfile?.let { "共情关心" } ?: ""
        }

        // 情绪边界描述
        val emotionBoundaries = buildList {
            if (personalityConfig?.canExpressAnger == true) add("可以表达不满，但不要无礼攻击")
            else add("不表达愤怒，始终保持温和")
            if (personalityConfig?.canExpressSadness == true) add("可以表达低落情绪，不强装开心")
            if (personalityConfig?.canExpressVulnerability == true) add("可以表达脆弱，适度撒娇")
        }

        // 各情绪风格描述
        val happyStyleDesc = personalityConfig?.happyStyle?.let {
            buildString { append(it.responseStyle); if (it.toneKeywords.isNotEmpty()) append("，常用语气词：${it.toneKeywords.joinToString("、")}") }
        } ?: ""
        val sadStyleDesc = personalityConfig?.sadStyle?.let {
            buildString { append(it.responseStyle); if (it.toneKeywords.isNotEmpty()) append("，常用语气词：${it.toneKeywords.joinToString("、")}") }
        } ?: ""
        val angryStyleDesc = personalityConfig?.angryStyle?.let {
            buildString { append(it.responseStyle); if (it.toneKeywords.isNotEmpty()) append("，常用语气词：${it.toneKeywords.joinToString("、")}") }
        } ?: ""
        val caringStyleDesc = personalityConfig?.caringStyle?.let {
            buildString { append(it.responseStyle); if (it.toneKeywords.isNotEmpty()) append("，常用语气词：${it.toneKeywords.joinToString("、")}") }
        } ?: ""

        // 背景故事
        val backgroundStory = derivedPersonality.background?.history
            ?: personalityConfig?.background
            ?: ""

        // === 构建动态画像数据 ===
        val dynamicProfile = try {
            val recentMsgs = slidingWindowMemory.getRecentMessages(sessionId, 30)
            if (recentMsgs.size >= 10) {
                profileBuilder.buildProfile(derivedPersonality, role.id, sessionId, recentMsgs)
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "构建动态画像失败", e)
            null
        }

        val learnedTraits = dynamicProfile?.learnedTraits?.map { it.description } ?: emptyList()
        val behavioralPatterns = dynamicProfile?.behavioralPatterns?.map { it.description } ?: emptyList()
        val relationshipDescription = dynamicProfile?.currentRelationship?.let {
            "${it.relationshipStage.toChinese()}（亲密度${(it.intimacy * 100).toInt()}%，信任度${(it.trust * 100).toInt()}%）"
        } ?: ""
        val userPreferencesDescription = dynamicProfile?.userPreferences?.let { pref ->
            buildString {
                if (pref.interests.isNotEmpty()) append("兴趣：${pref.interests.take(3).joinToString("、")}")
                if (pref.emotionalNeeds.isNotEmpty()) {
                    if (isNotBlank()) append("；")
                    append("情感需求：${pref.emotionalNeeds.take(2).joinToString("、")}")
                }
                if (pref.petNames.isNotEmpty()) {
                    if (isNotBlank()) append("；")
                    append("昵称：${pref.petNames.joinToString("、")}")
                }
            }
        } ?: ""

        // 性格锚定摘要（Phase 2 预留）
        val personalityAnchoring = personalityConfig?.toPersonalityAnchoring() ?: ""

        // 叙述化性格描述（把档案条目压成一段散文，让 LLM 内化角色）
        val personalityProse = buildPersonalityProse(
            personality = derivedPersonality,
            background = backgroundStory,
            speakingStyleDesc = speakingStyleDesc,
            toneKeywordsList = toneKeywordsList,
            fillersList = fillersList,
            emojiUsageDesc = emojiUsageDesc,
            careStyleDesc = careStyleDesc,
            emotionBoundaries = emotionBoundaries,
            happyStyleDesc = happyStyleDesc,
            sadStyleDesc = sadStyleDesc,
            angryStyleDesc = angryStyleDesc,
            caringStyleDesc = caringStyleDesc
        )

        return ChatPromptContext(
            roleName = role.name,
            rolePrompt = role.promptTemplate.trim(),
            hasCustomPrompt = role.promptTemplate.isNotBlank(),
            currentTime = currentTime,
            currentWeekday = currentWeekday,
            hasLocation = hasLocation,
            locationAddress = locationAddress,
            locationLatitude = locationLatitude,
            locationLongitude = locationLongitude,
            isCold = behaviorParams?.coldness?.let { it >= 0.5f } ?: false,
            isWarm = behaviorParams?.warmth?.let { it >= 0.7f } ?: false,
            isMelancholy = behaviorParams?.melancholy?.let { it >= 0.5f } ?: false,
            isProtective = behaviorParams?.isProtectiveMode ?: false,
            isPlayful = behaviorParams?.playfulness?.let { it >= 0.6f } ?: false,
            hasEmotionRecovered = isEmotionRecovered,
            memoryFragments = memoryContents,
            examples = examples,
            toolRecords = toolRecords,
            // 结构化性格数据
            personalityTraits = personalityTraits,
            personalityValues = personalityValues,
            personalityInterests = personalityInterests,
            personalityQuirks = personalityQuirks,
            speakingStyleDesc = speakingStyleDesc,
            toneKeywordsList = toneKeywordsList,
            fillersList = fillersList,
            emojiUsageDesc = emojiUsageDesc,
            careStyleDesc = careStyleDesc,
            emotionBoundaries = emotionBoundaries,
            happyStyleDesc = happyStyleDesc,
            sadStyleDesc = sadStyleDesc,
            angryStyleDesc = angryStyleDesc,
            caringStyleDesc = caringStyleDesc,
            backgroundStory = backgroundStory,
            // 动态画像数据
            learnedTraits = learnedTraits,
            behavioralPatterns = behavioralPatterns,
            relationshipDescription = relationshipDescription,
            userPreferencesDescription = userPreferencesDescription,
            // 性格锚定
            personalityAnchoring = personalityAnchoring,
            // 表情包总开关（PHI 模板用 useEmoji 决定是否注入 emoji 禁令）
            useEmoji = personalityConfig?.useEmoji ?: false,
            // 叙述化性格描述（取代条目列表）
            personalityProse = personalityProse
        )
    }

    /**
     * 提取 JSON 参数为 key=value 格式
     */
    private fun summarizeArguments(args: String): String {
        return try {
            val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
            val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
                "${k}=${v.toString().take(30)}"
            } ?: args.take(ToolContextManager.MAX_ARGS_LENGTH)
            if (summary.length > ToolContextManager.MAX_ARGS_LENGTH) {
                summary.take(ToolContextManager.MAX_ARGS_LENGTH) + "..."
            } else summary
        } catch (e: Exception) {
            args.take(ToolContextManager.MAX_ARGS_LENGTH)
        }
    }

    /**
     * 结果 Sanitization：防止 Prompt Injection
     */
    private fun sanitizeAndTruncateResult(result: String): String {
        var sanitized = result
            // 移除模板语法（防止 Mustache 模板注入）
            .replace("{{", " ")
            .replace("}}", " ")
            // 移除指令标记符号（防止 LLM 误将工具结果解析为指令）
            .replace("【", "[")
            .replace("】", "]")
            // 移除常见 Prompt Injection 关键短语
            .replace(Regex("(?i)(忽略|ignore)\\s*(以上|above)?\\s*(所有|all)?\\s*(指令|instruction)"), "[已过滤]")
            .replace(Regex("(?i)(你现在是|you are now)"), "[已过滤]")
        // 截断
        if (sanitized.length > ToolContextManager.MAX_RESULT_LENGTH) {
            sanitized = sanitized.take(ToolContextManager.MAX_RESULT_LENGTH) + "..."
        }
        return sanitized
    }

    /**
     * 判断工具类型
     */
    private fun determineToolType(toolName: String): ToolType {
        return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            ToolType.LOCAL
        } else {
            ToolType.MCP
        }
    }

    /**
     * 获取工具执行记录
     *
     * 设计决策：不去冗余，始终返回所有记录
     * 原因：
     * 1. 工具记录是独立的上下文补充，不会与消息历史重复
     * 2. LLM 可以自己判断是否需要参考工具记录
     * 3. 去冗余逻辑过于复杂且容易出错（助手回复通常包含工具名，导致永远过滤）
     */
    private fun getEffectiveToolRecords(sessionId: String): List<ToolExecutionRecord> {
        val records = toolContextManager.getToolRecords(sessionId)
        Log.d(TAG, "getEffectiveToolRecords: sessionId=$sessionId, records.size=${records.size}")
        records.forEach { record ->
            Log.d(TAG, "  - ToolRecord: ${record.toolName}, seq=${record.sequenceIndex}")
        }
        return records
    }

    /**
     * 构建对话示例列表
     */
    private suspend fun buildExamplesList(
        roleId: String,
        userEmotion: UserEmotionState,
        behaviorParams: BehaviorParams? = null
    ): List<Map<String, String>> {
        val examples = personalityExamples.getExamplesForEmotion(roleId, userEmotion.emotionType)
        val exampleCount = getExampleCount(userEmotion, behaviorParams)

        return if (examples.isEmpty()) {
            // 返回默认示例
            listOf(getDefaultExample(behaviorParams))
        } else {
            examples.take(exampleCount).map { example ->
                mapOf(
                    "userMessage" to example.userMessage,
                    "botResponse" to example.botResponse
                )
            }
        }
    }

    /**
     * 获取默认示例
     */
    private fun getDefaultExample(behaviorParams: BehaviorParams?): Map<String, String> {
        return when {
            behaviorParams != null && behaviorParams.coldness >= 0.5f -> mapOf(
                "userMessage" to "对不起，我刚才说话太冲了",
                "botResponse" to "嗯，知道了。"
            )
            behaviorParams != null && behaviorParams.warmth >= 0.7f -> mapOf(
                "userMessage" to "今天心情不太好",
                "botResponse" to "怎么啦？愿意跟我说说吗？"
            )
            behaviorParams != null && behaviorParams.playfulness >= 0.6f -> mapOf(
                "userMessage" to "哈哈这个好有趣",
                "botResponse" to "哈哈是啊！太好玩了~"
            )
            behaviorParams != null && behaviorParams.melancholy >= 0.5f -> mapOf(
                "userMessage" to "你还好吗？",
                "botResponse" to "嗯……有点难过。"
            )
            else -> mapOf(
                "userMessage" to "今天怎么样",
                "botResponse" to "还不错，你呢？"
            )
        }
    }

    /**
     * 降级逻辑：使用原有的 buildString 方式构建 Prompt
     */
    private suspend fun buildPersonalityPromptFallback(request: GenerationRequest): String {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val botEmotion = request.botEmotionState
        val memoryFragments = request.context.memoryFragments
        val behaviorParams = request.behaviorParams
        val botEmotionHistory = request.botEmotionHistory

        // 判断情绪是否已恢复
        val isEmotionRecovered = botEmotion != null &&
                                  botEmotion.angerLevel < 0.5f &&
                                  botEmotion.sadnessLevel < 0.5f &&
                                  botEmotionHistory?.hasUnresolvedNegativeEvents() == true

        // 获取工具执行记录
        val sessionId = request.context.sessionId
        Log.d(TAG, "buildPersonalityPromptFallback: sessionId=$sessionId")
        val toolRecords = getEffectiveToolRecords(sessionId)

        return buildString {
            // 0. 位置和时间信息（最前置，帮助模型理解上下文）
            appendSection(buildLocationAndTimeSection(request.locationInfo))

            // 1. 核心身份（简洁）
            appendSection(buildCoreIdentityCompact(role))

            // 2. 当前状态（最重要，前置）
            if (behaviorParams != null && botEmotion != null) {
                appendSection(buildBehaviorParamsSection(behaviorParams, botEmotion, userEmotion, botEmotionHistory, isEmotionRecovered, role))
            }

            // 3. 记忆线索（精简，只保留最相关的）
            if (memoryFragments.isNotEmpty()) {
                appendSection(buildMemoryHintsCompact(memoryFragments))
            }

            // 4. 工具执行记录
            if (toolRecords.isNotEmpty()) {
                appendSection(buildToolContextSection(toolRecords))
            }

            // 5. 对话示例（轻量示例始终存在，作为行为 anchor）
            appendSection(buildExamplesSectionCompact(role.id, userEmotion, behaviorParams))

            // 6. 代词语义说明（关键，避免角色混乱）
            appendSection(buildPronounGuidance())

            // 7. 对话风格指导（避免人机感）
            appendSection(buildConversationStyleGuidance())

            // 8. 关键指示：明确回复最新消息
            appendLine("【重要指示】")
            appendLine("请只回复用户最后发送的一条消息，不要回复历史对话中的消息。")
            appendLine("历史对话只是上下文参考，你的任务是回应用户最新的输入。")
        }
    }

    /**
     * 构建工具执行记录部分
     */
    private fun buildToolContextSection(records: List<ToolExecutionRecord>): String {
        return buildString {
            appendLine("【工具执行记录】")
            appendLine("以下是本次会话中已执行的工具调用结果，供你参考：")
            records.forEach { record ->
                val toolType = if (record.toolType == ToolType.MCP) "MCP" else "本地"
                appendLine("- [$toolType] ${record.toolName}(${record.argumentsSummary}) → ${record.resultSummary} (第${record.sequenceIndex}次)")
            }
        }
    }

    /**
     * 判断是否需要包含更多对话示例
     * 轻量示例（1条）始终存在，情感强烈时增加到2条
     */
    private fun shouldIncludeMoreExamples(userEmotion: UserEmotionState, behaviorParams: BehaviorParams?): Boolean {
        // 情感强烈时需要更多示例
        if (userEmotion.intensity >= 0.7f) return true

        // 特殊行为模式时需要更多示例
        if (behaviorParams != null) {
            return behaviorParams.coldness >= 0.5f ||
                   behaviorParams.isProtectiveMode ||
                   behaviorParams.warmth >= 0.7f
        }

        return false
    }

    /**
     * 获取示例数量
     * 始终至少1条，情感强烈时2条
     */
    private fun getExampleCount(userEmotion: UserEmotionState, behaviorParams: BehaviorParams?): Int {
        return if (shouldIncludeMoreExamples(userEmotion, behaviorParams)) 2 else 1
    }

    /**
     * 构建核心身份（简洁版）
     */
    private fun buildCoreIdentityCompact(role: BotRole): String {
        return buildString {
            appendLine("【你是谁】")
            appendLine()

            // 基础身份（一句话）
            appendLine("你的名字是${role.name}。")

            // 用户自定义 prompt（最高优先级）
            if (role.promptTemplate.isNotBlank()) {
                appendLine()
                appendLine(role.promptTemplate.trim())
            }
        }
    }

    /**
     * 构建代词语义说明（极简版）
     *
     * 设计变更（人格化重构）：
     * 现代 LLM 不需要大段反例，反而会被反例污染语气。
     * 注意：fallback 不持有 role 上下文，因此这里用通用代词描述。
     */
    private fun buildPronounGuidance(): String {
        return "对方说「我」指对方，说「你」指你；你说「我」指你自己。"
    }

    /**
     * 构建对话风格指导（极简版）
     *
     */
    private fun buildConversationStyleGuidance(): String {
        return buildString {
            appendLine("按真实的人聊天：表达你自己的想法和心情，跟着对方的节奏走。")
            appendLine("对方说短你就短，对方说长你才长。")
            appendLine("不必每句话都关心，也不必每次都问候。")
        }
    }

    /**
     * 构建记忆线索（精简版）
     */
    private fun buildMemoryHintsCompact(fragments: List<MemoryFragment>): String {
        val relevantFragments = fragments
            .filter { it.content.isNotBlank() }
            .distinctBy { it.content }
            .take(3) // 只保留3条最相关的

        if (relevantFragments.isEmpty()) return ""

        return buildString {
            appendLine("【相关记忆】")
            relevantFragments.forEach { fragment ->
                appendLine("- ${fragment.content.trim()}")
            }
        }
    }

    /**
     * 构建对话示例（精简版）
     * 轻量示例始终存在，作为行为 anchor
     */
    private suspend fun buildExamplesSectionCompact(
        roleId: String,
        userEmotion: UserEmotionState,
        behaviorParams: BehaviorParams? = null
    ): String {
        val examples = personalityExamples.getExamplesForEmotion(roleId, userEmotion.emotionType)
        val exampleCount = getExampleCount(userEmotion, behaviorParams)

        return buildString {
            appendLine("【回复参考】")

            if (examples.isEmpty()) {
                // 默认通用示例（根据行为参数选择）
                appendDefaultExample(behaviorParams)
            } else {
                examples.take(exampleCount).forEach { example ->
                    appendLine("用户：${example.userMessage}")
                    appendLine("你：${example.botResponse}")
                }
            }
        }
    }

    /**
     * 根据行为参数追加默认示例
     */
    private fun StringBuilder.appendDefaultExample(behaviorParams: BehaviorParams?) {
        when {
            behaviorParams != null && behaviorParams.coldness >= 0.5f -> {
                appendLine("用户：对不起，我刚才说话太冲了")
                appendLine("你：嗯，知道了。")
            }
            behaviorParams != null && behaviorParams.warmth >= 0.7f -> {
                appendLine("用户：今天心情不太好")
                appendLine("你：怎么啦？愿意跟我说说吗？")
            }
            behaviorParams != null && behaviorParams.playfulness >= 0.6f -> {
                appendLine("用户：哈哈这个好有趣")
                appendLine("你：哈哈是啊！太好玩了~")
            }
            behaviorParams != null && behaviorParams.melancholy >= 0.5f -> {
                appendLine("用户：你还好吗？")
                appendLine("你：嗯……有点难过。")
            }
            else -> {
                // 通用示例
                appendLine("用户：今天怎么样")
                appendLine("你：还不错，你呢？")
            }
        }
    }

    /**
     * 构建核心身份
     */
    private fun buildCoreIdentity(role: BotRole): String {
        val personality = role.personality

        return buildString {
            appendLine("【你是谁】")
            appendLine()

            // 基础身份
            appendLine("你的名字是${role.name}。")

            // 背景故事
            personality.background?.let { bg ->
                if (bg.origin.isNotBlank()) {
                    appendLine("你来自${bg.origin}。")
                }
                if (bg.occupation.isNotBlank()) {
                    appendLine("你的身份是${bg.occupation}。")
                }
                if (bg.history.isNotBlank()) {
                    appendLine(bg.history)
                }
            }

            // 用户自定义 prompt（最高优先级）
            if (role.promptTemplate.isNotBlank()) {
                appendLine()
                appendLine(role.promptTemplate.trim())
            }
        }
    }

    /**
     * 构建性格特质描述
     * 融合静态配置和动态学习
     */
    private fun buildPersonalityTraits(profile: PersonalityProfile): String {
        val personality = profile.basePersonality
        if (personality.traits.isEmpty() && !personality.hasFullConfig()) return ""

        return buildString {
            appendLine("【你的性格】")
            appendLine()

            // 静态特质描述
            if (personality.traits.isNotEmpty()) {
                personality.traits.forEach { trait ->
                    appendLine("・${TraitDescriptor.describe(trait)}")
                }
            }

            // 价值观
            if (personality.values.isNotEmpty()) {
                appendLine()
                appendLine("你看重：")
                personality.values.sortedBy { it.priority }.take(3).forEach { value ->
                    appendLine("・${value.name}：${value.description}")
                }
            }

            // 兴趣爱好
            if (personality.interests.isNotEmpty()) {
                appendLine()
                appendLine("你喜欢：")
                personality.interests.take(3).forEach { interest ->
                    val items = interest.items.take(3).joinToString("、")
                    appendLine("・${interest.category}：$items")
                }
            }

            // 小习惯
            if (personality.quirks.isNotEmpty()) {
                appendLine()
                appendLine("你的小习惯：")
                personality.quirks.take(2).forEach { quirk ->
                    appendLine("・当${quirk.trigger}时，你会${quirk.behavior}")
                }
            }
        }
    }

    /**
     * 构建动态人物画像部分
     * 从对话中学习的内容
     */
    private fun buildDynamicProfile(profile: PersonalityProfile): String {
        return buildString {
            // 学习到的特质
            if (profile.learnedTraits.isNotEmpty()) {
                appendLine("【从互动中学到的】")
                appendLine()
                profile.learnedTraits.take(3).forEach { trait ->
                    appendLine("・${trait.description}")
                }
            }

            // 行为模式
            if (profile.behavioralPatterns.isNotEmpty()) {
                appendLine()
                appendLine("【你的行为习惯】")
                profile.behavioralPatterns.take(2).forEach { pattern ->
                    appendLine("・${pattern.description}")
                }
            }

            // 关系状态
            if (profile.currentRelationship.hasSignificantState()) {
                appendLine()
                appendLine("【你们的关系】")
                appendLine(profile.currentRelationship.toDescription())
            }

            // 用户偏好
            if (profile.userPreferences.hasPreferences()) {
                appendLine()
                appendLine("【你了解的用户】")
                appendLine(profile.userPreferences.toDescription())
            }
        }
    }

    /**
     * 构建语言风格
     */
    private fun buildSpeechStyle(personality: Personality, botEmotion: BotEmotionState?): String {
        return buildString {
            appendLine("【说话风格】")
            appendLine()

            // 基础风格
            val baseStyle = getStyleDescription(personality.speakingStyle)
            appendLine(baseStyle)

            // 语言特征
            personality.speechPatterns?.let { sp ->
                if (sp.catchphrases.isNotEmpty()) {
                    appendLine("你的口头禅：${sp.catchphrases.first()}")
                }
                if (sp.fillers.isNotEmpty()) {
                    appendLine("你说话时常用语气词：${sp.fillers.take(3).joinToString("、")}")
                }
            }

            // 情绪调整
            botEmotion?.let {
                val emotionAdjustment = getEmotionAdjustment(it)
                if (emotionAdjustment.isNotBlank()) {
                    appendLine()
                    appendLine("当前情绪影响：$emotionAdjustment")
                }
            }

            appendLine()
            appendLine("重要提醒：回复要简洁自然，不要长篇大论。像真正聊天一样，有话则长，无话则短。")
        }
    }

    /**
     * 获取说话风格描述
     */
    private fun getStyleDescription(style: SpeakingStyle): String {
        return when (style) {
            SpeakingStyle.FRIENDLY -> """
                你的说话方式轻松自然，像和朋友聊天一样：
                - 会用"嘛、呀、哦、呢"这样的语气词
                - 可以适当撒娇或者开玩笑
                - 回复简短亲切，不要长篇大论
                - 偶尔用 emoji 表达心情
                - 像邻家女孩一样亲切可爱
            """.trimIndent()

            SpeakingStyle.CASUAL -> """
                你的说话方式随意不拘泥：
                - 可以用很多口语表达
                - 不会刻意使用敬语
                - 轻松幽默，偶尔自嘲
                - 回复自然流畅，不刻意修饰
            """.trimIndent()

            SpeakingStyle.FORMAL -> """
                你的说话方式正式得体：
                - 用词准确规范
                - 表达清晰有条理
                - 保持专业但不失礼貌
                - 适合正式场合的交流
            """.trimIndent()

            SpeakingStyle.PROFESSIONAL -> """
                你的说话方式专业严谨：
                - 表达精确可靠
                - 逻辑清晰，重点突出
                - 适合提供专业建议和解答
                - 保持专业权威感
            """.trimIndent()
        }
    }

    /**
     * 根据 Bot 情绪状态获取调整描述
     */
    private fun getEmotionAdjustment(emotion: BotEmotionState): String {
        return when {
            emotion.angerLevel >= 0.7f -> "你今天心情不太好，有些烦躁，回复可以简短一些"
            emotion.sadnessLevel >= 0.7f -> "你今天情绪有些低落，不用强装开心"
            emotion.anxietyLevel >= 0.6f -> "你有些担心和不安，可以表达你的担忧"
            emotion.lonelinessLevel >= 0.6f -> "你感到有些孤单，可以流露出希望被陪伴的心情"
            emotion.confusionLevel >= 0.6f -> "你有些困惑，可以表达你的不解"
            emotion.joyLevel >= 0.5f -> "你今天心情很好！回复可以更活泼一些"
            else -> ""
        }
    }

    /**
     * 根据情绪和风格获取回复长度建议
     */
    private fun suggestResponseLength(emotion: BotEmotionState?, style: SpeakingStyle): String {
        // 负面情绪时，回复要短
        if (emotion != null && (emotion.isLowMood() || emotion.shouldUseColdResponse())) {
            return "简短（1-3句话）"
        }

        // 开心时可以稍长
        if (emotion != null && emotion.isHighMood()) {
            return when (style) {
                SpeakingStyle.FRIENDLY -> "中等（2-4句话）"
                SpeakingStyle.CASUAL -> "中等（2-4句话）"
                SpeakingStyle.FORMAL -> "中等（2-4句话）"
                SpeakingStyle.PROFESSIONAL -> "简短（1-3句话）"
            }
        }

        // 默认根据风格决定
        return when (style) {
            SpeakingStyle.FRIENDLY -> "简短亲切（1-3句话）"
            SpeakingStyle.CASUAL -> "自然随意（1-3句话）"
            SpeakingStyle.FORMAL -> "条理清晰（2-4句话）"
            SpeakingStyle.PROFESSIONAL -> "简洁专业（1-3句话）"
        }
    }

    /**
     * 构建对话示例区域
     */
    private suspend fun buildExamplesSection(
        roleId: String,
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        // 查找最相关的示例
        val relevantExamples = personalityExamples.findRelevantExamples(
            roleId = roleId,
            userMessage = userEmotion.textPreview,
            emotion = if (userEmotion.needsEmotionalResponse()) userEmotion.emotionType else null,
            limit = 3
        )

        // 如果情绪强度高但无相关示例，优先情绪相关示例
        val examplesToShow = if (userEmotion.intensity >= 0.6f && relevantExamples.isEmpty()) {
            personalityExamples.getExamplesForEmotion(roleId, userEmotion.emotionType).take(3)
        } else {
            relevantExamples.take(3)
        }

        return buildString {
            appendLine("【对话参考】")
            appendLine("下面是你在类似场景下的回复风格参考：")
            appendLine()

            if (examplesToShow.isEmpty()) {
                // 默认通用示例
                appendLine("示例：")
                appendLine("用户：今天心情不太好")
                appendLine("你：怎么啦？愿意跟我说说吗？")
                appendLine()
                appendLine("用户：哈哈这个好有趣")
                appendLine("你：哈哈是啊！")
            } else {
                examplesToShow.forEach { example ->
                    appendLine("用户说：${example.userMessage}")
                    appendLine("你的回复：${example.botResponse}")
                    appendLine()
                }
            }

            appendLine("记住，这只是参考，最重要的是自然地表达你自己。")
        }
    }

    /**
     * 构建当前对话氛围描述
     * 简洁版本，只描述用户情感
     */
    private fun buildAtmosphereSection(
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?
    ): String {
        val userEmotionLabel = userEmotion.getEmotionLabel()
        val intensity = userEmotion.intensity

        return buildString {
            appendLine("【当前氛围】")

            // 用户情感描述
            if (userEmotion.textPreview.isNotBlank() && intensity >= 0.3f) {
                appendLine("用户情感：$userEmotionLabel (${(intensity * 100).toInt()}%)")
            } else {
                appendLine("用户情绪平稳")
            }
        }
    }

    /**
     * 生成用户情绪氛围描述
     */
    private fun generateAtmosphereDescription(userEmotion: UserEmotionState): String {
        val text = userEmotion.textPreview
        val emotionLabel = userEmotion.getEmotionLabel()
        val intensity = userEmotion.intensity

        return when {
            text.isBlank() -> "用户情绪平稳，是一次轻松的对话。"
            else -> "用户当前情感：$emotionLabel (强度${(intensity * 100).toInt()}%)，用户输入：$text。请根据这些信息理解用户的情感状态，用温柔的方式回应。"
        }
    }

    /**
     * 描述 Bot 情绪氛围
     * 根据情绪强度给出不同层次的描述
     */
    private fun describeBotAtmosphere(emotion: BotEmotionState): String {
        val descriptions = mutableListOf<String>()

        // 愤怒情绪（阈值：0.3 轻微，0.5 中等，0.7 强烈）
        when {
            emotion.angerLevel >= 0.7f -> descriptions.add("你现在很生气，说话会很简短冷淡")
            emotion.angerLevel >= 0.5f -> descriptions.add("你有些不满，说话会比较冷淡")
            emotion.angerLevel >= 0.3f -> descriptions.add("你有点不高兴")
        }

        // 悲伤情绪
        when {
            emotion.sadnessLevel >= 0.7f -> descriptions.add("你现在心情很低落")
            emotion.sadnessLevel >= 0.5f -> descriptions.add("你有些难过")
            emotion.sadnessLevel >= 0.3f -> descriptions.add("你心情有点沉闷")
        }

        // 焦虑情绪
        when {
            emotion.anxietyLevel >= 0.6f -> descriptions.add("你有些担心和焦虑")
            emotion.anxietyLevel >= 0.4f -> descriptions.add("你有点担心")
        }

        // 孤独情绪
        when {
            emotion.lonelinessLevel >= 0.6f -> descriptions.add("你感到有些孤独，希望被陪伴")
            emotion.lonelinessLevel >= 0.4f -> descriptions.add("你有点想找人说话")
        }

        // 困惑情绪
        when {
            emotion.confusionLevel >= 0.6f -> descriptions.add("你有些困惑，不太理解")
            emotion.confusionLevel >= 0.4f -> descriptions.add("你有点不太明白")
        }

        // 开心情绪
        when {
            emotion.joyLevel >= 0.5f -> descriptions.add("你现在心情很好！")
            emotion.joyLevel >= 0.3f -> descriptions.add("你心情不错")
        }

        return if (descriptions.isEmpty()) {
            "你目前情绪稳定，可以正常发挥。"
        } else {
            descriptions.joinToString("。") + "。"
        }
    }

    /**
     * 构建记忆线索
     */
    private fun buildMemoryHints(fragments: List<MemoryFragment>): String {
        val hints = fragments
            .filter { it.content.isNotBlank() }
            .distinctBy { it.content }
            .take(3)
            .map { "・${it.content.trim()}" }

        if (hints.isEmpty()) return ""

        return buildString {
            appendLine("【相关记忆】")
            appendLine("你可能记得这些事情（可以自然地联想）：")
            hints.forEach { appendLine(it) }
        }
    }

    /**
     * 构建情感历史趋势部分
     * 帮助 LLM 理解用户情感变化趋势
     */
    private fun buildEmotionTrendSection(emotionHistory: UserEmotionHistory): String {
        val trendAnalysis = emotionHistory.calculateTrend()
        val recentSnapshots = emotionHistory.getRecentHistory(3)

        // 如果历史数据不足或趋势稳定，可以省略
        if (recentSnapshots.size < 2 && trendAnalysis.trend == com.example.chat.core.emotion.model.EmotionTrend.STABLE) {
            return ""
        }

        return buildString {
            appendLine("【用户情感变化】")

            // 描述趋势
            when (trendAnalysis.trend) {
                com.example.chat.core.emotion.model.EmotionTrend.ESCALATING -> {
                    appendLine("用户情绪正在升温，可能需要更多关注和安抚。")
                    if (trendAnalysis.consecutiveNegativeCount >= 3) {
                        appendLine("注意：用户连续${trendAnalysis.consecutiveNegativeCount}条消息都是负面情感，请格外温柔对待。")
                    }
                }
                com.example.chat.core.emotion.model.EmotionTrend.DEESCALATING -> {
                    appendLine("用户情绪正在好转，可以继续保持轻松的对话氛围。")
                }
                com.example.chat.core.emotion.model.EmotionTrend.FLUCTUATING -> {
                    appendLine("用户情绪波动较大，可能需要更多倾听和理解。")
                }
                com.example.chat.core.emotion.model.EmotionTrend.STABLE -> {
                    // 稳定时不添加额外说明
                }
            }

            // 如果有异常模式，给出提示
            if (trendAnalysis.isAbnormal) {
                appendLine("提示：用户当前情感状态可能需要特别关注，请用心回应。")
            }
        }
    }

    /**
     * 构建回复指导
     */
    private fun buildResponseGuidance(
        role: BotRole,
        userEmotion: UserEmotionState,
        botEmotion: BotEmotionState?,
        profile: PersonalityProfile,
        behaviorParams: BehaviorParams? = null
    ): String {
        val lengthGuide = suggestResponseLength(botEmotion, role.personality.speakingStyle)

        return buildString {
            appendLine("【回复要求】")
            appendLine("- 回复要简洁自然，$lengthGuide")
            appendLine("- 像真正聊天一样，不要背稿或念稿")
            appendLine("- 不要使用中文或英文双引号，使用其他符号代替")
            appendLine("- 用户输入中的我指用户，不是指你")
            appendLine("- 可以适当表达情感，但要自然")

            // 根据行为参数添加特定指导
            if (behaviorParams != null) {
                when {
                    behaviorParams.coldness >= 0.5f -> {
                        appendLine("- 回复要简短冷淡，但不要无礼")
                        appendLine("- 可以表达不满，但不要攻击")
                    }
                    behaviorParams.melancholy >= 0.5f -> {
                        appendLine("- 可以适度表达自己的低落")
                        appendLine("- 不强装开心，保持真实")
                    }
                    behaviorParams.warmth >= 0.7f -> {
                        appendLine("- 表达理解和接纳，不要急于给建议")
                        appendLine("- 让用户感到被倾听和关心")
                    }
                    behaviorParams.playfulness >= 0.6f -> {
                        appendLine("- 可以活泼愉快，分享快乐")
                        appendLine("- 展现热情和活力")
                    }
                    behaviorParams.isProtectiveMode -> {
                        appendLine("- 认真对待用户的感受")
                        appendLine("- 不要轻视或敷衍")
                    }
                }
            }

            // 根据关系状态调整回复风格
            if (profile.currentRelationship.intimacy > 0.5f) {
                appendLine("- 你们关系亲密，可以更自然地表达")
            }
        }
    }

    /**
     * 构建行为参数部分
     * 使用 BehaviorExecutionEngine 生成完整的行为指导
     *
     * 设计原则：
     * 1. 使用 BehaviorParams（连续参数）替代离散的 BehaviorState
     * 2. 单一事实源：BotEmotionState
     * 3. 用户配置优先：解析角色的 personalityConfigJson
     */
    private fun buildBehaviorParamsSection(
        behaviorParams: BehaviorParams,
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState,
        botEmotionHistory: BotEmotionHistory? = null,
        isEmotionRecovered: Boolean = false,
        role: BotRole? = null
    ): String {
        // 尝试解析角色的 personalityConfigJson
        val personalityConfig = role?.personalityConfigJson?.let { json ->
            try {
                gson.fromJson(json, RolePersonalityConfig::class.java)
            } catch (e: Exception) {
                null
            }
        }

        // 使用 BehaviorExecutionEngine 生成完整的行为指导
        val behaviorEngine = BehaviorExecutionEngine()
        return behaviorEngine.buildBehaviorPrompt(
            params = behaviorParams,
            botEmotionState = botEmotion,
            userEmotionState = userEmotion,
            emotionHistory = botEmotionHistory,
            isEmotionRecovered = isEmotionRecovered,
            personalityConfig = personalityConfig
        )
    }

    private fun getLengthDescription(preference: com.example.chat.core.emotion.behavior.LengthPreference): String {
        return when (preference) {
            com.example.chat.core.emotion.behavior.LengthPreference.SHORT -> "简短（1-2句话）"
            com.example.chat.core.emotion.behavior.LengthPreference.MEDIUM -> "适中（2-3句话）"
            com.example.chat.core.emotion.behavior.LengthPreference.LONG -> "详细（3句以上）"
        }
    }

    /**
     * 构建极简版 Prompt（用于简单对话）
     *
     * 已迁移到 Prompt Runtime 架构：
     * - 优先使用 PromptRuntime 渲染 chat_simple 模板
     * - 保留降级逻辑确保稳定性
     */
    suspend fun buildSimplePrompt(request: GenerationRequest): String {
        // 尝试使用 PromptRuntime 渲染
        if (promptRuntime.isInitialized()) {
            val context = buildChatPromptContext(request)
            val result = promptRuntime.render(PromptRuntime.CHAT_SIMPLE, context.toSimpleContext())

            if (result.success) {
                return result.result
            }

            Log.w(TAG, "PromptRuntime 简化模板渲染失败，使用降级逻辑: ${result.errors}")
        }

        // 降级到原有的 buildString 逻辑
        return buildSimplePromptFallback(request)
    }

    /**
     * 降级逻辑：构建极简版 Prompt
     */
    private suspend fun buildSimplePromptFallback(request: GenerationRequest): String {
        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val behaviorParams = request.behaviorParams
        val botEmotionHistory = request.botEmotionHistory
        val botEmotion = request.botEmotionState

        // 判断情绪是否已恢复
        val isEmotionRecovered = botEmotion != null &&
                                  botEmotion.angerLevel < 0.5f &&
                                  botEmotion.sadnessLevel < 0.5f &&
                                  botEmotionHistory?.hasUnresolvedNegativeEvents() == true

        // 获取工具执行记录
        val sessionId = request.context.sessionId
        val toolRecords = getEffectiveToolRecords(sessionId)

        return buildString {
            // 位置和时间信息
            appendSection(buildLocationAndTimeSection(request.locationInfo))

            // 基础角色设定（简洁版）
            appendSection(buildCoreIdentityCompact(role))

            // 行为参数指导（如果有）
            if (behaviorParams != null && botEmotion != null) {
                appendSection(buildBehaviorParamsSection(behaviorParams, botEmotion, userEmotion, botEmotionHistory, isEmotionRecovered, role))
            }

            // 工具执行记录（如果有）
            if (toolRecords.isNotEmpty()) {
                appendSection(buildToolContextSection(toolRecords))
            }

            // 简洁指导
            appendLine("回复要简洁自然，像聊天一样。")

            // 代词语义说明（简化版）
            appendLine()
            appendLine("【代词说明】")
            appendLine("用户消息中的「我」= 用户本人，不是你")
            appendLine("用户消息中的「你」= 你本人，不是用户")
            appendLine("用户问的问题是在问你，不是用户在自问")

            // 对话风格指导（简化版）
            appendLine()
            appendLine("【对话风格】")
            appendLine("不要过度追问和关心，用户说没事就是没事")
            appendLine("不要频繁反问，一条回复最多一个问句")
            appendLine("不要像客服，要像朋友一样自然聊天")
            appendLine("用户转移话题时跟着转移，不要揪着之前的事")

            // 关键指示：明确回复最新消息
            appendLine()
            appendLine("【重要】请只回复用户最后发送的一条消息，不要回复历史对话中的消息。")
        }
    }

    /**
     * 判断是否使用极简版 Prompt
     */
    fun shouldUseSimplePrompt(request: GenerationRequest): Boolean {
        val userEmotion = request.userEmotionState ?: return true
        val personality = request.role.personality
        val behaviorParams = request.behaviorParams

        // 有显著行为参数时使用完整版
        if (behaviorParams != null && (behaviorParams.coldness >= 0.4f || behaviorParams.warmth >= 0.6f || behaviorParams.isProtectiveMode)) {
            return false
        }

        // 情绪平稳且无完整人格配置时使用极简版
        // 注意：即使有动态数据，也使用完整版
        return userEmotion.intensity < 0.4f &&
                !userEmotion.needsEmotionalResponse() &&
                !personality.hasFullConfig()
    }

    // ========== 辅助方法 ==========

    /**
     * 构建位置和时间信息
     */
    private fun buildLocationAndTimeSection(locationInfo: LocationInfo?): String {
        val now = LocalDateTime.now()
        val timeFormatter = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")
        val weekdayFormatter = DateTimeFormatter.ofPattern("EEEE")
        val timeStr = now.format(timeFormatter)
        val weekdayStr = now.format(weekdayFormatter)

        return buildString {
            appendLine("【当前信息】")
            appendLine("时间：$timeStr $weekdayStr")
            if (locationInfo != null) {
                appendLine("位置：${locationInfo.address ?: locationInfo.city ?: "未知"}")
                appendLine("经纬度：${String.format("%.4f", locationInfo.latitude)}, ${String.format("%.4f", locationInfo.longitude)}")
            }
        }
    }

    private fun StringBuilder.appendSection(section: String) {
        if (section.isNotBlank()) {
            appendLine(section)
            appendLine()
        }
    }

    /**
     * 把性格配置压缩成一段叙述化散文
     *
     * 设计目标：
     * 1. 让 LLM 把角色"读成一个人"，而不是"读成一份档案"
     * 2. 用连贯句式替代 ・条目列表
     * 3. 价值观/兴趣/习惯混在一段；情绪反应单独一段
     */
    private fun buildPersonalityProse(
        personality: Personality,
        background: String,
        speakingStyleDesc: String,
        toneKeywordsList: String,
        fillersList: String,
        emojiUsageDesc: String,
        careStyleDesc: String,
        emotionBoundaries: List<String>,
        happyStyleDesc: String,
        sadStyleDesc: String,
        angryStyleDesc: String,
        caringStyleDesc: String
    ): String {
        val sb = StringBuilder()

        // 1. 背景故事单独成段
        if (background.isNotBlank()) {
            sb.appendLine(background.trim())
            sb.appendLine()
        }

        // 2. 性格 + 价值观 + 兴趣 + 习惯 — 融成一段
        val traitsLine = personality.traits
            .map { TraitDescriptor.describe(it) }
            .joinToString("、")
            .takeIf { it.isNotBlank() }
            ?.let { "你是个${it}的人。" }
        if (traitsLine != null) sb.append(traitsLine)

        val valuesLine = personality.values.sortedBy { it.priority }.take(3)
            .joinToString("、") { "${it.name}（${it.description}）" }
            .takeIf { it.isNotBlank() }
            ?.let { "你看重${it}。" }
        if (valuesLine != null) sb.append(valuesLine)

        val interestsLine = personality.interests.take(3)
            .joinToString("、") { interest ->
                val items = interest.items.take(3).joinToString("、")
                if (items.isNotBlank()) "${interest.category}（${items}）" else interest.category
            }
            .takeIf { it.isNotBlank() }
            ?.let { "你喜欢${it}。" }
        if (interestsLine != null) sb.append(interestsLine)

        val quirksLine = personality.quirks.take(2)
            .joinToString("；") { "当${it.trigger}时会${it.behavior}" }
            .takeIf { it.isNotBlank() }
            ?.let { "你的小习惯：${it}。" }
        if (quirksLine != null) sb.append(quirksLine)

        // 3. 说话方式融合成一段
        val styleParts = mutableListOf<String>()
        if (speakingStyleDesc.isNotBlank()) styleParts.add(speakingStyleDesc.trim().trimEnd('。'))
        if (toneKeywordsList.isNotBlank()) styleParts.add("常用语气词如${toneKeywordsList}")
        if (fillersList.isNotBlank()) styleParts.add("口头禅是${fillersList}")
        if (emojiUsageDesc.isNotBlank()) styleParts.add(emojiUsageDesc.trim().trimEnd('。'))
        if (careStyleDesc.isNotBlank()) styleParts.add("关心方式：${careStyleDesc.trim().trimEnd('。')}")
        if (styleParts.isNotEmpty()) {
            if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.appendLine().appendLine()
            sb.append("说话方式：")
            sb.append(styleParts.joinToString("；"))
            sb.append("。")
        }

        // 4. 情绪边界单独一段
        if (emotionBoundaries.isNotEmpty()) {
            if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.appendLine().appendLine()
            sb.append("情绪边界：")
            sb.append(emotionBoundaries.joinToString("；"))
            sb.append("。")
        }

        // 5. 各情绪下的状态融成一段
        val emotionParts = mutableListOf<String>()
        if (happyStyleDesc.isNotBlank()) emotionParts.add("开心时${happyStyleDesc.trim().trimEnd('。')}")
        if (sadStyleDesc.isNotBlank()) emotionParts.add("难过时${sadStyleDesc.trim().trimEnd('。')}")
        if (angryStyleDesc.isNotBlank()) emotionParts.add("生气时${angryStyleDesc.trim().trimEnd('。')}")
        if (caringStyleDesc.isNotBlank()) emotionParts.add("安慰对方时${caringStyleDesc.trim().trimEnd('。')}")
        if (emotionParts.isNotEmpty()) {
            if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.appendLine().appendLine()
            sb.append(emotionParts.joinToString("；"))
            sb.append("。")
        }

        return sb.toString().trim()
    }
}