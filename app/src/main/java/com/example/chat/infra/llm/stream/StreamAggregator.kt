package com.example.chat.infra.llm.stream

import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.Choice
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.protocol.Usage
import java.util.UUID

/**
 * 把多个 [StreamDelta] 累加成完整的 [ChatCompletionResponse]
 *
 * 输出字段语义与非流式 `complete()` 完全对齐——这样上层 LLMCaller
 * 在拿到响应后的所有处理（cleanRawContent / reasoning token / 截断检测
 * / tool_calls 调度）都不用区分流式与非流式。
 *
 * **非线程安全**：单次 streamComplete 调用内部使用，不要跨协程共享。
 */
class StreamAggregator {
    private val contentSb = StringBuilder()
    private val reasoningSb = StringBuilder()
    // 按 index 聚合工具调用片段（多工具时同时存在多个 index）
    private val toolCallsByIndex = linkedMapOf<Int, MutableToolCall>()
    private var finishReason: String? = null
    private var usage: Usage? = null

    /** 已累计的 content；用于流式期间外部读取（UI 显示用）。 */
    val currentContent: String get() = contentSb.toString()
    /** 已累计的 reasoning；用于流式期间外部读取。 */
    val currentReasoning: String get() = reasoningSb.toString()

    fun apply(delta: StreamDelta) {
        when (delta) {
            is StreamDelta.Content -> contentSb.append(delta.text)
            is StreamDelta.Reasoning -> reasoningSb.append(delta.text)
            is StreamDelta.ToolCallFragment -> {
                val slot = toolCallsByIndex.getOrPut(delta.index) { MutableToolCall() }
                if (!delta.id.isNullOrEmpty()) slot.id = delta.id
                if (!delta.name.isNullOrEmpty()) slot.name = delta.name
                if (!delta.argsFragment.isNullOrEmpty()) slot.argsBuilder.append(delta.argsFragment)
            }
            is StreamDelta.Finish -> {
                if (delta.reason != null) finishReason = delta.reason
                if (delta.usage != null) usage = delta.usage
            }
        }
    }

    /**
     * 把内部状态打包为完整 [ChatCompletionResponse]
     *
     * - 若服务端只在结束帧给出 usage，使用该值
     * - 若全程没给 usage（少数 provider），回填零值结构占位，避免上层 NPE
     * - finishReason 没拿到时默认 "stop"（与 OpenAI 非流式语义一致）
     */
    fun finalize(model: String): ChatCompletionResponse {
        val toolCalls = toolCallsByIndex.values
            .mapNotNull { it.toToolCallOrNull() }
            .takeIf { it.isNotEmpty() }

        val message = APIMessage(
            role = "assistant",
            content = contentSb.toString(),
            toolCalls = toolCalls
        )
        val choice = Choice(
            index = 0,
            message = message,
            finishReason = finishReason ?: "stop",
            toolCalls = toolCalls
        )
        return ChatCompletionResponse(
            id = "stream-${UUID.randomUUID()}",
            created = System.currentTimeMillis() / 1000,
            model = model,
            choices = listOf(choice),
            usage = usage ?: Usage()
        )
    }

    private class MutableToolCall {
        var id: String? = null
        var name: String? = null
        val argsBuilder = StringBuilder()

        fun toToolCallOrNull(): ToolCall? {
            val fnName = name ?: return null
            return ToolCall(
                id = id ?: "tool_${UUID.randomUUID()}",
                type = "function",
                function = ToolCallFunction(
                    name = fnName,
                    arguments = argsBuilder.toString().ifEmpty { "{}" }
                )
            )
        }
    }
}
