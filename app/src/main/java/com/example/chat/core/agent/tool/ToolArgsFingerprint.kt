package com.example.chat.core.agent.tool

import java.security.MessageDigest

/**
 * 工具调用参数指纹。
 *
 * 设计目标：让"语义相同的两次调用"产生相同的指纹，用于在熔断器中识别
 * 病态重复（同一工具 + 同一参数 连续失败）。
 *
 * 规范化策略：
 * - Map：key 排序、过滤无意义字段（timestamp/requestId/...）、递归规范化 value
 * - List：保留顺序，递归规范化元素
 * - String：trim
 * - Number/Boolean/null：原样
 *
 * 最终用 SHA-1 取前 16 个 hex 字符（64-bit 抗碰撞足够）。
 */
object ToolArgsFingerprint {

    /** 不影响语义的字段，参与指纹计算时过滤掉 */
    private val IGNORED_KEYS = setOf(
        "timestamp", "ts", "requestId", "request_id", "traceId", "trace_id",
        "nonce", "callId", "call_id", "_meta"
    )

    /** 为空参数预留的稳定指纹（避免空 args 产生不同哈希） */
    private const val EMPTY_FINGERPRINT = "EMPTY"

    /**
     * 计算指纹。
     *
     * @return 16 字符 hex；空参数返回 "EMPTY"
     */
    fun compute(args: Map<String, Any?>): String {
        if (args.isEmpty()) return EMPTY_FINGERPRINT
        val normalized = normalize(args) ?: return EMPTY_FINGERPRINT
        val canonical = serialize(normalized)
        return sha1Hex(canonical).take(16)
    }

    /**
     * 产出一个人类可读的参数摘要（仅用于反思文本展示）。
     * 截断每个 value 到 60 字符内。
     */
    fun summarize(args: Map<String, Any?>, maxChars: Int = 120): String {
        if (args.isEmpty()) return "{}"
        val sb = StringBuilder("{")
        val filtered = args.filterKeys { it !in IGNORED_KEYS }
        filtered.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) sb.append(", ")
            val valStr = v?.toString()?.replace("\n", " ")?.take(60).orEmpty()
            sb.append(k).append("=").append(valStr)
            if (sb.length > maxChars) return sb.take(maxChars - 3).toString() + "...}"
        }
        sb.append("}")
        return sb.toString()
    }

    // ─────────────────── 内部 ───────────────────

    private fun normalize(value: Any?): Any? = when (value) {
        null -> null
        is Map<*, *> -> {
            val sorted = sortedMapOf<String, Any?>()
            value.entries.forEach { (k, v) ->
                val key = k?.toString() ?: return@forEach
                if (key !in IGNORED_KEYS) sorted[key] = normalize(v)
            }
            sorted
        }
        is List<*> -> value.map { normalize(it) }
        is String -> value.trim()
        is Number, is Boolean -> value
        else -> value.toString()
    }

    private fun serialize(value: Any?): String = when (value) {
        null -> "null"
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (k, v) -> "$k:${serialize(v)}" }
        is List<*> -> value.joinToString(",", "[", "]") { serialize(it) }
        is String -> "\"${value.replace("\"", "\\\"")}\""
        else -> value.toString()
    }

    private fun sha1Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
