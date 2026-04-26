package com.example.chat.core.orchestrator

import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.Sender
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 上下文检索阶段处理器
 * 职责：获取对话上下文、检索记忆、准备 prompt 素材
 *
 * 设计原则：
 * - 不直接依赖 IntentType，由 orchestrator 决定是否调用
 * - 记忆检索是独立的，可以按需启用
 */
@Singleton
class ContextRetrievalStageHandler @Inject constructor(
    private val contextManager: ContextManager
) : PipelineStageHandler {

    override val stageName: String = "ContextRetrieval"

    override suspend fun process(context: PipelineContext): PipelineStage {
        val startTime = System.currentTimeMillis()

        // 1. 获取对话上下文
        val conversationContext = contextManager.getContext(context.sessionId)

        // 2. 获取增强上下文（包含知识图谱记忆）
        val enhancedContext = if (shouldRetrieveMemories(context)) {
            contextManager.getEnhancedContext(context.sessionId)
        } else {
            conversationContext
        }

        // 3. 获取相关记忆碎片（用于注入 prompt）
        val memoryFragments = enhancedContext.memoryFragments

        // 4. 通知 ContextManager 记录本次对话（用于后续记忆提取）
        // 注意：这是异步的，不阻塞管道执行
        notifyMemoryRecording(context, conversationContext)

        val elapsedMs = System.currentTimeMillis() - startTime

        val updatedContext = context.copy(
            context = enhancedContext,
            memoryFragments = memoryFragments,
            metadata = context.metadata.copy(
                contextRetrievalTimeMs = elapsedMs
            )
        )

        return PipelineStage.ContextRetrieved(updatedContext)
    }

    /**
     * 判断是否需要检索记忆
     * 只有 CHAT 意图才需要记忆检索
     */
    private fun shouldRetrieveMemories(context: PipelineContext): Boolean {
        return context.intent?.intent == IntentType.CHAT
    }

    /**
     * 通知记忆管理器记录本次对话
     * 这是异步的，不影响管道执行
     */
    private suspend fun notifyMemoryRecording(
        context: PipelineContext,
        conversationContext: com.example.chat.core.memory.ConversationContext
    ) {
        val intent = context.intent ?: return

        // 构建消息
        val message = Message(
            id = java.util.UUID.randomUUID().toString(),
            sender = Sender.USER,
            content = context.rawInput,
            timestamp = System.currentTimeMillis(),
            type = com.example.chat.core.memory.MessageType.TEXT
        )

        // 异步记录，不阻塞
        contextManager.rememberWithKG(
            sessionId = context.sessionId,
            message = message,
            intent = intent.intent,
            userName = context.userName,
            botName = context.botName
        )
    }
}