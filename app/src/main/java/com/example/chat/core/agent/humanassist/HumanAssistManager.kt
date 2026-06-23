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
import kotlin.coroutines.resume

/**
 * 人工协助管理器
 *
 * 核心职责：
 * 1. 接收 Agent/FailureDetector 发出的协助请求
 * 2. 通过 SharedFlow 通知 Overlay Service 显示弹窗
 * 3. 等待用户输入并返回结果给调用方
 * 4. 安全策略：频率限制、禁止敏感词
 */
object HumanAssistManager {

    private const val TAG = "HumanAssistManager"

    // v4: 单任务最多请求次数从 3 提升到 5，长任务（多轮搜索+确认）需要更多交互
    private const val MAX_ASKS_PER_SESSION = 5
    // v4: 两次请求最小间隔从 30s 降到 15s，适应快节奏交互场景
    private const val MIN_INTERVAL_MS = 15_000L
    // 用户响应超时（毫秒），可通过设置页面动态调整
    var userResponseTimeoutMs: Long = 120_000L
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
     * @return 用户输入文本，超时或被拒绝返回 null
     */
    suspend fun askUser(
        sessionId: String,
        reason: AskUserReason,
        question: String,
        options: List<String> = emptyList(),
        context: String = "",
        actorId: String? = null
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

        Log.i(TAG, "发出人工协助请求: reason=$reason, question=${sanitizedQuestion.take(50)}")

        // 挂起等待用户响应
        val response = withTimeoutOrNull(userResponseTimeoutMs) {
            suspendCancellableCoroutine { continuation ->
                pendingCallbacks[requestId] = { resp ->
                    continuation.resume(resp)
                }

                // 发送请求到 Overlay；replay=1 + DROP_OLDEST 通常不会失败，但 tryEmit 返回 false 时记录告警便于排查
                if (!_requestFlow.tryEmit(request)) {
                    Log.w(TAG, "requestFlow.tryEmit 失败，可能 Overlay 未订阅: $requestId")
                }

                continuation.invokeOnCancellation {
                    pendingCallbacks.remove(requestId)
                    removeRequestIdFromSession(sessionId, requestId)
                    Log.d(TAG, "请求被取消: $requestId")
                }
            }
        }

        pendingCallbacks.remove(requestId)
        removeRequestIdFromSession(sessionId, requestId)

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
}
