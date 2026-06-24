package com.example.chat.infra.llm.stream

import com.example.chat.core.protocol.Usage
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * SSE 单行 JSON → 多个 [StreamDelta]
 *
 * 兼容三种 provider 风格：
 * - OpenAI / DeepSeek-Chat / Qwen 普通模型：delta.content
 * - DeepSeek-Reasoner / Qwen-QwQ：delta.reasoning_content（独立通道）
 * - 工具调用：delta.tool_calls[] 按 index 增量
 * - 结束：finish_reason 出现在 choices[0] 上；usage 出现在最后一帧 root
 *
 * 设计原则：
 * - 纯函数，无副作用，便于单测
 * - **完全 null-safe**：服务端经常下发 `"tool_calls": null` / `"usage": null` 等字段，
 *   Gson 的 `getAsJsonArray/getAsJsonObject` 遇到 JsonNull 会抛 ClassCastException，
 *   这里全部走 [asArrayOrNull] / [asObjectOrNull] 安全解构
 */
class StreamChunkParser(private val gson: Gson) {

    /**
     * 解析一行 SSE data 后的 JSON（**不含** `data: ` 前缀，**不含** `[DONE]`）
     *
     * @return 该行包含的所有增量事件。空行 / 无 choices / 解析失败均返回 empty。
     */
    fun parse(json: String): List<StreamDelta> {
        if (json.isBlank()) return emptyList()
        val root = try {
            gson.fromJson(json, JsonObject::class.java) ?: return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }

        val out = mutableListOf<StreamDelta>()
        val choices = root.get("choices").asArrayOrNull()
        val firstChoice = choices?.firstOrNull()?.asObjectOrNull()

        // 1. delta.reasoning_content / delta.content
        val delta = firstChoice?.get("delta").asObjectOrNull()
        if (delta != null) {
            val reasoning = delta.get("reasoning_content").asStringOrNull()
            if (!reasoning.isNullOrEmpty()) {
                out.add(StreamDelta.Reasoning(reasoning))
            }
            val content = delta.get("content").asStringOrNull()
            if (!content.isNullOrEmpty()) {
                out.add(StreamDelta.Content(content))
            }

            // 2. delta.tool_calls[]
            val toolCalls = delta.get("tool_calls").asArrayOrNull()
            if (toolCalls != null) {
                for (el in toolCalls) {
                    val o = el.asObjectOrNull() ?: continue
                    val index = o.get("index").asIntOr(0)
                    val id = o.get("id").asStringOrNull()
                    val fn = o.get("function").asObjectOrNull()
                    val name = fn?.get("name").asStringOrNull()
                    val argsFrag = fn?.get("arguments").asStringOrNull()
                    out.add(StreamDelta.ToolCallFragment(index, id, name, argsFrag))
                }
            }
        }

        // 3. finish_reason / usage（usage 可能在 root 上）
        val finishReason = firstChoice?.get("finish_reason").asStringOrNull()
        val usageElem = root.get("usage").asObjectOrNull()
        val usage = usageElem?.let {
            runCatching { gson.fromJson(it, Usage::class.java) }.getOrNull()
        }
        if (finishReason != null || usage != null) {
            out.add(StreamDelta.Finish(finishReason, usage))
        }

        return out
    }

    // ───────────── 安全解构辅助（避免 JsonNull cast 异常）─────────────

    private fun JsonElement?.asArrayOrNull(): JsonArray? =
        this?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonElement?.asObjectOrNull(): JsonObject? =
        this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonElement?.asStringOrNull(): String? =
        this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonElement?.asIntOr(default: Int): Int =
        this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: default
}
