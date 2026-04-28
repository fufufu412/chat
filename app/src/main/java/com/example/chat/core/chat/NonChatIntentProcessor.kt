package com.example.chat.core.chat

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.ContextMetadata
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.SlidingWindowMemory
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 非 CHAT 意图的基类处理器
 * 不包含情感分析和知识图谱逻辑
 */
@Singleton
class NonChatIntentProcessor @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory
) : IntentProcessor {

    override val supportedIntent: IntentType = IntentType.UNKNOWN // 作为默认处理器

    override fun supports(intent: IntentType): Boolean {
        // 支持所有非 CHAT 意图
        return intent != IntentType.CHAT
    }

    override suspend fun preprocess(context: IntentProcessContext): IntentProcessContext? {
        // 非 CHAT 意图：使用基础上下文，不包含知识图谱检索结果
        val baseContext = ConversationContext(
            sessionId = context.sessionId,
            messages = slidingWindowMemory.getRecentMessages(context.sessionId, 20),
            longTermSummary = "",
            metadata = ContextMetadata()
        )

        return context.copy(
            userEmotionState = null,
            botEmotionState = null,
            emotionHistory = null,
            conversationContext = baseContext
        )
    }

    override fun getEmotionData(context: IntentProcessContext): Triple<
            UserEmotionState?, BotEmotionState?, UserEmotionHistory?> {
        // 非 CHAT 意图不注入情感数据
        return Triple(null, null, null)
    }

    override fun shouldStoreToKnowledgeGraph(): Boolean = false

    override fun shouldRetrieveFromKnowledgeGraph(): Boolean = false

    override suspend fun storeBotResponseToKnowledgeGraph(
        sessionId: String,
        botMessage: Message,
        intent: IntentType
    ) {
        // 非 CHAT 意图不存储到知识图谱
    }
}