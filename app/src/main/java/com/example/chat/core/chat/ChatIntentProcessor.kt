package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.analyzer.EmotionAnalyzer
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.behavior.BehaviorStateMachine
import com.example.chat.core.emotion.behavior.BotBehaviorState
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.core.role.RoleManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * CHAT 意图处理器
 * 包含完整的情感分析、行为状态管理、知识图谱存储/检索逻辑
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
    private val roleManager: RoleManager
) : IntentProcessor {

    companion object {
        private const val TAG = "ChatIntentProcessor"
    }

    override val supportedIntent: IntentType = IntentType.CHAT

    override suspend fun preprocess(context: IntentProcessContext): IntentProcessContext? {
        val text = context.userMessage.content
        val sessionId = context.sessionId

        // 1. 分析用户情感
        val userEmotionState = emotionAnalyzer.analyzeUserInput(text)
        Log.d(TAG, "User emotion: ${userEmotionState.getEmotionLabel()}, intensity: ${userEmotionState.intensity}")

        // 2. 记录情感历史
        userEmotionHistory.addEmotion(userEmotionState)

        // 3. 更新 Bot 情绪状态
        botEmotionManager.updateOnUserMessage(text, userEmotionState)

        // 4. 获取 Bot 当前情绪状态
        val botEmotionState = botEmotionManager.getCurrentState()

        // 5. 更新行为状态机（核心新增逻辑）
        val consecutiveNegativeCount = userEmotionHistory.getConsecutiveNegativeCount()
        val hasCrisis = userEmotionState.textPreview.let {
            // 简单的危机检测
            val crisisKeywords = listOf("自杀", "不想活", "活着没意思", "想死", "自残")
            crisisKeywords.any { keyword -> it.contains(keyword) }
        }

        val behaviorState = behaviorStateMachine.updateState(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionState,
            consecutiveNegativeCount = consecutiveNegativeCount,
            hasCrisis = hasCrisis
        )
        val behaviorTemplate = behaviorStateMachine.getCurrentTemplate()

        Log.d(TAG, "Behavior state: $behaviorState, reason: ${behaviorStateMachine.getLastTransitionReason()}")

        // 6. 检查是否应该使用冷淡回复（保留原有逻辑，但通过行为状态机判断）
        if (behaviorState == BotBehaviorState.COLD_DISTANT) {
            Log.d(TAG, "Using cold response due to cold distant behavior state")
            return null // 返回 null 表示应该提前终止
        }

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

        // 8. 获取增强上下文（包含知识图谱检索）
        val enhancedContext = contextManager.getEnhancedContext(sessionId)

        return context.copy(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionState,
            emotionHistory = userEmotionHistory,
            conversationContext = enhancedContext,
            behaviorState = behaviorState,
            behaviorTemplate = behaviorTemplate
        )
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
     * 获取行为状态数据
     */
    fun getBehaviorData(context: IntentProcessContext): Pair<BotBehaviorState?, com.example.chat.core.emotion.behavior.BehaviorTemplate?> {
        return Pair(context.behaviorState, context.behaviorTemplate)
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