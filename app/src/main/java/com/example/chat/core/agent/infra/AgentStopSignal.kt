package com.example.chat.core.agent.infra

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Agent 停止信号管理器（全局单例）
 *
 * 用于硬件按键（音量键）触发 Agent 执行取消。
 * 通过 SharedFlow 通知 ChatViewModel 调用 stopGeneration()。
 *
 * 只在 Agent 正在执行时消费音量键事件，否则不拦截。
 */
object AgentStopSignal {

    private const val TAG = "AgentStopSignal"

    /** Agent 启动后的冷却期（毫秒），防止意外按键立即取消刚启动的 Agent */
    private const val COOLDOWN_MS = 1500L

    private val _stopFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val stopFlow: SharedFlow<Unit> = _stopFlow.asSharedFlow()

    // 是否有 Agent 正在执行（由 ChatViewModel 维护）
    @Volatile
    var isAgentRunning: Boolean = false
        set(value) {
            Log.d(TAG, "isAgentRunning: $field -> $value")
            field = value
            if (value) {
                agentStartTime = System.currentTimeMillis()
            }
        }

    // Agent 开始执行的时间戳，用于冷却期判断
    @Volatile
    private var agentStartTime: Long = 0L

    /**
     * 请求停止 Agent 执行
     * @return true 表示信号已发出（有正在运行的 Agent），调用方应消费按键事件
     */
    fun requestStop(): Boolean {
        Log.d(TAG, "requestStop called: isAgentRunning=$isAgentRunning, agentStartTime=$agentStartTime")
        if (!isAgentRunning) {
            Log.d(TAG, "No agent running, ignoring stop request")
            return false
        }
        // 冷却期内忽略，防止发送消息瞬间的意外按键触发取消
        val elapsed = System.currentTimeMillis() - agentStartTime
        if (elapsed < COOLDOWN_MS) {
            Log.d(TAG, "In cooldown period (${elapsed}ms < ${COOLDOWN_MS}ms), ignoring stop request")
            return false
        }
        val emitResult = _stopFlow.tryEmit(Unit)
        Log.d(TAG, "Stop signal emitted (agent running for ${elapsed}ms), tryEmit result=$emitResult")
        return true
    }
}
