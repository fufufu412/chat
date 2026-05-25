package com.example.chat.core.agent.humanassist

import android.util.Log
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

    // 单任务最多请求次数
    private const val MAX_ASKS_PER_SESSION = 3
    // 两次请求最小间隔（毫秒）
    private const val MIN_INTERVAL_MS = 30_000L
    // 用户响应超时（毫秒）
    private const val USER_RESPONSE_TIMEOUT_MS = 120_000L

    private val _requestFlow = MutableSharedFlow<HumanAssistRequest>(extraBufferCapacity = 1)
    val requestFlow: SharedFlow<HumanAssistRequest> = _requestFlow.asSharedFlow()

    // 会话级计数器
    private val sessionAskCount = ConcurrentHashMap<String, Int>()
    private val sessionLastAskTime = ConcurrentHashMap<String, Long>()

    // 等待用户响应的回调
    private val pendingCallbacks = ConcurrentHashMap<String, (HumanAssistResponse) -> Unit>()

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
        context: String = ""
    ): String? {
        // 安全检查：频率限制
        val policyResult = checkPolicy(sessionId, question)
        if (policyResult != null) {
            Log.w(TAG, "安全策略拒绝: $policyResult")
            return null
        }

        val requestId = UUID.randomUUID().toString()
        val request = HumanAssistRequest(
            id = requestId,
            sessionId = sessionId,
            reason = reason,
            question = question,
            options = options,
            context = context
        )

        // 记录请求
        sessionAskCount[sessionId] = (sessionAskCount[sessionId] ?: 0) + 1
        sessionLastAskTime[sessionId] = System.currentTimeMillis()

        Log.i(TAG, "发出人工协助请求: reason=$reason, question=${question.take(50)}")

        // 挂起等待用户响应
        val response = withTimeoutOrNull(USER_RESPONSE_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                pendingCallbacks[requestId] = { resp ->
                    continuation.resume(resp)
                }

                // 发送请求到 Overlay
                _requestFlow.tryEmit(request)

                continuation.invokeOnCancellation {
                    pendingCallbacks.remove(requestId)
                    Log.d(TAG, "请求被取消: $requestId")
                }
            }
        }

        pendingCallbacks.remove(requestId)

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
     */
    fun submitResponse(response: HumanAssistResponse) {
        val callback = pendingCallbacks[response.requestId]
        if (callback != null) {
            callback(response)
        } else {
            Log.w(TAG, "未找到对应请求: ${response.requestId}")
        }
    }

    /**
     * 安全策略检查
     * @return 拒绝原因，null 表示通过
     */
    private fun checkPolicy(sessionId: String, question: String): String? {
        // 频率限制
        val count = sessionAskCount[sessionId] ?: 0
        if (count >= MAX_ASKS_PER_SESSION) {
            return "已达到单任务最大请求次数 ($MAX_ASKS_PER_SESSION)"
        }

        // 间隔限制
        val lastTime = sessionLastAskTime[sessionId] ?: 0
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
        sessionAskCount.remove(sessionId)
        sessionLastAskTime.remove(sessionId)
        // 取消该会话的所有待处理请求
        pendingCallbacks.entries.removeAll { (_, _) ->
            // 无法精确匹配 sessionId，由超时机制兜底
            false
        }
    }

    /**
     * 检查是否有待处理请求
     */
    fun hasPendingRequest(): Boolean = pendingCallbacks.isNotEmpty()
}
