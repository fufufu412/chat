package com.example.chat.core.personality

import android.util.Log
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.memory.model.SourceType
import com.example.chat.core.personality.model.*
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 人物画像构建器
 *
 * 从多个数据源构建动态人物画像：
 * 1. 静态配置 - 用户设定的基础人格
 * 2. 记忆系统 - 与用户的互动经历
 * 3. 行为分析 - 从对话中提取的行为模式
 */
@Singleton
class PersonalityProfileBuilder @Inject constructor(
    private val contextManager: ContextManager,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        private const val TAG = "PersonalityProfileBuilder"
        private const val MIN_MESSAGES_FOR_ANALYSIS = 10
        private const val RELATIONSHIP_UPDATE_THRESHOLD = 5
    }

    // 缓存：roleId_sessionId -> PersonalityProfile
    private val profileCache = mutableMapOf<String, PersonalityProfile>()

    /**
     * 构建完整的人物画像
     *
     * @param basePersonality 基础人格配置
     * @param roleId 角色ID
     * @param sessionId 会话ID
     * @param recentMessages 最近的对话消息
     */
    suspend fun buildProfile(
        basePersonality: Personality,
        roleId: String,
        sessionId: String,
        recentMessages: List<Message> = emptyList()
    ): PersonalityProfile {
        val cacheKey = "${roleId}_$sessionId"

        // 检查缓存
        profileCache[cacheKey]?.let { return it }

        // 获取记忆碎片
        val memoryFragments = getPersonalityRelatedMemories(sessionId, roleId)

        // 从记忆中提取学习到的特质
        val learnedTraits = extractLearnedTraits(memoryFragments, recentMessages)

        // 分析行为模式
        val behavioralPatterns = analyzeBehavioralPatterns(recentMessages)

        // 计算关系状态
        val relationshipState = calculateRelationshipState(recentMessages, memoryFragments)

        // 提取用户偏好
        val userPreferences = extractUserPreferences(memoryFragments, recentMessages)

        // 生成互动摘要
        val recentInteractions = summarizeRecentInteractions(recentMessages)

        val profile = PersonalityProfile(
            basePersonality = basePersonality,
            learnedTraits = learnedTraits,
            behavioralPatterns = behavioralPatterns,
            currentRelationship = relationshipState,
            recentInteractions = recentInteractions,
            userPreferences = userPreferences
        )

        // 缓存结果
        profileCache[cacheKey] = profile

        return profile
    }

    /**
     * 获取与人物相关的记忆
     */
    private suspend fun getPersonalityRelatedMemories(sessionId: String, roleId: String): List<MemoryFragment> {
        return try {
            val context = contextManager.getEnhancedContext(sessionId)
            context.memoryFragments.filter {
                // 过滤出与人物相关的记忆
                it.metadata.containsKey("sender") ||
                it.metadata.containsKey("emotion") ||
                it.metadata.containsKey("relationship")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get personality memories: ${e.message}")
            emptyList()
        }
    }

    /**
     * 从记忆和对话中提取学习到的特质
     */
    private fun extractLearnedTraits(
        memories: List<MemoryFragment>,
        messages: List<Message>
    ): List<LearnedTrait> {
        val traits = mutableListOf<LearnedTrait>()

        // 分析 Bot 的回复模式
        val botMessages = messages.filter { it.sender == Sender.BOT }
        if (botMessages.size < MIN_MESSAGES_FOR_ANALYSIS) {
            return traits
        }

        // 检测情感表达模式
        val emotionPatterns = detectEmotionPatterns(botMessages)
        emotionPatterns.forEach { (emotion, frequency) ->
            if (frequency > 0.3f) {
                traits.add(LearnedTrait(
                    trait = "情感表达",
                    description = "你经常表达${getEmotionDescription(emotion)}的情绪",
                    evidence = "从${botMessages.size}条回复中分析得出",
                    confidence = frequency,
                    learnedAt = System.currentTimeMillis()
                ))
            }
        }

        // 检测回复风格模式
        val stylePatterns = detectStylePatterns(botMessages)
        stylePatterns.forEach { (style, frequency) ->
            if (frequency > 0.4f) {
                traits.add(LearnedTrait(
                    trait = "沟通风格",
                    description = "你的回复风格偏向${style}",
                    evidence = "从对话模式中学习",
                    confidence = frequency,
                    learnedAt = System.currentTimeMillis()
                ))
            }
        }

        return traits.take(5)
    }

    /**
     * 检测情感表达模式
     */
    private fun detectEmotionPatterns(messages: List<Message>): Map<EmotionType, Float> {
        val emotionCounts = mutableMapOf<EmotionType, Int>()
        var totalAnalyzed = 0

        messages.forEach { message ->
            val content = message.content.lowercase()

            // 简单的情感关键词检测
            val detectedEmotion = detectEmotionFromText(content)
            if (detectedEmotion != null) {
                emotionCounts[detectedEmotion] = (emotionCounts[detectedEmotion] ?: 0) + 1
                totalAnalyzed++
            }
        }

        return if (totalAnalyzed > 0) {
            emotionCounts.mapValues { it.value.toFloat() / totalAnalyzed }
        } else {
            emptyMap()
        }
    }

    /**
     * 从文本检测情感
     */
    private fun detectEmotionFromText(text: String): EmotionType? {
        return when {
            text.contains("开心") || text.contains("高兴") || text.contains("哈哈") -> EmotionType.JOY
            text.contains("难过") || text.contains("伤心") || text.contains("抱抱") -> EmotionType.SADNESS
            text.contains("担心") || text.contains("焦虑") -> EmotionType.ANXIETY
            text.contains("生气") || text.contains("烦") -> EmotionType.ANGER
            text.contains("好奇") || text.contains("想知道") -> EmotionType.CURIOSITY
            text.contains("理解") || text.contains("共情") -> EmotionType.AFFECTION
            else -> null
        }
    }

    /**
     * 检测回复风格模式
     */
    private fun detectStylePatterns(messages: List<Message>): Map<String, Float> {
        val styleCounts = mutableMapOf<String, Int>()
        val total = messages.size.toFloat()

        messages.forEach { message ->
            val content = message.content

            // 检测风格特征
            if (content.contains("～") || content.contains("♪") || content.contains("呀") || content.contains("嘛")) {
                styleCounts["活泼可爱"] = (styleCounts["活泼可爱"] ?: 0) + 1
            }
            if (content.length < 20) {
                styleCounts["简洁"] = (styleCounts["简洁"] ?: 0) + 1
            }
            if (content.contains("？") && content.count { it == '？' } >= 2) {
                styleCounts["引导式"] = (styleCounts["引导式"] ?: 0) + 1
            }
            if (content.contains("。") && content.count { it == '。' } >= 3) {
                styleCounts["详细"] = (styleCounts["详细"] ?: 0) + 1
            }
        }

        return styleCounts.mapValues { it.value.toFloat() / total }
    }

    /**
     * 分析行为模式
     */
    private fun analyzeBehavioralPatterns(messages: List<Message>): List<BehavioralPattern> {
        val patterns = mutableListOf<BehavioralPattern>()
        val botMessages = messages.filter { it.sender == Sender.BOT }

        if (botMessages.size < 5) return patterns

        // 检测用户悲伤时的回应模式
        val userSadMessages = messages.filter {
            it.sender == Sender.USER &&
            (it.content.contains("难过") || it.content.contains("伤心") || it.content.contains("不开心"))
        }

        if (userSadMessages.isNotEmpty()) {
            val responsesAfterSad = userSadMessages.mapNotNull { userMsg ->
                val idx = messages.indexOf(userMsg)
                if (idx < messages.size - 1) messages[idx + 1].content else null
            }

            // 检测是否经常使用安慰性语言
            val comfortCount = responsesAfterSad.count { response ->
                response.contains("抱抱") || response.contains("陪着你") || response.contains("理解")
            }

            if (comfortCount > responsesAfterSad.size * 0.5f) {
                patterns.add(BehavioralPattern(
                    trigger = "用户难过时",
                    behavior = "给予安慰和陪伴",
                    frequency = comfortCount,
                    lastOccurred = System.currentTimeMillis()
                ))
            }
        }

        // 检测用户开心时的回应模式
        val userHappyMessages = messages.filter {
            it.sender == Sender.USER &&
            (it.content.contains("开心") || it.content.contains("高兴") || it.content.contains("哈哈"))
        }

        if (userHappyMessages.isNotEmpty()) {
            patterns.add(BehavioralPattern(
                trigger = "用户开心时",
                behavior = "一起分享快乐",
                frequency = userHappyMessages.size,
                lastOccurred = System.currentTimeMillis()
            ))
        }

        return patterns.take(3)
    }

    /**
     * 计算关系状态
     */
    private fun calculateRelationshipState(
        messages: List<Message>,
        memories: List<MemoryFragment>
    ): RelationshipState {
        val userMessages = messages.filter { it.sender == Sender.USER }

        // 计算互动次数
        val interactionCount = userMessages.size

        // 计算亲密度（基于对话深度）
        val intimacy = calculateIntimacy(messages)

        // 计算信任度（基于用户分享的内容）
        val trust = calculateTrust(messages, memories)

        // 确定关系阶段
        val stage = when {
            interactionCount < 5 -> RelationshipStage.STRANGER
            interactionCount < 20 && intimacy < 0.3f -> RelationshipStage.ACQUAINTANCE
            intimacy < 0.5f -> RelationshipStage.FRIEND
            intimacy < 0.7f -> RelationshipStage.CLOSE_FRIEND
            else -> RelationshipStage.CONFIDANT
        }

        // 生成关系备注
        val notes = generateRelationshipNotes(messages, intimacy, trust)

        return RelationshipState(
            intimacy = intimacy,
            trust = trust,
            interactionCount = interactionCount,
            firstMetAt = messages.firstOrNull()?.timestamp,
            lastInteractionAt = messages.lastOrNull()?.timestamp,
            relationshipStage = stage,
            notes = notes
        )
    }

    /**
     * 计算亲密度
     */
    private fun calculateIntimacy(messages: List<Message>): Float {
        val userMessages = messages.filter { it.sender == Sender.USER }
        if (userMessages.isEmpty()) return 0f

        var intimacyScore = 0f

        userMessages.forEach { msg ->
            val content = msg.content.lowercase()

            // 深度话题
            if (content.contains("觉得") || content.contains("认为") || content.contains("感受")) {
                intimacyScore += 0.05f
            }

            // 情感表达
            if (content.contains("难过") || content.contains("开心") || content.contains("担心")) {
                intimacyScore += 0.03f
            }

            // 信任表达
            if (content.contains("谢谢") || content.contains("你真好") || content.contains("理解")) {
                intimacyScore += 0.04f
            }

            // 私人话题
            if (content.contains("家里") || content.contains("朋友") || content.contains("工作")) {
                intimacyScore += 0.02f
            }
        }

        return intimacyScore.coerceIn(0f, 1f)
    }

    /**
     * 计算信任度
     */
    private fun calculateTrust(messages: List<Message>, memories: List<MemoryFragment>): Float {
        val userMessages = messages.filter { it.sender == Sender.USER }
        if (userMessages.isEmpty()) return 0f

        var trustScore = 0f

        // 用户分享个人信息表示信任
        userMessages.forEach { msg ->
            val content = msg.content.lowercase()

            if (content.contains("秘密") || content.contains("没跟别人说过")) {
                trustScore += 0.1f
            }
            if (content.contains("相信你") || content.contains("信任")) {
                trustScore += 0.15f
            }
            if (content.contains("求助") || content.contains("帮帮我")) {
                trustScore += 0.05f
            }
        }

        // 记忆数量也反映信任
        trustScore += memories.size * 0.01f

        return trustScore.coerceIn(0f, 1f)
    }

    /**
     * 生成关系备注
     */
    private fun generateRelationshipNotes(
        messages: List<Message>,
        intimacy: Float,
        trust: Float
    ): List<String> {
        val notes = mutableListOf<String>()

        if (intimacy > 0.5f && trust > 0.5f) {
            notes.add("用户对你很信任，愿意分享内心想法。")
        } else if (intimacy > 0.3f) {
            notes.add("你们正在建立更深的联系。")
        }

        // 检测特殊关系事件
        val userMessages = messages.filter { it.sender == Sender.USER }
        userMessages.forEach { msg ->
            val content = msg.content.lowercase()
            if (content.contains("你是我的") || content.contains("最好的朋友")) {
                notes.add("用户把你当作重要的人。")
            }
        }

        return notes.take(2)
    }

    /**
     * 提取用户偏好
     */
    private fun extractUserPreferences(
        memories: List<MemoryFragment>,
        messages: List<Message>
    ): UserPreferences {
        val interests = mutableListOf<String>()
        val emotionalNeeds = mutableListOf<String>()
        val petNames = mutableListOf<String>()

        // 从记忆中提取兴趣
        memories.forEach { memory ->
            val content = memory.content.lowercase()

            // 检测兴趣
            when {
                content.contains("游戏") || content.contains("玩") -> interests.add("游戏")
                content.contains("音乐") || content.contains("歌") -> interests.add("音乐")
                content.contains("电影") || content.contains("剧") -> interests.add("影视")
                content.contains("书") || content.contains("阅读") -> interests.add("阅读")
                content.contains("运动") || content.contains("健身") -> interests.add("运动")
            }

            // 检测情感需求
            when {
                content.contains("孤独") || content.contains("一个人") -> emotionalNeeds.add("陪伴")
                content.contains("压力") || content.contains("焦虑") -> emotionalNeeds.add("支持")
                content.contains("开心") || content.contains("分享") -> emotionalNeeds.add("分享快乐")
            }
        }

        // 从消息中提取称呼
        messages.filter { it.sender == Sender.USER }.forEach { msg ->
            val content = msg.content
            // 检测用户如何称呼 Bot
            when {
                content.contains("亲爱的") -> petNames.add("亲爱的")
                content.contains("宝贝") -> petNames.add("宝贝")
                content.contains("小") && content.length < 10 -> {
                    // 提取昵称
                    val nickname = content.substringAfter("小").substringBefore(" ")
                    if (nickname.length <= 3) petNames.add("小$nickname")
                }
            }
        }

        return UserPreferences(
            interests = interests.distinct().take(5),
            emotionalNeeds = emotionalNeeds.distinct().take(3),
            petNames = petNames.distinct().take(2)
        )
    }

    /**
     * 生成最近互动摘要
     */
    private fun summarizeRecentInteractions(messages: List<Message>): List<InteractionSummary> {
        if (messages.size < 5) return emptyList()

        val summaries = mutableListOf<InteractionSummary>()
        val userMessages = messages.filter { it.sender == Sender.USER }

        // 按每 10 条消息生成一个摘要
        userMessages.chunked(10).forEachIndexed { index, chunk ->
            val topic = detectMainTopic(chunk)
            val emotion = detectMainEmotion(chunk)

            summaries.add(InteractionSummary(
                sessionId = chunk.first().sessionId,
                topic = topic,
                emotion = emotion,
                keyEvents = extractKeyEvents(chunk),
                timestamp = chunk.first().timestamp
            ))
        }

        return summaries.takeLast(3)
    }

    /**
     * 检测主要话题
     */
    private fun detectMainTopic(messages: List<Message>): String {
        val content = messages.joinToString(" ") { it.content.lowercase() }

        return when {
            content.contains("工作") || content.contains("上班") -> "工作"
            content.contains("学习") || content.contains("考试") -> "学习"
            content.contains("感情") || content.contains("恋爱") -> "感情"
            content.contains("家庭") || content.contains("家人") -> "家庭"
            content.contains("朋友") -> "社交"
            content.contains("游戏") || content.contains("玩") -> "娱乐"
            else -> "日常"
        }
    }

    /**
     * 检测主要情感
     */
    private fun detectMainEmotion(messages: List<Message>): String {
        val content = messages.joinToString(" ") { it.content.lowercase() }

        return when {
            content.contains("开心") || content.contains("高兴") -> "愉快"
            content.contains("难过") || content.contains("伤心") -> "低落"
            content.contains("焦虑") || content.contains("担心") -> "焦虑"
            content.contains("生气") || content.contains("烦") -> "烦躁"
            else -> "平静"
        }
    }

    /**
     * 提取关键事件
     */
    private fun extractKeyEvents(messages: List<Message>): List<String> {
        val events = mutableListOf<String>()

        messages.forEach { msg ->
            val content = msg.content.lowercase()

            when {
                content.contains("考试") -> events.add("提到考试")
                content.contains("面试") -> events.add("提到面试")
                content.contains("生日") -> events.add("提到生日")
                content.contains("旅行") -> events.add("提到旅行")
                content.contains("分手") -> events.add("提到感情变化")
            }
        }

        return events.distinct().take(3)
    }

    /**
     * 获取情感描述
     */
    private fun getEmotionDescription(emotion: EmotionType): String {
        return when (emotion) {
            EmotionType.JOY -> "积极乐观"
            EmotionType.SADNESS -> "温柔关怀"
            EmotionType.ANXIETY -> "担忧关心"
            EmotionType.AFFECTION -> "温暖亲切"
            EmotionType.CURIOSITY -> "好奇探索"
            else -> "丰富"
        }
    }

    /**
     * 清除缓存
     */
    fun clearCache() {
        profileCache.clear()
    }

    /**
     * 清除指定会话的缓存
     */
    fun clearCacheForSession(sessionId: String) {
        profileCache.keys.removeIf { it.endsWith("_$sessionId") }
    }
}
