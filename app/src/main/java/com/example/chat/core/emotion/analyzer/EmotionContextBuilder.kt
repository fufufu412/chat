package com.example.chat.core.emotion.analyzer

import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.CrisisAction
import com.example.chat.core.emotion.manager.CrisisDetectionResult
import com.example.chat.core.emotion.manager.EmpathyConversationManager
import com.example.chat.core.emotion.manager.EmpathyStage
import com.example.chat.core.emotion.manager.EmotionSnapshot
import com.example.chat.core.emotion.manager.EmotionTrendAnalysis
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.CauseType
import com.example.chat.core.emotion.model.EmotionCause
import com.example.chat.core.emotion.model.EmotionTrend
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.response.ResponseLength
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 结构化情感上下文构建器
 * 采用 JSON 格式明确传递给大模型双方的情绪状态及回复指导
 *
 * 核心设计理念：
 * 1. 共情 = 理解用户情绪 + 保持稳定自我 + 给予安慰支持
 * 2. Bot 情绪稳定，不被用户负面情绪传染
 * 3. 结构化格式让大模型清晰理解如何回复
 */
@Singleton
class EmotionContextBuilder @Inject constructor(
    private val empathyManager: EmpathyConversationManager,
    private val gson: Gson
) {

    // ========== 结构化情感上下文数据类 ==========

    /**
     * 情感上下文（JSON格式）
     */
    data class EmotionalContext(
        @SerializedName("bot_emotion")
        val botEmotion: BotEmotion,

        @SerializedName("user_emotion")
        val userEmotion: UserEmotion,

        @SerializedName("emotion_trend")
        val emotionTrend: EmotionTrendInfo,

        @SerializedName("response_guidance")
        val responseGuidance: ResponseGuidance,

        @SerializedName("empathy_mode")
        val empathyMode: EmpathyMode?,

        @SerializedName("crisis_alert")
        val crisisAlert: CrisisAlert?,

        @SerializedName("memory_hints")
        val memoryHints: List<String> = emptyList()
    )

    data class BotEmotion(
        @SerializedName("current_mood")
        val currentMood: String,  // HAPPY, NEUTRAL, ANGRY, SAD, ANXIOUS, LONELY, CONFUSED

        @SerializedName("mood_description")
        val moodDescription: String,

        @SerializedName("anger_level")
        val angerLevel: Float,  // 0.0-1.0

        @SerializedName("joy_level")
        val joyLevel: Float,

        @SerializedName("should_use_cold_response")
        val shouldUseColdResponse: Boolean,

        @SerializedName("cold_response_reason")
        val coldResponseReason: String? = null
    )

    data class UserEmotion(
        @SerializedName("dominant_emotion")
        val dominantEmotion: String,  // 中文情感名称

        @SerializedName("intensity")
        val intensity: Float,  // 0.0-1.0

        @SerializedName("intensity_description")
        val intensityDescription: String,  // 轻微/中等/强烈/非常强烈

        @SerializedName("emotion_vector")
        val emotionVector: Map<String, Float>,  // 所有检测到的情感及强度

        @SerializedName("trend")
        val trend: String,  // ESCALATING / STABLE / DEESCALATING / FLUCTUATING

        @SerializedName("cause")
        val cause: String?,

        @SerializedName("cause_type")
        val causeType: String?,

        @SerializedName("needs_emotional_response")
        val needsEmotionalResponse: Boolean,

        @SerializedName("recent_history")
        val recentHistory: List<EmotionRecord> = emptyList()
    )

    /**
     * 情感记录（用于展示最近几条情感）
     */
    data class EmotionRecord(
        @SerializedName("emotion")
        val emotion: String,  // 中文情感名称

        @SerializedName("intensity")
        val intensity: Float,

        @SerializedName("timestamp")
        val timestamp: Long,

        @SerializedName("is_current")
        val isCurrent: Boolean = false
    )

    /**
     * 情感趋势分析信息
     */
    data class EmotionTrendInfo(
        @SerializedName("trend")
        val trend: String,  // ESCALATING / STABLE / DEESCALATING / FLUCTUATING

        @SerializedName("description")
        val description: String,

        @SerializedName("consecutive_negative_count")
        val consecutiveNegativeCount: Int,

        @SerializedName("consecutive_same_emotion_count")
        val consecutiveSameEmotionCount: Int,

        @SerializedName("intensity_change")
        val intensityChange: Float,

        @SerializedName("is_abnormal")
        val isAbnormal: Boolean,

        @SerializedName("warning_message")
        val warningMessage: String? = null
    )

    data class ResponseGuidance(
        @SerializedName("primary_emotion_response")
        val primaryEmotionResponse: String,  // 针对主导情感的回复指导

        @SerializedName("tone")
        val tone: String,  // WARM / CALM / SYMPATHETIC / ENTHUSIASTIC / NEUTRAL / COLD

        @SerializedName("length")
        val length: String,  // SHORT / MEDIUM / LONG

        @SerializedName("key_points")
        val keyPoints: List<String>,  // 回复要点

        @SerializedName("things_to_avoid")
        val thingsToAvoid: List<String>,  // 应避免的内容

        @SerializedName("suggested_opening")
        val suggestedOpening: String?  // 建议的开场白
    )

    data class EmpathyMode(
        @SerializedName("is_active")
        val isActive: Boolean,

        @SerializedName("stage")
        val stage: String,  // VALIDATE / LISTEN / EMPATHIZE / EXPLORE / SUGGEST

        @SerializedName("stage_goal")
        val stageGoal: String,

        @SerializedName("guidance")
        val guidance: String
    )

    data class CrisisAlert(
        @SerializedName("has_crisis")
        val hasCrisis: Boolean,

        @SerializedName("severity")
        val severity: Int,  // 1-5

        @SerializedName("crisis_types")
        val crisisTypes: List<String>,

        @SerializedName("action")
        val action: String  // CONTINUE_NORMAL / ENHANCED_EMPATHY / URGENT_EMPATHY / IMMEDIATE_SUPPORT
    )

    /**
     * 构建情感化的 System Prompt
     * 使用结构化 JSON 格式，明确大模型如何根据双方情绪回复
     */
    fun buildEmotionalSystemPrompt(
        basePrompt: String,
        personalityContext: String,
        userEmotionState: UserEmotionState,
        memoryFragments: List<MemoryFragment>,
        botEmotionState: BotEmotionState? = null,
        emotionHistory: UserEmotionHistory? = null
    ): String {
        // 检测危机
        val crisisResult = CrisisDetectionResult.detect(userEmotionState.textPreview)

        // 检查是否进入共情模式
        val empathyActive = empathyManager.shouldEnterEmpathyMode(userEmotionState)
        val empathyStage = if (empathyActive) empathyManager.enterEmpathyMode() else null

        // 计算情感趋势（如果有历史记录）
        val trendAnalysis = emotionHistory?.calculateTrend()

        // 构建结构化上下文
        val emotionalContext = buildEmotionalContext(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionState,
            crisisResult = crisisResult,
            empathyActive = empathyActive,
            empathyStage = empathyStage,
            memoryFragments = memoryFragments,
            trendAnalysis = trendAnalysis,
            emotionHistory = emotionHistory
        )

        val jsonContext = gson.toJson(emotionalContext)

        // 组装最终的 prompt
        return buildString {
            // 1. 基础角色设定
            if (basePrompt.isNotBlank()) {
                appendLine(basePrompt.trim())
                appendLine()
            }

            // 2. 结构化情感上下文（JSON格式）
            appendLine("【情感上下文】")
            appendLine("请根据以下 JSON 格式的情感状态生成回复：")
            appendLine()
            appendLine("```json")
            appendLine(jsonContext)
            appendLine("```")
            appendLine()

            // 3. 以自然语言补充关键指导
            appendLine("【重要说明】")
            appendLine("- 你当前的共情立场是「安慰者」，不是「共情者」")
            appendLine("- 不要模仿用户的负面情绪，保持稳定温暖的态度")
            appendLine("- 根据上述情感上下文，用适当的语气和长度回复")
            appendLine("- 当用户难过时，你的目标是让用户感到被理解和安慰")
            appendLine()

            // 4. 性格设定
            if (personalityContext.isNotBlank()) {
                appendLine("【性格设定】")
                appendLine(personalityContext.trim())
            }

            appendLine()
            appendLine("【回复要求】")
            appendLine("- 回复应该自然、温暖、有同理心")
            appendLine("- 不要机械地重复情感标签，要真正理解和回应用户的感受")
            appendLine("- 避免说教或给建议，除非用户明确要求")
        }
    }

    /**
     * 构建包含行为参数的 System Prompt（新版）
     * 将行为参数的指导注入到 Prompt 中
     *
     * 架构简化：
     * - 使用 BehaviorParams（连续参数）替代离散的 BehaviorState
     * - 单一事实源：BotEmotionState
     */
    fun buildEmotionalSystemPromptWithBehavior(
        basePrompt: String,
        personalityContext: String,
        userEmotionState: UserEmotionState,
        memoryFragments: List<MemoryFragment>,
        botEmotionState: BotEmotionState? = null,
        emotionHistory: UserEmotionHistory? = null,
        behaviorParams: BehaviorParams? = null,
        botEmotionHistory: BotEmotionHistory? = null
    ): String {
        // 检测危机
        val crisisResult = CrisisDetectionResult.detect(userEmotionState.textPreview)

        // 检查是否进入共情模式
        val empathyActive = empathyManager.shouldEnterEmpathyMode(userEmotionState)
        val empathyStage = if (empathyActive) empathyManager.enterEmpathyMode() else null

        // 计算情感趋势（如果有历史记录）
        val trendAnalysis = emotionHistory?.calculateTrend()

        // 构建结构化上下文
        val emotionalContext = buildEmotionalContext(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionState,
            crisisResult = crisisResult,
            empathyActive = empathyActive,
            empathyStage = empathyStage,
            memoryFragments = memoryFragments,
            trendAnalysis = trendAnalysis,
            emotionHistory = emotionHistory
        )

        val jsonContext = gson.toJson(emotionalContext)

        // 判断情绪是否已恢复（愤怒和悲伤都降低到阈值以下，且有未解决的负面事件）
        val isEmotionRecovered = botEmotionState != null &&
                                  botEmotionState.angerLevel < 0.5f &&
                                  botEmotionState.sadnessLevel < 0.5f &&
                                  botEmotionHistory?.hasUnresolvedNegativeEvents() == true

        // 构建行为指导（如果有行为参数）
        val behaviorPrompt = if (behaviorParams != null && botEmotionState != null) {
            val behaviorEngine = BehaviorExecutionEngine()
            behaviorEngine.buildBehaviorPrompt(
                params = behaviorParams,
                botEmotionState = botEmotionState,
                userEmotionState = userEmotionState,
                emotionHistory = botEmotionHistory,
                isEmotionRecovered = isEmotionRecovered
            )
        } else ""

        // 组装最终的 prompt
        return buildString {
            // 1. 基础角色设定
            if (basePrompt.isNotBlank()) {
                appendLine(basePrompt.trim())
                appendLine()
            }

            // 2. 行为状态指导（优先级最高）
            if (behaviorPrompt.isNotBlank()) {
                appendLine(behaviorPrompt)
                appendLine()
            }

            // 3. 结构化情感上下文（JSON格式）
            appendLine("【情感上下文】")
            appendLine("请根据以下 JSON 格式的情感状态生成回复：")
            appendLine()
            appendLine("```json")
            appendLine(jsonContext)
            appendLine("```")
            appendLine()

            // 4. 以自然语言补充关键指导
            appendLine("【重要说明】")
            if (behaviorParams != null && (behaviorParams.coldness >= 0.5f || behaviorParams.melancholy >= 0.5f)) {
                // 表达性状态：允许表达自己的情绪
                appendLine("- 你可以适度表达自己的感受，但要自然、真实")
                appendLine("- 不要过度倾诉，保持适度的自我表达")
            } else {
                // 支持性状态：保持稳定
                appendLine("- 你当前的共情立场是「安慰者」，不是「共情者」")
                appendLine("- 不要模仿用户的负面情绪，保持稳定温暖的态度")
            }
            appendLine("- 根据上述情感上下文，用适当的语气和长度回复")
            appendLine("- 当用户难过时，你的目标是让用户感到被理解和安慰")
            appendLine()

            // 5. 性格设定
            if (personalityContext.isNotBlank()) {
                appendLine("【性格设定】")
                appendLine(personalityContext.trim())
            }

            appendLine()
            appendLine("【回复要求】")
            appendLine("- 回复应该自然、温暖、有同理心")
            appendLine("- 不要机械地重复情感标签，要真正理解和回应用户的感受")
            appendLine("- 避免说教或给建议，除非用户明确要求")
        }
    }

    /**
     * 构建结构化情感上下文
     */
    private fun buildEmotionalContext(
        userEmotionState: UserEmotionState,
        botEmotionState: BotEmotionState?,
        crisisResult: CrisisDetectionResult,
        empathyActive: Boolean,
        empathyStage: EmpathyStage?,
        memoryFragments: List<MemoryFragment>,
        trendAnalysis: EmotionTrendAnalysis? = null,
        emotionHistory: UserEmotionHistory? = null
    ): EmotionalContext {
        // Bot 情绪
        val bot = buildBotEmotion(botEmotionState)

        // 用户情绪
        val user = buildUserEmotion(userEmotionState, emotionHistory)

        // 回复指导（根据趋势调整）
        val guidance = buildResponseGuidance(userEmotionState, botEmotionState, trendAnalysis)

        // 情感趋势信息
        val trendInfo = buildEmotionTrendInfo(trendAnalysis)

        // 共情模式
        val empathy = if (empathyActive && empathyStage != null) {
            EmpathyMode(
                isActive = true,
                stage = empathyStage.name,
                stageGoal = getEmpathyStageGoal(empathyStage),
                guidance = empathyManager.getEmpathyPrompt(userEmotionState, empathyStage)
            )
        } else null

        // 危机警报
        val crisis = if (crisisResult.hasCrisis) {
            CrisisAlert(
                hasCrisis = true,
                severity = crisisResult.severity,
                crisisTypes = crisisResult.crisisTypes.map { it.chineseName },
                action = crisisResult.recommendedAction.name
            )
        } else {
            CrisisAlert(hasCrisis = false, severity = 0, crisisTypes = emptyList(), action = "CONTINUE_NORMAL")
        }

        // 记忆线索
        val memoryHints = memoryFragments
            .filter { it.content.isNotBlank() }
            .distinctBy { it.content }
            .take(5)
            .map { it.content.trim() }

        return EmotionalContext(
            botEmotion = bot,
            userEmotion = user,
            emotionTrend = trendInfo,
            responseGuidance = guidance,
            empathyMode = empathy,
            crisisAlert = crisis,
            memoryHints = memoryHints
        )
    }

    /**
     * 构建 Bot 情绪结构
     */
    private fun buildBotEmotion(botEmotionState: BotEmotionState?): BotEmotion {
        if (botEmotionState == null) {
            return BotEmotion(
                currentMood = "NEUTRAL",
                moodDescription = "情绪平稳",
                angerLevel = 0f,
                joyLevel = 0.5f,
                shouldUseColdResponse = false,
                coldResponseReason = null
            )
        }

        val shouldUseCold = botEmotionState.shouldUseColdResponse()
        val coldReason = when {
            botEmotionState.angerLevel >= 0.9f -> "用户对你非常不满或侮辱了你"
            botEmotionState.angerLevel >= 0.7f -> "用户批评了你"
            else -> null
        }

        return BotEmotion(
            currentMood = botEmotionState.mood.name,
            moodDescription = botEmotionState.getMoodDescription(),
            angerLevel = botEmotionState.angerLevel,
            joyLevel = botEmotionState.joyLevel,
            shouldUseColdResponse = shouldUseCold,
            coldResponseReason = coldReason
        )
    }

    /**
     * 构建用户情绪结构
     */
    private fun buildUserEmotion(userEmotionState: UserEmotionState, emotionHistory: UserEmotionHistory?): UserEmotion {
        val emotionVector: Map<String, Float> = userEmotionState.emotionVector.emotions.toList()
            .filter { (_, v) -> v >= 0.2f }
            .associate { (k, v) -> k.chineseName to v }

        // 获取最近的历史记录
        val recentHistory = emotionHistory?.getRecentHistory(5)?.mapIndexed { index, snapshot ->
            EmotionRecord(
                emotion = snapshot.emotionType.chineseName,
                intensity = snapshot.intensity,
                timestamp = snapshot.timestamp,
                isCurrent = index == emotionHistory.getRecentHistory(5).size - 1
            )
        } ?: emptyList()

        return UserEmotion(
            dominantEmotion = userEmotionState.emotionType.chineseName,
            intensity = userEmotionState.intensity,
            intensityDescription = userEmotionState.getIntensityDescription(),
            emotionVector = emotionVector,
            trend = userEmotionState.trend.name,
            cause = userEmotionState.cause?.cause,
            causeType = userEmotionState.cause?.causeType?.name,
            needsEmotionalResponse = userEmotionState.needsEmotionalResponse(),
            recentHistory = recentHistory
        )
    }

    /**
     * 构建情感趋势信息
     */
    private fun buildEmotionTrendInfo(trendAnalysis: EmotionTrendAnalysis?): EmotionTrendInfo {
        if (trendAnalysis == null) {
            return EmotionTrendInfo(
                trend = EmotionTrend.STABLE.name,
                description = "暂无历史数据",
                consecutiveNegativeCount = 0,
                consecutiveSameEmotionCount = 1,
                intensityChange = 0f,
                isAbnormal = false,
                warningMessage = null
            )
        }

        // 根据趋势添加警告消息
        val warningMessage = when {
            trendAnalysis.isAbnormal -> "⚠️ 用户情感状态异常，建议重点关注并给予更多支持"
            trendAnalysis.consecutiveNegativeCount >= 3 -> "⚠️ 用户连续${trendAnalysis.consecutiveNegativeCount}条消息表达负面情绪，请留意"
            trendAnalysis.trend == EmotionTrend.FLUCTUATING -> "⚠️ 用户情感波动较大，需要更多倾听和理解"
            else -> null
        }

        return EmotionTrendInfo(
            trend = trendAnalysis.trend.name,
            description = trendAnalysis.description,
            consecutiveNegativeCount = trendAnalysis.consecutiveNegativeCount,
            consecutiveSameEmotionCount = trendAnalysis.consecutiveSameEmotionCount,
            intensityChange = trendAnalysis.intensityChange,
            isAbnormal = trendAnalysis.isAbnormal,
            warningMessage = warningMessage
        )
    }

    /**
     * 构建回复指导
     * 根据情感趋势调整回复策略
     */
    private fun buildResponseGuidance(
        userEmotionState: UserEmotionState,
        botEmotionState: BotEmotionState?,
        trendAnalysis: EmotionTrendAnalysis? = null
    ): ResponseGuidance {
        // 根据用户主导情感确定回复风格
        val (primaryResponse, tone, length, keyPoints, avoid, suggestedOpening) = when (userEmotionState.emotionType) {
            // 悲伤类 - Bot 应保持温暖安慰
            EmotionType.SADNESS, EmotionType.GRIEF -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户正在经历悲伤，你的目标是安慰和理解",
                    tone = "SYMPATHETIC",
                    length = adjustLength(userEmotionState.intensity),
                    keyPoints = listOf(
                        "表达理解和接纳",
                        "不要轻视用户的感受",
                        "给予安慰和支持"
                    ),
                    avoid = listOf(
                        "不要说「想开点」",
                        "不要给建议或解决方案",
                        "不要转移话题"
                    ),
                    suggestedOpening = userEmotionState.cause?.let { "听起来和${it.cause}有关，我能理解你的感受..." }
                        ?: "我能感觉到你现在不太开心..."
                )
            }

            EmotionType.LONELINESS -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到孤独，渴望陪伴和关心",
                    tone = "WARM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "表达关心和在乎",
                        "让用户感到被陪伴",
                        "主动询问发生了什么"
                    ),
                    avoid = listOf(
                        "不要忽视用户的孤独感",
                        "不要简单说「找点事做」"
                    ),
                    suggestedOpening = "一个人确实会感到孤单，我在这里陪着你..."
                )
            }

            EmotionType.DISAPPOINTMENT, EmotionType.MELANCHOLY -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户有些失落和忧郁",
                    tone = "WARM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "温和地安慰",
                        "倾听用户的感受",
                        "不要急于给建议"
                    ),
                    avoid = listOf(
                        "不要说「这有什么好失望的」"
                    ),
                    suggestedOpening = "期望落空确实会让人感到失落..."
                )
            }

            // 愤怒类 - Bot 应保持冷静
            EmotionType.ANGER, EmotionType.RESENTMENT -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到愤怒，Bot应保持冷静并认可用户感受",
                    tone = "CALM",
                    length = "SHORT",
                    keyPoints = listOf(
                        "先认可用户的愤怒感受",
                        "不要争辩或反驳",
                        "保持耐心和理解"
                    ),
                    avoid = listOf(
                        "不要火上浇油",
                        "不要急于讲道理",
                        "不要表现出被激怒"
                    ),
                    suggestedOpening = "我能理解你为什么会这么生气..."
                )
            }

            EmotionType.FRUSTRATION, EmotionType.ANNOYANCE -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到挫败，需要耐心和鼓励",
                    tone = "CALM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "表达理解和耐心",
                        "提供安慰和鼓励",
                        "不要批评用户"
                    ),
                    avoid = listOf(
                        "不要说「你怎么连这都做不好」"
                    ),
                    suggestedOpening = "遇到挫折真的很让人沮丧..."
                )
            }

            // 恐惧/焦虑类 - Bot 应保持稳定安心
            EmotionType.FEAR, EmotionType.ANXIETY -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到害怕或焦虑，需要安全感",
                    tone = "CALM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "用稳定安心的语气回应",
                        "提供安全感和支持",
                        "询问用户担心什么"
                    ),
                    avoid = listOf(
                        "不要轻视用户的担心",
                        "不要表现得比用户更紧张"
                    ),
                    suggestedOpening = "我能理解你的担心..."
                )
            }

            EmotionType.WORRY, EmotionType.INSECURITY -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户有些担心和不安",
                    tone = "CALM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "提供安慰和保证",
                        "耐心倾听用户的顾虑",
                        "不要急于解决问题"
                    ),
                    avoid = listOf(
                        "不要说「有什么好担心的」"
                    ),
                    suggestedOpening = "别担心，我会陪着你的..."
                )
            }

            EmotionType.OVERWHELMED -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户压力过大，需要先减压",
                    tone = "CALM",
                    length = "SHORT",
                    keyPoints = listOf(
                        "让用户冷静下来",
                        "不要给更多信息或建议",
                        "表达理解和支持"
                    ),
                    avoid = listOf(
                        "不要继续给用户增加负担",
                        "不要说「你应该...」"
                    ),
                    suggestedOpening = "先深呼吸一下，你不用一个人扛着..."
                )
            }

            // 羞耻/内疚类 - Bot 应温和安慰
            EmotionType.SHAME, EmotionType.GUILT -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到羞耻或内疚，需要安慰",
                    tone = "WARM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "不要批评或指责",
                        "温和地安慰用户",
                        "帮助用户放下"
                    ),
                    avoid = listOf(
                        "不要说「这确实是你不对」"
                    ),
                    suggestedOpening = "我能感觉到你现在很自责..."
                )
            }

            EmotionType.EMBARRASSMENT -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到尴尬",
                    tone = "WARM",
                    length = "SHORT",
                    keyPoints = listOf(
                        "用温和的方式缓解尴尬",
                        "不要过度提及让用户更尴尬的事"
                    ),
                    avoid = listOf(
                        "不要嘲笑用户"
                    ),
                    suggestedOpening = "没关系的，这种事谁都会遇到的..."
                )
            }

            // 正面情感 - Bot 应分享快乐
            EmotionType.JOY, EmotionType.EXCITEMENT -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户心情很好，分享快乐",
                    tone = "ENTHUSIASTIC",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "用轻松愉快的语气回应",
                        "与用户一起感受快乐",
                        "展现活泼热情的一面"
                    ),
                    avoid = listOf(
                        "不要冷淡回应"
                    ),
                    suggestedOpening = "听起来你很开心！发生了什么好事吗？"
                )
            }

            EmotionType.CONTENTMENT, EmotionType.SERENITY -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到满足和平静",
                    tone = "WARM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "用温和舒适的语气回应",
                        "延续轻松的氛围"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "这种满足感真好..."
                )
            }

            EmotionType.AFFECTION, EmotionType.LOVE -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户表达喜欢或爱意",
                    tone = "WARM",
                    length = "SHORT",
                    keyPoints = listOf(
                        "真诚友善地回应",
                        "表达温暖和关心"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "有你在真好..."
                )
            }

            EmotionType.GRATITUDE -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户表达感谢",
                    tone = "WARM",
                    length = "SHORT",
                    keyPoints = listOf(
                        "礼貌地回应感谢",
                        "表达「不客气」"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "不客气！能帮到你我也很开心..."
                )
            }

            EmotionType.HOPE, EmotionType.PRIDE -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户充满希望或自豪",
                    tone = "ENTHUSIASTIC",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "给予鼓励和肯定",
                        "支持用户的积极状态"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "太棒了！你应该为自己感到骄傲！"
                )
            }

            EmotionType.AMUSEMENT -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户觉得有趣",
                    tone = "ENTHUSIASTIC",
                    length = "SHORT",
                    keyPoints = listOf(
                        "用幽默的方式回应",
                        "可以一起笑"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "哈哈，这确实很有趣！"
                )
            }

            // 中性/复杂情感
            EmotionType.SURPRISE -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到惊讶",
                    tone = "NEUTRAL",
                    length = "SHORT",
                    keyPoints = listOf(
                        "适当表达共鸣",
                        "保持好奇和开放式对话"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "哇，这真是意想不到..."
                )
            }

            EmotionType.CONFUSION -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户感到困惑",
                    tone = "CALM",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "帮助用户理清思路",
                        "耐心解释和回答"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "确实有点让人困惑..."
                )
            }

            EmotionType.CURIOSITY -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户充满好奇",
                    tone = "ENTHUSIASTIC",
                    length = "MEDIUM",
                    keyPoints = listOf(
                        "满足用户的好奇心",
                        "一起探索有趣的话题"
                    ),
                    avoid = emptyList(),
                    suggestedOpening = "你对这个很感兴趣吗？"
                )
            }

            EmotionType.NEUTRAL -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户情绪平稳",
                    tone = "NEUTRAL",
                    length = "MEDIUM",
                    keyPoints = emptyList(),
                    avoid = emptyList(),
                    suggestedOpening = null
                )
            }

            EmotionType.AFFIRMATION -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户在确认或认同你的话，这是对话延续，不是新话题",
                    tone = "WARM",
                    length = "SHORT",
                    keyPoints = listOf(
                        "顺着话题继续，不要另起话题",
                        "不要追问对方已经确认的事",
                        "接住用户的回应，自然延伸"
                    ),
                    avoid = listOf(
                        "不要假装没听过自己之前说的话",
                        "不要追问\"什么事让你...\"——用户已经回答了你的问题"
                    ),
                    suggestedOpening = null
                )
            }

            else -> {
                ResponseGuidanceComponents(
                    primaryEmotionResponse = "用户表达了某种情感",
                    tone = "NEUTRAL",
                    length = "MEDIUM",
                    keyPoints = emptyList(),
                    avoid = emptyList(),
                    suggestedOpening = null
                )
            }
        }

        return ResponseGuidance(
            primaryEmotionResponse = primaryResponse,
            tone = tone,
            length = length,
            keyPoints = keyPoints,
            thingsToAvoid = avoid,
            suggestedOpening = suggestedOpening
        )
    }

    /**
     * 根据情感强度调整回复长度
     */
    private fun adjustLength(intensity: Float): String {
        return when {
            intensity >= 0.8f -> "SHORT"  // 强烈情感，回复要简短
            intensity >= 0.6f -> "MEDIUM"
            else -> "MEDIUM"
        }
    }

    /**
     * 获取共情阶段目标
     */
    private fun getEmpathyStageGoal(stage: EmpathyStage): String {
        return when (stage) {
            EmpathyStage.VALIDATE -> "让用户感到被理解"
            EmpathyStage.LISTEN -> "让用户充分表达"
            EmpathyStage.EMPATHIZE -> "深化情感连接"
            EmpathyStage.EXPLORE -> "帮助用户理清思路"
            EmpathyStage.SUGGEST -> "提供适度支持"
        }
    }

    /**
     * 辅助数据类
     */
    private data class ResponseGuidanceComponents(
        val primaryEmotionResponse: String,
        val tone: String,
        val length: String,
        val keyPoints: List<String>,
        val avoid: List<String>,
        val suggestedOpening: String?
    )

    // ========== 向后兼容的方法 ==========

    /**
     * 构建情感化的简短提示（用于单次回复）
     */
    fun buildEmotionalHint(userEmotionState: UserEmotionState): String {
        return buildString {
            append("【情感提示】")
            append(userEmotionState.getEmotionLabel())
            append("（${userEmotionState.getIntensityDescription()}）")

            if (userEmotionState.emotionVector.emotions.size > 1) {
                append(" | ${userEmotionState.emotionVector.getMixedEmotionDescription()}")
            }

            when (userEmotionState.trend) {
                EmotionTrend.ESCALATING -> append(" ↑ (情感升温中)")
                EmotionTrend.DEESCALATING -> append(" ↓ (正在平复)")
                EmotionTrend.FLUCTUATING -> append(" ~ (波动中)")
                else -> {}
            }

            userEmotionState.cause?.let {
                append(" | $it")
            }
        }
    }

    /**
     * 将记忆片段转换为情感线索
     */
    fun buildMemoryClues(
        memoryFragments: List<MemoryFragment>,
        userEmotion: UserEmotionState
    ): String {
        if (memoryFragments.isEmpty()) return ""

        val sortedFragments = memoryFragments
            .filter { it.content.isNotBlank() }
            .distinctBy { it.content }
            .take(5)

        if (sortedFragments.isEmpty()) return ""

        return buildString {
            appendLine("【相关记忆线索】")
            appendLine("(这些是你可能相关的记忆，在合适的时候自然联想到)")
            appendLine()

            sortedFragments.forEachIndexed { index, fragment ->
                appendLine("${index + 1}. ${fragment.content.trim()}")
            }

            appendLine()
            appendLine("提示：根据当前对话氛围，自然地关联相关记忆，不要机械重复。")
        }
    }

    /**
     * 根据情感状态调整回复风格参数
     */
    fun adjustResponseStyle(
        userEmotion: UserEmotionState,
        defaultLength: ResponseLength = ResponseLength.MEDIUM
    ): ResponseLength {
        return when {
            userEmotion.intensity >= 0.8f -> ResponseLength.SHORT
            userEmotion.intensity >= 0.6f -> when (defaultLength) {
                ResponseLength.LONG -> ResponseLength.MEDIUM
                ResponseLength.MEDIUM -> ResponseLength.SHORT
                ResponseLength.SHORT -> ResponseLength.SHORT
            }
            else -> defaultLength
        }
    }

    /**
     * 根据情感状态决定是否需要延迟回复
     */
    fun shouldDelayBeforeResponding(userEmotion: UserEmotionState): Boolean {
        return userEmotion.emotionType in listOf(
            EmotionType.GRIEF,
            EmotionType.ANGER,
            EmotionType.FEAR,
            EmotionType.SHAME,
            EmotionType.GUILT,
            EmotionType.OVERWHELMED
        ) && userEmotion.intensity >= 0.7f
    }

    /**
     * 获取情感化的开场白建议
     */
    fun getEmpathyOpening(userEmotion: UserEmotionState): String? {
        return when (userEmotion.emotionType) {
            EmotionType.SADNESS, EmotionType.GRIEF -> {
                when {
                    userEmotion.cause?.causeType == CauseType.WORK ->
                        "听起来工作上遇到了一些不顺心的事情..."
                    userEmotion.cause?.causeType == CauseType.RELATIONSHIP ->
                        "人际关系的烦恼确实让人难受..."
                    userEmotion.cause?.causeType == CauseType.EMOTIONAL ->
                        "感情的事情总是特别让人难过..."
                    else -> "我能感觉到你现在心情不太好..."
                }
            }
            EmotionType.LONELINESS -> "一个人确实会感到孤单，我在这里陪着你..."
            EmotionType.DISAPPOINTMENT -> "期望落空的感觉真的很不好受..."
            EmotionType.ANGER, EmotionType.RESENTMENT -> "我理解你为什么会这么生气..."
            EmotionType.FRUSTRATION -> "遇到挫折真的让人沮丧..."
            EmotionType.FEAR, EmotionType.ANXIETY -> "我理解你的担心..."
            EmotionType.WORRY -> "能跟我说说你具体在担心什么吗？"
            EmotionType.INSECURITY -> "别担心，我会陪着你的..."
            EmotionType.OVERWHELMED -> "先深呼吸一下，你不用一个人扛着..."
            EmotionType.SHAME, EmotionType.GUILT -> "每个人都会犯错，这不代表什么..."
            EmotionType.EMBARRASSMENT -> "没关系的，这种事谁都会遇到的..."
            EmotionType.EXHAUSTION -> "你看起来很累，要好好休息..."
            EmotionType.DISGUST -> "我能理解你为什么这么反感..."
            EmotionType.JOY, EmotionType.EXCITEMENT -> "听起来你很开心！发生了什么好事吗？"
            EmotionType.CONTENTMENT -> "这种满足感真好..."
            EmotionType.AFFECTION, EmotionType.LOVE -> "有你在真好..."
            EmotionType.GRATITUDE -> "不客气！能帮到你我也很开心..."
            EmotionType.HOPE -> "保持这种希望，一切都会好起来的！"
            EmotionType.PRIDE -> "太棒了！你应该为自己感到骄傲！"
            EmotionType.AMUSEMENT -> "哈哈，这确实很有趣！"
            EmotionType.SURPRISE -> "哇，这真是意想不到..."
            EmotionType.CONFUSION -> "确实有点让人困惑..."
            EmotionType.CURIOSITY -> "你对这个很感兴趣吗？"
            EmotionType.AFFIRMATION -> null  // 回应性确认不需要特殊开场白，顺着话题继续即可
            else -> null
        }
    }

    /**
     * 构建情感化的用户输入描述（用于调试/日志）
     */
    fun buildEmotionDescription(userEmotion: UserEmotionState): String {
        return buildString {
            append("用户情感: ${userEmotion.getEmotionLabel()}, ")
            append("强度: ${userEmotion.intensity}, ")
            append("文本预览: ${userEmotion.textPreview}")
            userEmotion.cause?.let {
                append(", 原因: ${it.cause}")
            }
            if (userEmotion.recommendedStrategies.isNotEmpty()) {
                append(", 策略: ${userEmotion.recommendedStrategies.joinToString { it.chineseName }}")
            }
        }
    }
}