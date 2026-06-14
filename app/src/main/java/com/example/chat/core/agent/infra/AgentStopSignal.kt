package com.example.chat.core.agent.infra

import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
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

    // replay=1 + DROP_OLDEST：保证新订阅者立即收到最近一个停止信号，
    // 避免 ChatViewModel 短暂断连/App 切后台时信号被丢弃
    private val _stopFlow = MutableSharedFlow<Unit>(
        replay = 1,
        extraBufferCapacity = 0,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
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

    // 上次真正发出 stop 信号的时间戳，用于去抖：
    // 长按音量键会持续触发 requestStop，原实现仅在冷却期(1500ms)内
    // 阻止短促重发，长按 2s 仍会发 3 次 stop 干扰协程。
    // 修复后：即使冷却期已过，距上次 stop 信号 < DEBOUNCE_MS 也会去抖。
    @Volatile
    private var lastEmittedAt: Long = 0L
    private const val DEBOUNCE_MS = 500L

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
        // 去抖：距上次实际发出的 stop 信号 < DEBOUNCE_MS 视为重复按键，忽略
        val now = System.currentTimeMillis()
        if (now - lastEmittedAt < DEBOUNCE_MS) {
            Log.d(TAG, "Debounced stop request (${now - lastEmittedAt}ms < ${DEBOUNCE_MS}ms)")
            return false
        }
        lastEmittedAt = now
        val emitResult = _stopFlow.tryEmit(Unit)
        Log.d(TAG, "Stop signal emitted (agent running for ${elapsed}ms), tryEmit result=$emitResult")
        return true
    }
}
