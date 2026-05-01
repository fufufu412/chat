package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.analyzer.EmotionAnalyzer
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.behavior.BehaviorStateMachine
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.core.role.RoleManager
import com.example.chat.core.personality.PersonalityParser
import javax.inject.Inject
import javax.inject.Singleton

/**
 * CHAT 意图处理器
 * 包含完整的情感分析、行为状态管理、知识图谱存储/检索逻辑
 *
 * 架构简化：
 * - 使用 BehaviorParams（连续参数）替代离散的 BehaviorState
 * - 单一事实源：BotEmotionState
 */
@Singleton
class ChatIntentProcessor @Inject constructor(
    private val emotionAnalyzer: EmotionAnalyzer,
    private val userEmotionHistory: UserEmotionHistory,
    private val botEmotionManager: BotEmotionManager,
    private val behaviorStateMachine: BehaviorStateMachine,
    private val contextManager: ContextManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preferencesStorage: PreferencesStorage,
    private val roleManager: RoleManager,
    private val personalityParser: PersonalityParser
) : IntentProcessor {

    companion object {
        private const val TAG = "ChatIntentProcessor"
    }

    override val supportedIntent: IntentType = IntentType.CHAT

    override suspend fun preprocess(context: IntentProcessContext): IntentProcessContext? {
        val text = context.userMessage.content
        val sessionId = context.sessionId

        // 0. 解析并设置人格特质（如果角色有 promptTemplate）
        updatePersonalityFromRole()

        // 1. 分析用户情感
        val userEmotionState = emotionAnalyzer.analyzeUserInput(text)
        Log.d(TAG, "User emotion: ${userEmotionState.getEmotionLabel()}, intensity: ${userEmotionState.intensity}")

        // 2. 记录情感历史
        userEmotionHistory.addEmotion(userEmotionState)

        // 3. 更新 Bot 情绪状态（自动应用时间衰减）
        botEmotionManager.updateOnUserMessage(text, userEmotionState)

        // 4. 获取 Bot 当前情绪状态
        val botEmotionState = botEmotionManager.getCurrentState()

        // 5. 危机检测
        val hasCrisis = userEmotionState.textPreview.let {
            val crisisKeywords = listOf("自杀", "不想活", "活着没意思", "想死", "自残")
            crisisKeywords.any { keyword -> it.contains(keyword) }
        }

        // 6. 计算行为参数（单一事实源：botEmotionState）
        val behaviorParams = behaviorStateMachine.updateParams(
            botEmotion = botEmotionState,
            userEmotion = userEmotionState,
            hasCrisis = hasCrisis
        )

        Log.d(TAG, "Behavior params: warmth=${String.format("%.2f", behaviorParams.warmth)}, " +
                "coldness=${String.format("%.2f", behaviorParams.coldness)}, " +
                "restricted=${behaviorParams.isRestrictedOutputMode}, " +
                "desc=${behaviorParams.behaviorDescription}")

        // 7. 存入知识图谱
        if (sessionId.isNotEmpty()) {
            val userNickname = preferencesStorage.userNickname ?: "用户"
            val botName = roleManager.getActiveRole()?.name ?: "助手"
            contextManager.rememberWithKG(
                sessionId,
                context.userMessage,
                context.intentResult.intent,
                userNickname,
                botName
            )
        }

        // 9. 获取增强上下文（包含知识图谱检索）
        val enhancedContext = contextManager.getEnhancedContext(sessionId)

        // 10. 获取Bot情感历史
        val botEmotionHistory = botEmotionManager.getEmotionHistory()

        return context.copy(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionState,
            emotionHistory = userEmotionHistory,
            conversationContext = enhancedContext,
            behaviorParams = behaviorParams,
            botEmotionHistory = botEmotionHistory
        )
    }

    /**
     * 从当前角色解析人格特质并更新到行为状态机
     */
    private fun updatePersonalityFromRole() {
        val role = roleManager.getActiveRole()
        if (role != null && role.promptTemplate.isNotBlank()) {
            val personality = personalityParser.parse(role.promptTemplate)
            behaviorStateMachine.setPersonality(personality)
            Log.d(TAG, "personality parsed from promptTemplate: ${personality.personalityType}")
        }
    }

    override fun getEmotionData(context: IntentProcessContext): Triple<
            com.example.chat.core.emotion.model.UserEmotionState?,
            com.example.chat.core.emotion.model.BotEmotionState?,
            UserEmotionHistory?> {
        return Triple(
            context.userEmotionState,
            context.botEmotionState,
            context.emotionHistory
        )
    }

    /**
     * 获取行为参数数据
     */
    fun getBehaviorParams(context: IntentProcessContext): BehaviorParams? {
        return context.behaviorParams
    }

    override fun shouldStoreToKnowledgeGraph(): Boolean = true

    override fun shouldRetrieveFromKnowledgeGraph(): Boolean = true

    override suspend fun storeBotResponseToKnowledgeGraph(
        sessionId: String,
        botMessage: Message,
        intent: IntentType
    ) {
        if (sessionId.isNotEmpty()) {
            val userNickname = preferencesStorage.userNickname ?: "用户"
            val botName = roleManager.getActiveRole()?.name ?: "助手"
            contextManager.rememberWithKG(sessionId, botMessage, intent, userNickname, botName)
        }
    }

    /**
     * 获取冷淡回复
     */
    fun getColdResponse(): String {
        return botEmotionManager.getColdResponse()
    }
}
