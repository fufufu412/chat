package com.example.chat.core.agent.humanassist

import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.resume

/**
 * 人工协助管理器
 *
 * 核心职责：
 * 1. 接收 Agent/FailureDetector 发出的协助请求
 * 2. 通过 SharedFlow 通知 Overlay Service 显示弹窗
 * 3. 等待用户输入并返回结果给调用方
 * 4. 安全策略：频率限制、禁止敏感词
 *
 * 并行安全：
 * - 内部维护请求队列 [pendingQueue]，同一时间只有一个请求处于"活跃"状态
 * - 活跃请求完成后自动 dequeue 并 emit 下一个
 * - 避免并行 ask_user 时 SharedFlow replay=1 覆盖导致请求丢失
 */
object HumanAssistManager {

    private const val TAG = "HumanAssistManager"

    // v4: 单任务最多请求次数从 3 提升到 5，长任务（多轮搜索+确认）需要更多交互
    private const val MAX_ASKS_PER_SESSION = 5
    // v4: 两次请求最小间隔从 30s 降到 15s，适应快节奏交互场景
    private const val MIN_INTERVAL_MS = 15_000L
    // 用户输入最大长度（防止超长输入攻击）
    private const val MAX_INPUT_LENGTH = 2000
    // 控制字符正则（保留换行 \n 和制表符 \t，过滤其他控制字符）
    private val CONTROL_CHAR_REGEX = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]")

    // replay=1 + DROP_OLDEST 避免 Overlay 短暂断连/App 切后台时救援请求被丢弃；
    // 新订阅者会立即收到最近一个 request，但 requestId 是 UUID 唯一，
    // 旧 session 的回调在 pendingCallbacks 里查不到时 submitResponse 会 Log.w 跳过，不会误响应。
    private val _requestFlow = MutableSharedFlow<HumanAssistRequest>(
        replay = 1,
        extraBufferCapacity = 0,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val requestFlow: SharedFlow<HumanAssistRequest> = _requestFlow.asSharedFlow()

    // ─── 请求排队机制 ───
    // 同一时间只有一个请求处于"活跃"状态（已 emit 到 SharedFlow），
    // 后续请求入队等待，活跃请求完成（响应/超时/取消）后自动 dequeue 下一个。

    /** 排队中的请求 */
    private val pendingQueue = ConcurrentLinkedQueue<QueuedRequest>()

    /** 当前活跃请求的 requestId（用于判断是否可以 emit） */
    @Volatile
    private var activeRequestId: String? = null

    /** 排队请求包装 */
    private class QueuedRequest(
        val request: HumanAssistRequest,
        val timeoutMs: Long
    )

    // 频率限制的复合 key：(sessionId, actorId)
    // 修复历史：之前 key 仅为 sessionId，多个 subagent 共享同一 sessionId 时
    // 互相消耗配额。引入 actorId（默认 null，向后兼容），独立子代理的
    // 配额互不影响。
    private data class QuotaKey(val sessionId: String, val actorId: String?)

    // 会话级计数器（按 sessionId × actorId 复合 key）
    private val sessionAskCount = ConcurrentHashMap<QuotaKey, Int>()
    private val sessionLastAskTime = ConcurrentHashMap<QuotaKey, Long>()

    // 等待用户响应的回调
    private val pendingCallbacks = ConcurrentHashMap<String, (HumanAssistResponse) -> Unit>()

    // sessionId → 该会话关联的 requestId 集合（用于精确清理）
    private val sessionToRequestIds = ConcurrentHashMap<String, MutableSet<String>>()

    private val FORBIDDEN_KEYWORDS = listOf(
        "密码", "password", "支付", "付款", "转账",
        "银行卡", "身份证", "验证码"
    )

    /**
     * 请求用户协助（挂起直到用户响应或超时）
     *
     * @param sessionId 会话 ID
     * @param reason 请求原因
     * @param question 问题内容
     * @param options 可选项
     * @param context 上下文信息
     * @param actorId 子代理 ID（用于配额隔离）
     * @param timeoutMs 超时时间（毫秒），由调用方从 AgentConfigLoader.effectiveAskUserTimeoutMs 传入
     * @return 用户输入文本，超时或被拒绝返回 null
     */
    suspend fun askUser(
        sessionId: String,
        reason: AskUserReason,
        question: String,
        options: List<String> = emptyList(),
        context: String = "",
        actorId: String? = null,
        timeoutMs: Long = 120_000L
    ): String? {
        // 安全检查：频率限制（按 sessionId × actorId 复合 key）
        val quotaKey = QuotaKey(sessionId, actorId)
        val policyResult = checkPolicy(quotaKey, question)
        if (policyResult != null) {
            Log.w(TAG, "安全策略拒绝: $policyResult")
            return null
        }

        // 安全检查：问题长度限制（防止 Agent 生成超长问题）
        val sanitizedQuestion = question.take(MAX_INPUT_LENGTH).trim()
        if (sanitizedQuestion.isEmpty()) {
            Log.w(TAG, "问题为空，拒绝请求")
            return null
        }

        val requestId = UUID.randomUUID().toString()
        val request = HumanAssistRequest(
            id = requestId,
            sessionId = sessionId,
            reason = reason,
            question = sanitizedQuestion,
            options = options,
            context = context
        )

        // 记录请求
        sessionAskCount[quotaKey] = (sessionAskCount[quotaKey] ?: 0) + 1
        sessionLastAskTime[quotaKey] = System.currentTimeMillis()
        sessionToRequestIds.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }.add(requestId)

        Log.i(TAG, "发出人工协助请求: reason=$reason, question=${sanitizedQuestion.take(50)}, timeout=${timeoutMs}ms")

        // 挂起等待用户响应
        val response = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                pendingCallbacks[requestId] = { resp ->
                    continuation.resume(resp)
                }

                // 入队：如果有活跃请求则排队，否则直接 emit
                enqueueOrEmit(request, timeoutMs)

                continuation.invokeOnCancellation {
                    pendingCallbacks.remove(requestId)
                    removeRequestIdFromSession(sessionId, requestId)
                    // 如果此请求是活跃请求，需要 dequeue 下一个
                    if (activeRequestId == requestId) {
                        activeRequestId = null
                        dequeueAndEmitNext()
                    } else {
                        // 如果在队列中，移除
                        pendingQueue.removeAll { it.request.id == requestId }
                    }
                    Log.d(TAG, "请求被取消: $requestId")
                }
            }
        }

        // 请求完成（响应/超时/取消），清理并 dequeue 下一个
        pendingCallbacks.remove(requestId)
        removeRequestIdFromSession(sessionId, requestId)

        // 标记活跃请求已完成
        if (activeRequestId == requestId) {
            activeRequestId = null
            dequeueAndEmitNext()
        }

        if (response == null) {
            Log.w(TAG, "用户响应超时: $requestId")
            return null
        }

        if (response.dismissed) {
            Log.d(TAG, "用户关闭了弹窗: $requestId")
            return null
        }

        Log.i(TAG, "收到用户响应: ${response.userInput.take(100)}")
        return response.userInput
    }

    /**
     * 将请求入队或直接 emit。
     * 如果当前没有活跃请求，直接 emit 到 SharedFlow；
     * 否则加入排队队列等待。
     */
    private fun enqueueOrEmit(request: HumanAssistRequest, timeoutMs: Long) {
        if (activeRequestId == null) {
            // 无活跃请求，直接 emit
            activeRequestId = request.id
            if (!_requestFlow.tryEmit(request)) {
                Log.w(TAG, "requestFlow.tryEmit 失败，可能 Overlay 未订阅: ${request.id}")
            }
        } else {
            // 有活跃请求，入队等待
            pendingQueue.add(QueuedRequest(request, timeoutMs))
            Log.d(TAG, "请求排队等待: ${request.id}, 队列长度=${pendingQueue.size}")
        }
    }

    /**
     * 从队列取出下一个请求并 emit。
     * 在活跃请求完成（响应/超时/取消）后调用。
     */
    private fun dequeueAndEmitNext() {
        val next = pendingQueue.poll()
        if (next != null) {
            activeRequestId = next.request.id
            Log.d(TAG, "dequeue 下一个请求: ${next.request.id}, 剩余队列=${pendingQueue.size}")
            if (!_requestFlow.tryEmit(next.request)) {
                Log.w(TAG, "requestFlow.tryEmit 失败，可能 Overlay 未订阅: ${next.request.id}")
                // emit 失败时，让该请求也超时返回 null
                val callback = pendingCallbacks.remove(next.request.id)
                if (callback != null) {
                    callback(HumanAssistResponse(
                        requestId = next.request.id,
                        userInput = "",
                        dismissed = true
                    ))
                }
                // 继续尝试下一个
                activeRequestId = null
                dequeueAndEmitNext()
            }
        }
    }

    /**
     * 提交用户响应（Overlay Service 调用）
     *
     * 安全校验：长度限制、控制字符过滤、内容净化
     */
    fun submitResponse(response: HumanAssistResponse) {
        val callback = pendingCallbacks[response.requestId]
        if (callback == null) {
            Log.w(TAG, "未找到对应请求: ${response.requestId}")
            return
        }

        // 安全校验：净化用户输入
        val sanitized = sanitizeInput(response.userInput)
        if (sanitized == null) {
            Log.w(TAG, "用户输入被安全策略拒绝: requestId=${response.requestId}")
            // 返回一个 dismissed 响应，让调用方知道输入无效
            callback(HumanAssistResponse(
                requestId = response.requestId,
                userInput = "",
                dismissed = true
            ))
            return
        }

        // 使用净化后的输入
        callback(response.copy(userInput = sanitized))
    }

    /**
     * 净化用户输入
     *
     * @return 净化后的文本，如果输入被拒绝则返回 null
     */
    private fun sanitizeInput(input: String): String? {
        // 1. 长度限制
        if (input.length > MAX_INPUT_LENGTH) {
            Log.w(TAG, "用户输入超长: ${input.length} > $MAX_INPUT_LENGTH")
            return input.take(MAX_INPUT_LENGTH)
        }

        // 2. 过滤控制字符（保留 \n 和 \t）
        val cleaned = input.replace(CONTROL_CHAR_REGEX, "")

        // 3. 去除首尾空白
        val trimmed = cleaned.trim()

        // 4. 空输入检查
        if (trimmed.isEmpty()) {
            Log.w(TAG, "用户输入为空（净化后）")
            return null
        }

        return trimmed
    }

    /**
     * 从 sessionId → requestId 映射中移除指定 requestId
     */
    private fun removeRequestIdFromSession(sessionId: String, requestId: String) {
        val ids = sessionToRequestIds[sessionId]
        ids?.remove(requestId)
        if (ids.isNullOrEmpty()) {
            sessionToRequestIds.remove(sessionId)
        }
    }

    /**
     * 安全策略检查
     * @return 拒绝原因，null 表示通过
     */
    private fun checkPolicy(quotaKey: QuotaKey, question: String): String? {
        // 频率限制
        val count = sessionAskCount[quotaKey] ?: 0
        if (count >= MAX_ASKS_PER_SESSION) {
            return "已达到单任务最大请求次数 ($MAX_ASKS_PER_SESSION)"
        }

        // 间隔限制
        val lastTime = sessionLastAskTime[quotaKey] ?: 0
        val elapsed = System.currentTimeMillis() - lastTime
        if (lastTime > 0 && elapsed < MIN_INTERVAL_MS) {
            return "请求过于频繁，距上次请求仅 ${elapsed / 1000}s（最小间隔 ${MIN_INTERVAL_MS / 1000}s）"
        }

        // 禁止敏感词
        val lowerQuestion = question.lowercase()
        for (keyword in FORBIDDEN_KEYWORDS) {
            if (lowerQuestion.contains(keyword)) {
                return "问题包含敏感词「$keyword」，禁止向用户询问"
            }
        }

        return null
    }

    /**
     * 重置会话状态（会话结束时调用）
     */
    fun resetSession(sessionId: String) {
        // 修复历史：之前 key 就是 sessionId，一行 remove 即可。
        // 现 key 是 (sessionId, actorId)，需遍历清空该 sessionId 下的所有 actor 配额。
        sessionAskCount.keys.removeAll { it.sessionId == sessionId }
        sessionLastAskTime.keys.removeAll { it.sessionId == sessionId }

        // 精确清理：通过 sessionId → requestId 映射移除该会话的所有待处理回调
        val requestIds = sessionToRequestIds.remove(sessionId)
        if (requestIds != null) {
            for (requestId in requestIds) {
                val callback = pendingCallbacks.remove(requestId)
                if (callback != null) {
                    // resume 挂起的 continuation，防止 askUser() 永久挂起
                    callback(HumanAssistResponse(
                        requestId = requestId,
                        userInput = "",
                        dismissed = true
                    ))
                }
                // 如果是活跃请求，需要 dequeue 下一个
                if (activeRequestId == requestId) {
                    activeRequestId = null
                    dequeueAndEmitNext()
                }
                // 从排队队列中移除该会话的请求
                pendingQueue.removeAll { it.request.sessionId == sessionId }
            }
            if (requestIds.isNotEmpty()) {
                Log.d(TAG, "清理会话 $sessionId 的 ${requestIds.size} 个待处理请求")
            }
        }
    }

    /**
     * 检查是否有待处理请求
     */
    fun hasPendingRequest(): Boolean = pendingCallbacks.isNotEmpty()

    /**
     * 当前排队等待的请求数量（不含活跃请求）。
     * 供 Overlay 显示"还有 N 个问题等待回答"提示。
     */
    val pendingQueueSize: Int get() = pendingQueue.size
}
