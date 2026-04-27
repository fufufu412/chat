package com.example.chat.core.chat

import com.example.chat.core.intent.IntentType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 意图处理器工厂
 * 根据意图类型返回对应的处理器
 */
@Singleton
class IntentProcessorFactory @Inject constructor(
    private val chatIntentProcessor: ChatIntentProcessor,
    private val nonChatIntentProcessor: NonChatIntentProcessor
) {
    /**
     * 获取意图处理器
     */
    fun getProcessor(intent: IntentType): IntentProcessor {
        return when (intent) {
            IntentType.CHAT -> chatIntentProcessor
            else -> nonChatIntentProcessor
        }
    }
}