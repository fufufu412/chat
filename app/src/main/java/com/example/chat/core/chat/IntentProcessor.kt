package com.example.chat.core.chat

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message

/**
 * 意图处理上下文
 * 包含处理意图所需的所有数据
 *
 * 架构简化：
 * - 使用 BehaviorParams（连续参数）替代离散的 BehaviorState
 * - 单一事实源：BotEmotionState
 */
data class IntentProcessContext(
    val sessionId: String,
    val userMessage: Message,
    val intentResult: IntentResult,
    val userEmotionState: UserEmotionState?,
    val botEmotionState: BotEmotionState?,
    val emotionHistory: UserEmotionHistory?,
    val conversationContext: ConversationContext,
    // 行为参数（连续值，直接从情绪计算）
    val behaviorParams: BehaviorParams? = null,
    // Bot情感历史
    val botEmotionHistory: BotEmotionHistory? = null
)

/**
 * 意图处理器接口
 * 使用策略模式，不同意图类型有不同的处理逻辑
 */
interface IntentProcessor {
    /**
     * 支持的意图类型
     */
    val supportedIntent: IntentType

    /**
     * 是否支持该意图
     */
    fun supports(intent: IntentType): Boolean = intent == supportedIntent

    /**
     * 执行意图特定的预处理逻辑
     * @return 处理后的上下文，如果返回 null 表示应该提前终止（如冷淡回复）
     */
    suspend fun preprocess(context: IntentProcessContext): IntentProcessContext?

    /**
     * 构建生成请求时的情感数据
     * @return Triple(用户情感, Bot情感, 情感历史)
     */
    fun getEmotionData(context: IntentProcessContext): Triple<UserEmotionState?, BotEmotionState?, UserEmotionHistory?>

    /**
     * 是否需要将 Bot 响应存入知识图谱
     */
    fun shouldStoreToKnowledgeGraph(): Boolean

    /**
     * 是否需要检索知识图谱记忆
     */
    fun shouldRetrieveFromKnowledgeGraph(): Boolean

    /**
     * 存储 Bot 响应到知识图谱（如果需要）
     */
    suspend fun storeBotResponseToKnowledgeGraph(
        sessionId: String,
        botMessage: Message,
        intent: IntentType
    )
}