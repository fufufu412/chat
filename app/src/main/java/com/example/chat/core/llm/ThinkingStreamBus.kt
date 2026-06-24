package com.example.chat.core.llm

import com.example.chat.infra.llm.stream.StreamDelta
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 思考流事件总线
 *
 * 把 LLM 流式调用过程中产生的增量事件，按 messageId 广播给 UI 层
 * （TypingMessageViewHolder 的"终端"区域）。
 *
 * 设计要点：
 * - SharedFlow + extraBufferCapacity，丢字风险小、不阻塞 LLM 主流
 * - 事件携带 messageId；UI 端按当前 typing 消息过滤，避免历史消息收到迟到 chunk
 * - 不持有 UI 引用，纯单向广播
 */
@Singleton
class ThinkingStreamBus @Inject constructor() {

    sealed class Event {
        abstract val messageId: String
        /** reasoning_content 增量（推理模型） */
        data class ReasoningChunk(override val messageId: String, val text: String) : Event()
        /** assistant content 增量（最终回复正在生成的片段；UI 仅显示在终端，不进消息列表） */
        data class ContentChunk(override val messageId: String, val text: String) : Event()
        /** 工具调用片段：name 在首帧、argsFragment 持续追加；UI 仅做"工具名 + 参数累计字节数"展示 */
        data class ToolCallProgress(
            override val messageId: String,
            val index: Int,
            val name: String?,
            val argsFragment: String?
        ) : Event()
        /** 一轮 LLM 调用结束（聚合完成） */
        data class Done(override val messageId: String, val finishReason: String?) : Event()
        /** 流式调用异常 */
        data class Error(override val messageId: String, val message: String) : Event()
        /** ReAct 工具事件（已在 wrappedCallback 中处理；本通道暂留备用，当前未发射） */
        data class ToolEvent(override val messageId: String, val text: String, val isError: Boolean) : Event()
    }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 256)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    /** 把 StreamDelta 映射到 Event 并广播；messageId 为空时忽略。 */
    fun emitDelta(messageId: String?, delta: StreamDelta) {
        if (messageId.isNullOrEmpty()) return
        when (delta) {
            is StreamDelta.Reasoning -> _events.tryEmit(Event.ReasoningChunk(messageId, delta.text))
            is StreamDelta.Content -> _events.tryEmit(Event.ContentChunk(messageId, delta.text))
            is StreamDelta.ToolCallFragment -> _events.tryEmit(
                Event.ToolCallProgress(messageId, delta.index, delta.name, delta.argsFragment)
            )
            is StreamDelta.Finish -> _events.tryEmit(Event.Done(messageId, delta.reason))
        }
    }

    fun emitError(messageId: String?, message: String) {
        if (messageId.isNullOrEmpty()) return
        _events.tryEmit(Event.Error(messageId, message))
    }
}
