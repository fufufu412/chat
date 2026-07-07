package com.example.chat.infra.llm.stream

import com.example.chat.core.protocol.Usage

/**
 * SSE 流式解析后的单个增量事件
 *
 * 由 [StreamChunkParser] 从一行 `data: {...}` JSON 中产出。
 * 多个 Delta 通过 [StreamAggregator] 聚合为完整 ChatCompletionResponse。
 */
sealed class StreamDelta {
    /** 普通 assistant content 增量 */
    data class Content(val text: String) : StreamDelta()

    /** 推理模型的 reasoning_content 增量（DeepSeek-Reasoner / Qwen QwQ 等） */
    data class Reasoning(val text: String) : StreamDelta()

    /**
     * 工具调用片段
     *
     * - index：服务端给的 tool_call 序号（多工具时会有不同 index）
     * - id：本次首帧时携带（后续帧通常为 null）
     * - name：本次首帧时携带（后续帧通常为 null）
     * - argsFragment：function.arguments 的 JSON 字符串片段（逐帧拼接才合法）
     */
    data class ToolCallFragment(
        val index: Int,
        val id: String?,
        val name: String?,
        val argsFragment: String?
    ) : StreamDelta()

    /** 流结束：携带 finishReason 和（如有）整段 usage */
    data class Finish(val reason: String?, val usage: Usage?) : StreamDelta()
}
