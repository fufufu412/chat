package com.example.chat.infra.event

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 上下文使用率事件总线。
 *
 * 由 [com.example.chat.core.agent.react.ReactRunner] 在每次 LLM 调用后 emit，
 * UI 层（设置页 / 聊天页）订阅后更新使用率进度条。
 *
 * 设计要点：
 * - 使用 SharedFlow 而非 StateFlow：避免新订阅者立即收到"上次"的值导致误显
 * - replay=0：不缓存历史事件，新订阅者只会收到订阅后的事件
 * - extraBufferCapacity=8：主循环最多 25 步，UI 来不及消费时丢弃旧事件
 */
@Singleton
class ContextUsageBus @Inject constructor() {
    data class Snapshot(
        /** 当前 prompt token 估算（基于 ContextWindowGuard.estimateMessageTokens） */
        val currentTokens: Int,
        /** 当前模型上下文窗口大小 */
        val contextWindow: Int,
        /** 当前阈值（thresholdTokens） */
        val thresholdTokens: Int,
        /** 本轮是否触发了压缩 */
        val didCompress: Boolean
    ) {
        /** 使用率百分比（0~100） */
        val usagePercent: Int
            get() = if (thresholdTokens > 0) {
                ((currentTokens.toFloat() / thresholdTokens) * 100).toInt().coerceIn(0, 100)
            } else 0
    }

    private val _events = MutableSharedFlow<Snapshot>(
        replay = 0,
        extraBufferCapacity = 8
    )
    val events: SharedFlow<Snapshot> = _events.asSharedFlow()

    /**
     * 发送使用率快照（非阻塞；buffer 满时丢弃旧事件）。
     */
    fun emit(snapshot: Snapshot) {
        _events.tryEmit(snapshot)
    }
}
