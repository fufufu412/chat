package com.example.chat.core.chat

import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.sticker.StickerSelector
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.file.MemoryAgent
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.message.MessageManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.RoleManager
import com.example.chat.core.session.SessionManager
import com.example.chat.infra.cache.ContactCache
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天业务编排器
 * 统一管理消息处理、会话、情绪等业务逻辑
 *
 * 职责：
 * - 消息处理编排
 * - 会话管理
 * - 情绪状态管理
 * - 表情包选择
 */
@Singleton
class ChatOrchestrator @Inject constructor(
    private val chatCoordinator: ChatCoordinator,
    private val messageManager: MessageManager,
    private val messageContextBuilder: MessageContextBuilder,
    private val sessionManager: SessionManager,
    private val botEmotionManager: BotEmotionManager,
    private val stickerSelector: StickerSelector,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val contactCache: ContactCache,
    private val memoryAgent: MemoryAgent,
    private val roleManager: RoleManager
) {
    companion object {
        /**
         * 每个 sessionId 的轮次计数器，用于 MemoryAgent 节流。
         * 进程内自增，重启后从 0 开始（节流仅在同一会话连续操作时生效）。
         */
        private val turnCounter = java.util.concurrent.ConcurrentHashMap<String, Int>()
    }

    /**
     * 处理用户消息（支持多图）
     */
    suspend fun processUserMessage(
        text: String,
        imageUris: List<String> = emptyList(),
        attachedFiles: List<AttachedFileInfo> = emptyList(),
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolCallback: ResponseGenerator.ToolExecutionCallback
    ): Result<Response> {
        // 并行启动 MemoryAgent（fire-and-forget，不阻塞主流程）
        // 即使 LLM 调用失败也不会影响用户响应
        triggerMemoryExtraction(sessionId, text)

        return chatCoordinator.processUserMessage(
            text = text,
            imageUris = imageUris,
            attachedFiles = attachedFiles,
            quotedMessage = quotedMessage,
            sessionId = sessionId,
            toolExecutionCallback = toolCallback
        )
    }

    /**
     * 触发 MemoryAgent 异步抽取
     *
     * 此时用户消息尚未写入 SlidingWindowMemory（在 AgentChatCoordinator 第 4 步才写入），
     * 因此从短期记忆获取的是「历史消息」，再单独把当前 text 作为 currentUserInput 传入。
     */
    private fun triggerMemoryExtraction(sessionId: String, currentUserInput: String) {
        val role = roleManager.getActiveRole() ?: return
        val turnIndex = turnCounter.compute(sessionId) { _, v -> (v ?: 0) + 1 } ?: 0
        val history = slidingWindowMemory.getRecentMessages(sessionId, limit = 12)
        memoryAgent.extractAsync(
            roleId = role.id,
            turnIndex = turnIndex,
            historyMessages = history,
            currentUserInput = currentUserInput
        )
    }

    /**
     * 处理 Bot 响应
     */
    suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        return chatCoordinator.processBotResponse(response, sessionId, messageId)
    }

    /**
     * 初始化会话
     */
    suspend fun initializeSession(roleId: String): Result<String> {
        return sessionManager.initializeSessionForRole(roleId)
    }

    /**
     * 获取当前角色
     */
    fun getCurrentRole() = sessionManager.getCurrentRole()

    /**
     * 切换角色
     */
    suspend fun switchRole(roleId: String): Result<String> {
        return sessionManager.switchRole(roleId)
    }

    /**
     * 观察消息
     */
    fun observeMessages(sessionId: String): Flow<List<ChatUiMessage>> {
        return sessionManager.observeMessages(sessionId)
    }

    /**
     * 保存消息
     */
    suspend fun saveMessage(message: ChatUiMessage, sessionId: String) {
        messageManager.saveMessage(message, sessionId)
    }

    /**
     * 更新消息 TTL（类似 Redis TTL 续期）
     */
    suspend fun updateMessageTtl(messageId: String, ttlExpiresAt: Long) {
        messageManager.updateMessageTtl(messageId, ttlExpiresAt)
    }

    /**
     * 撤回消息
     */
    suspend fun revokeMessage(messageId: String, sessionId: String) {
        messageManager.updateMessageRevoked(messageId, true)
        slidingWindowMemory.markMessageRevoked(sessionId, messageId)
        // 使联系人缓存失效，确保预览显示正确
        contactCache.invalidate()
    }

    /**
     * 获取草稿
     */
    suspend fun getDraft(sessionId: String): String? {
        return sessionManager.getDraft(sessionId)
    }

    /**
     * 保存草稿
     */
    suspend fun saveDraft(sessionId: String, draft: String) {
        sessionManager.saveDraft(sessionId, draft)
    }

    /**
     * 清空会话
     */
    suspend fun clearSession(sessionId: String) {
        sessionManager.clearSession(sessionId)
    }

    /**
     * 获取 Bot 情绪状态
     */
    fun getBotEmotionState(): BotEmotionState {
        return botEmotionManager.getCurrentState()
    }

    /**
     * 选择表情包
     */
    fun selectSticker(text: String, emotionState: BotEmotionState): String? {
        return stickerSelector.selectSticker(text, emotionState)
    }

    /**
     * 创建用户 UI 消息（支持多图）
     */
    fun createUserUiMessage(
        text: String,
        imageUris: List<String> = emptyList(),
        quotedMessage: QuotedMessage?,
        hideTextInBubble: Boolean = false
    ): ChatUiMessage {
        return messageContextBuilder.createUserUiMessage(
            text = text,
            imageUris = imageUris,
            quotedMessage = quotedMessage,
            hideTextInBubble = hideTextInBubble
        )
    }
}
