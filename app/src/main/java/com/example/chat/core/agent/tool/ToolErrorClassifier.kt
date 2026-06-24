package com.example.chat.core.agent.tool

import com.example.chat.core.error.AgentError

/**
 * 工具错误分类。
 *
 * 用于在熔断决策、反思生成时区分错误性质：
 * - TRANSIENT：临时性失败，框架级退避后可重试（网络抖动 / 5xx / 429）
 * - PERMISSION：权限拒绝（403 / Permission），重试无意义，立即上报
 * - SCHEMA：参数 schema 错误（400 / 参数非法），重试无意义，需换参
 * - NOT_FOUND：工具/资源不存在，重试无意义
 * - TIMEOUT：单步超时（视为可重试一次的临时失败，但严格计入指纹层）
 * - EMPTY：执行成功但无返回内容（连续 EMPTY 通常意味着语义不匹配，需换路）
 * - BUSINESS：业务返回 isError=true，模型自己判断
 * - UNKNOWN：兜底
 */
enum class ToolErrorCategory(val display: String, val retryable: Boolean) {
    TRANSIENT("网络/服务临时不可用", retryable = true),
    PERMISSION("权限/授权拒绝", retryable = false),
    SCHEMA("参数 schema 错误", retryable = false),
    NOT_FOUND("工具或资源不存在", retryable = false),
    TIMEOUT("执行超时", retryable = true),
    EMPTY("返回内容为空", retryable = false),
    BUSINESS("业务逻辑错误", retryable = false),
    UNKNOWN("未知错误", retryable = false);
}

/**
 * 把 [ToolExecuteResult] / [AgentError] / 异常 映射到 [ToolErrorCategory]。
 *
 * 优先级：exception 类型 > AgentError 类型 > result.text 前缀 > isEmpty > 兜底。
 */
object ToolErrorClassifier {

    /**
     * 完整分类入口。
     *
     * @param result 工具执行结果（可能为 null，比如抛异常前未生成 result）
     * @param exception 工具执行中抛出的异常（可能为 null）
     * @param classifiedError 已被 ErrorClassifier 分类过的 AgentError（可选，避免重复分类）
     */
    fun classify(
        result: ToolExecuteResult?,
        exception: Throwable? = null,
        classifiedError: AgentError? = null
    ): ToolErrorCategory {
        // 1. 已分类的 AgentError 优先
        classifiedError?.let { fromAgentError(it)?.let { c -> return c } }

        // 2. 原始 exception
        exception?.let { fromException(it)?.let { c -> return c } }

        // 3. result
        result ?: return ToolErrorCategory.UNKNOWN

        if (result.isError) return fromErrorText(result.text)
        if (result.isEmpty) return ToolErrorCategory.EMPTY
        // 成功但 text 前缀仍提示错误（旧路径 isError 漏标）
        if (looksLikeError(result.text)) return fromErrorText(result.text)
        return ToolErrorCategory.UNKNOWN
    }

    /** result 视为失败时使用 */
    fun classifyResult(result: ToolExecuteResult): ToolErrorCategory {
        return classify(result = result, exception = null, classifiedError = null)
    }

    fun isFailure(result: ToolExecuteResult): Boolean {
        return result.isError || result.isEmpty || looksLikeError(result.text)
    }

    // ─────────────────── 内部 ───────────────────

    private fun fromAgentError(error: AgentError): ToolErrorCategory? = when (error) {
        is AgentError.ToolError.NotFound -> ToolErrorCategory.NOT_FOUND
        is AgentError.ToolError.Permission -> ToolErrorCategory.PERMISSION
        is AgentError.ToolError.Timeout -> ToolErrorCategory.TIMEOUT
        is AgentError.ToolError.CircuitOpen -> ToolErrorCategory.BUSINESS
        is AgentError.ToolError.Execution -> ToolErrorCategory.BUSINESS
        is AgentError.ToolError.Cancelled -> ToolErrorCategory.UNKNOWN
        is AgentError.LLMError.Network -> ToolErrorCategory.TRANSIENT
        is AgentError.LLMError.RateLimit -> ToolErrorCategory.TRANSIENT
        is AgentError.LLMError.Server -> ToolErrorCategory.TRANSIENT
        is AgentError.LLMError.Timeout -> ToolErrorCategory.TIMEOUT
        else -> null
    }

    private fun fromException(e: Throwable): ToolErrorCategory? {
        // 不嗅探具体 throwable 子类（避免循环依赖），按消息粗判
        val msg = e.message?.lowercase().orEmpty()
        return when {
            "timeout" in msg || "timed out" in msg -> ToolErrorCategory.TIMEOUT
            "permission" in msg || "denied" in msg || "unauthorized" in msg -> ToolErrorCategory.PERMISSION
            "not found" in msg || "no such" in msg -> ToolErrorCategory.NOT_FOUND
            "connect" in msg || "network" in msg || "unreachable" in msg -> ToolErrorCategory.TRANSIENT
            "schema" in msg || "invalid argument" in msg || "bad request" in msg -> ToolErrorCategory.SCHEMA
            else -> null
        }
    }

    private fun fromErrorText(text: String): ToolErrorCategory {
        val t = text.lowercase()
        return when {
            "超时" in text || "timeout" in t -> ToolErrorCategory.TIMEOUT
            "需要授权" in text || "permission" in t || "授权" in text || "拒绝" in text -> ToolErrorCategory.PERMISSION
            "未找到" in text || "not found" in t || "不存在" in text -> ToolErrorCategory.NOT_FOUND
            "网络" in text || "连接" in text || "network" in t || "5xx" in t || "503" in t || "502" in t -> ToolErrorCategory.TRANSIENT
            "参数" in text || "schema" in t || "argument" in t || "400" in t -> ToolErrorCategory.SCHEMA
            "熔断" in text -> ToolErrorCategory.BUSINESS
            else -> ToolErrorCategory.BUSINESS
        }
    }

    private fun looksLikeError(text: String): Boolean {
        if (text.isBlank()) return false
        return text.startsWith("错误:") || text.startsWith("错误：") ||
            text.startsWith("Error:") || text.startsWith("[工具") ||
            text.startsWith("需要授权")
    }
}
