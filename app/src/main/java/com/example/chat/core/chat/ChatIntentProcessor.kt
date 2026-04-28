package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.analyzer.EmotionAnalyzer
import com.example.chat.core.emotion.manager.UserEmotionHistory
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
 * 包含完整的情感分析、知识图谱存储/检索逻辑
 */
@Singleton
class ChatIntentProcessor @Inject constructor(
    private val emotionAnalyzer: EmotionAnalyzer,
    private val userEmotionHistory: UserEmotionHistory,
    private val botEmotionManager: BotEmotionManager,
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

        // 4. 检查是否应该使用冷淡回复
        if (botEmotionManager.shouldUseColdResponse()) {
            Log.d(TAG, "Using cold response due to high anger level")
            return null // 返回 null 表示应该提前终止
        }

        // 5. 存入知识图谱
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

        // 6. 获取增强上下文（包含知识图谱检索）
        val enhancedContext = contextManager.getEnhancedContext(sessionId)

        return context.copy(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionManager.getCurrentState(),
            emotionHistory = userEmotionHistory,
            conversationContext = enhancedContext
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