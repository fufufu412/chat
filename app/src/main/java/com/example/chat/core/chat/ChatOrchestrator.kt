package com.example.chat.core.chat

import android.util.Log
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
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
        private const val TAG = "ChatOrchestrator"

        /**
         * 每个 sessionId 的轮次计数器，用于 MemoryAgent 节流。
         * 进程内自增，重启后从 0 开始（节流仅在同一会话连续操作时生效）。
         */
        private val turnCounter = java.util.concurrent.ConcurrentHashMap<String, Int>()

        /**
         * MemoryAgent 抽取的 await 窗口（毫秒）。
         *
         * 自适应策略：总预算 6s，先看抽取已跑多久，剩多少就等多久，**不设硬超时**；
         * 但如果抽取已超过 6s 还没完，说明 API 整体慢，本次直接放弃等。
         *
         * 历史背景：早期固定 1.5s 超时，实测 LLM 一次往返普遍 4-5s，导致 99% 情况下
         * `ready=false`、本轮回复读不到新记忆。改为自适应后能在不显著增加首字延迟的
         * 前提下尽量赶上。
         */
        private const val MEMORY_AWAIT_TOTAL_BUDGET_MS = 6_000L
    }

    /**
     * 正在运行的 MemoryAgent 抽取 future（按 sessionId）。
     *
     * 下游（如 BotResponseProcessor 的人格润色阶段）可调用 [awaitMemoryExtraction]
     * 短超时等待，让抽取结果有机会被纳入当前轮回复。
     */
    private val inFlightExtractions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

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

        // P2-1 修复：自适应 await 抽取，让本次回复有机会体现本轮刚抽到的记忆。
        // 必须放在 chatCoordinator.processUserMessage 之前——后者会通过
        // buildContextSnapshot 读取 agentMemoryRepository.loadForPrompt()，迟了就来不及。
        // awaitMemoryExtraction 默认按总预算 6s - 已耗时 自适应算窗口。
        val memoryReady = awaitMemoryExtraction(sessionId)
        Log.d(TAG, "memory extraction await result: sessionId=$sessionId ready=$memoryReady")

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
     *
     * 抽取 future 被保存到 [inFlightExtractions]，下游可通过 [awaitMemoryExtraction] 短超时等待。
     */
    private fun triggerMemoryExtraction(sessionId: String, currentUserInput: String) {
        val role = roleManager.getActiveRole() ?: return
        val turnIndex = turnCounter.compute(sessionId) { _, v -> (v ?: 0) + 1 } ?: 0
        val history = slidingWindowMemory.getRecentMessages(sessionId, limit = 12)
        val deferred = memoryAgent.extractAsync(
            roleId = role.id,
            turnIndex = turnIndex,
            historyMessages = history,
            currentUserInput = currentUserInput
        ) ?: return

        // 保存 future 和抽取启动时间，供 awaitMemoryExtraction 算自适应超时
        val startedAt = System.currentTimeMillis()
        inFlightExtractions[sessionId] = deferred
        extractionStartedAt[sessionId] = startedAt
        deferred.invokeOnCompletion {
            inFlightExtractions.remove(sessionId, deferred)
            extractionStartedAt.remove(sessionId, startedAt)
        }
    }

    /** 记录每个 sessionId 抽取的启动时间（毫秒） */
    private val extractionStartedAt = ConcurrentHashMap<String, Long>()

    /**
     * 自适应等待当前会话的 MemoryAgent 抽取。
     *
     * 算法：总预算 = [MEMORY_AWAIT_TOTAL_BUDGET_MS]（6s），减去抽取已经跑掉的耗时，
     * 剩多少就等多少。已超过总预算就直接放弃等。
     *
     * 给"本轮回复能体现刚抽取的记忆"留下机会窗口；拿不到也不阻塞主流程。
     *
     * @return true 表示在自适应窗口内抽取完成（含失败完成）；false 表示仍在执行或会话无抽取任务
     */
    suspend fun awaitMemoryExtraction(
        sessionId: String,
        /** 兼容旧调用方：若外部显式传入 timeoutMs，则使用该值（覆盖自适应） */
        timeoutMs: Long? = null
    ): Boolean {
        val deferred = inFlightExtractions[sessionId] ?: return false
        // 兼容旧 API：若显式传了 timeoutMs，沿用旧硬超时；否则用自适应窗口
        val effectiveTimeout = timeoutMs ?: run {
            val startedAt = extractionStartedAt[sessionId] ?: return true
            val elapsed = System.currentTimeMillis() - startedAt
            (MEMORY_AWAIT_TOTAL_BUDGET_MS - elapsed).coerceAtLeast(0L)
        }
        if (effectiveTimeout <= 0L) {
            // 已超过总预算，本次不再等
            return false
        }
        return try {
            withTimeoutOrNull(effectiveTimeout) {
                deferred.await()
                true
            } ?: false
        } catch (e: Exception) {
            // 抽取本身已经过 try-catch 处理，这里只防御性兜底
            true
        }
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
