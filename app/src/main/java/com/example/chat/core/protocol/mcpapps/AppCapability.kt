package com.example.chat.core.protocol.mcpapps

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * MCP App 实例的权限凭证（Phase 1 A-2，阶段 6 Layer 5 升级）
 *
 * 每个 MCP App 实例（一个 WebView + 一个 Bridge）启动时由 Host 颁发一个 capability，
 * 描述该实例允许调用的 JSON-RPC method 与本地 tool。Bridge 在 [MCPAppsBridge.postMessage]
 * 入口处与 [MCPAppsBridge.handleToolsCall] 中进行校验，未授权请求被立即拒绝。
 *
 * 阶段 6 升级：
 * - 短期 Token：默认 TTL 由 30min 缩短为 5min，通过 refresh() 续期
 * - 参数签名：新增 [allowedToolArgs] 字段 + [ParamRule] 约束集合，
 *   handleToolsCall 在调用前校验工具参数是否在约束范围内
 *
 * 设计原则：
 * - Bridge 实例本身就是 trust boundary（外部无法在同进程内伪造 @JavascriptInterface 调用），
 *   因此 capability 使用简单 UUID 标识，无需 HMAC 签名（避免过度设计）
 * - TTL 作为 WebView 销毁之外的兜底防线
 * - [allowedMethods] 默认覆盖 [MCPAppsProtocol] 所有常量，向后兼容现有 HTML
 * - [allowedTools] 为 null 时表示不限制 tool（向后兼容），非 null 时严格白名单
 *
 * 调用方契约：
 * - 创建 MCP App 实例（WebView）时调用 [AppCapabilityIssuer.issue] 颁发 capability
 * - 销毁 MCP App 实例时调用 [AppCapabilityIssuer.revoke] 立即作废
 * - 前端可调用 `ui/refresh-capability` 触发 refresh
 * - `purgeExpired` 作为可选的 GC 兜底，通常不需要主动调用
 */
data class AppCapability(
    /** capability 唯一标识（UUID 字符串），用于 issuer 内部索引 */
    val token: String,
    /** 对应 MCP Apps Renderer 的 instanceId */
    val appInstanceId: String,
    /** MCP server id */
    val serverId: String,
    /** MCP App 资源 URI（如 ui://local/schedule-app） */
    val uiUri: String,
    /** 允许的 JSON-RPC method 集合 */
    val allowedMethods: Set<String>,
    /** 允许的本地 tool 集合；null 表示不限制 */
    val allowedTools: Set<String>?,
    /**
     * 阶段 6：参数约束集合
     * map[toolName] = map[paramName] = list-of-constraints
     * 例：Map("createOneTimeReminder" to Map("triggerTime" to listOf(ParamRule.MaxLength(30))))
     */
    val allowedToolArgs: Map<String, Map<String, List<ParamRule>>> = emptyMap(),
    /** 颁发时间（毫秒） */
    val issuedAtMs: Long,
    /** 过期时间（毫秒） */
    val expiresAtMs: Long,
) {
    /**
     * capability 是否在指定时刻有效（未过期）
     *
     * @param nowMs 当前时间（毫秒），默认 [System.currentTimeMillis]
     */
    fun isValid(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < expiresAtMs
}

/**
 * 阶段 6 Layer 5：参数约束规则
 * 用于 handleToolsCall 校验前验证工具参数是否合法。
 */
sealed class ParamRule {
    /** 字符串最大长度 */
    data class MaxLength(val max: Int) : ParamRule()
    /** 数字/时间戳最大值 */
    data class MaxValue(val max: Long) : ParamRule()
    /** 数字/时间戳最小值 */
    data class MinValue(val min: Long) : ParamRule()
    /** 字符串必须匹配的正则 */
    data class Pattern(val regex: Regex) : ParamRule()
    /** 字符串必须在可选列表中 */
    data class AllowedValues(val values: Set<String>) : ParamRule()
}

/**
 * Capability 颁发器（Phase 1 A-2，阶段 6 Layer 5 升级）
 *
 * 集中管理所有活跃 capability，支撑以下场景：
 * - [issue]：每次创建 MCP App 实例（WebView）时颁发
 * - [isValid] / [isMethodAllowed] / [isToolAllowed]：Bridge 入口处校验
 * - [validateToolArgs]：handleToolsCall 前参数范围校验
 * - [refresh]：前端接近过期时续期（透明续期，不自增 TTL 计数）
 * - [invalidate]：服务端发现异常时强制失效
 * - [revoke]：MCP App 实例销毁时立即作废
 * - [purgeExpired]：可选 GC 兜底，清理过期条目
 *
 * 线程安全：内部使用 [ConcurrentHashMap]，所有操作可并发调用。
 */
class AppCapabilityIssuer(
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val refreshTtlMs: Long = REFRESH_TTL_MS,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) {
    companion object {
        /**
         * 默认颁发 TTL：5 分钟（阶段 6 从 30min 缩短为 5min）
         * reason：30min 窗口太长，攻击面大；5min + refresh 机制兼顾安全与可用性
         */
        const val DEFAULT_TTL_MS: Long = 5 * 60 * 1000L

        /** 刷新 TTL：每次 refresh 续 5 分钟，不累积 */
        const val REFRESH_TTL_MS: Long = 5 * 60 * 1000L

        /**
         * 默认允许的 JSON-RPC method 集合，覆盖现有 [MCPAppsProtocol] 所有常量。
         * 向后兼容：现有 5 个 mcp-apps HTML 在该白名单下行为不变。
         */
        val DEFAULT_ALLOWED_METHODS: Set<String> = setOf(
            MCPAppsProtocol.METHOD_UI_INITIALIZE,
            MCPAppsProtocol.METHOD_TOOLS_CALL,
            MCPAppsProtocol.METHOD_UI_MESSAGE,
            MCPAppsProtocol.METHOD_UI_OPEN_LINK,
            MCPAppsProtocol.METHOD_UI_REQUEST_DISPLAY_MODE,
            MCPAppsProtocol.METHOD_UI_DOWNLOAD_FILE,
            MCPAppsProtocol.METHOD_UI_UPDATE_MODEL_CONTEXT,
            MCPAppsProtocol.METHOD_NOTIFICATIONS_MESSAGE,
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_INITIALIZED,
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_SIZE_CHANGED,
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_SANDBOX_READY,
            MCPAppsProtocol.METHOD_UI_NOTIFICATIONS_TOOL_RESULT,
            MCPAppsProtocol.METHOD_APP_READY,
            // 阶段 6: 允许刷新 capability
            MCPAppsProtocol.METHOD_UI_REFRESH_CAPABILITY,
        )
    }

    // token -> capability 的活跃映射
    // 删除条目即代表 capability 立即失效；保留引用 → capability 保持有效
    private val active = ConcurrentHashMap<String, AppCapability>()

    /**
     * 颁发新 capability，并自动注册到活跃映射
     *
     * @param serverId MCP server id
     * @param uiUri MCP App 资源 URI
     * @param instanceId MCP App 实例 id（通常为 Renderer.allocateInstanceId()）
     * @param allowedMethods 允许的 JSON-RPC method 集合，默认 [DEFAULT_ALLOWED_METHODS]
     * @param allowedTools 允许的本地 tool 集合；null 表示不限制（向后兼容）
     * @param allowedToolArgs 参数约束（阶段 6）；默认空 = 不限制
     * @return 颁发的 capability
     */
    fun issue(
        serverId: String,
        uiUri: String,
        instanceId: String,
        allowedMethods: Set<String> = DEFAULT_ALLOWED_METHODS,
        allowedTools: Set<String>? = null,
        allowedToolArgs: Map<String, Map<String, List<ParamRule>>> = emptyMap(),
    ): AppCapability {
        val now = nowProvider()
        val cap = AppCapability(
            token = UUID.randomUUID().toString(),
            appInstanceId = instanceId,
            serverId = serverId,
            uiUri = uiUri,
            allowedMethods = allowedMethods,
            allowedTools = allowedTools,
            allowedToolArgs = allowedToolArgs,
            issuedAtMs = now,
            expiresAtMs = now + defaultTtlMs,
        )
        active[cap.token] = cap
        return cap
    }

    /**
     * 刷新 capability：颁发新 token，旧 token 立即失效。
     * 与 [issue] 区别：保留原 token 的所有身份信息（instanceId/serverId/uiUri/权限），
     * 仅更新 token 字符串 + 过期时间。不累积 TTL（避免无限续期）。
     *
     * @param oldToken 旧 token
     * @return 新 capability；null = 旧 token 不存在/已过期（refresh 失败）
     */
    fun refresh(oldToken: String): AppCapability? {
        val old = active[oldToken] ?: return null
        if (!old.isValid(nowProvider())) {
            active.remove(oldToken)
            return null
        }
        // 保留身份 + 权限，换新 token + 续期
        val now = nowProvider()
        val newCap = old.copy(
            token = UUID.randomUUID().toString(),
            issuedAtMs = now,
            expiresAtMs = now + refreshTtlMs,
        )
        active.remove(oldToken)
        active[newCap.token] = newCap
        return newCap
    }

    /**
     * 服务端强制失效（安全事件 / 速率异常时调用）
     * 不同于 [revoke]（实例销毁），invalidate 保留计数信息供审计。
     * 幂等。
     */
    fun invalidate(token: String) {
        active.remove(token)
    }

    /**
     * 检查 capability 是否有效（token 存在且未过期）
     */
    fun isValid(token: String): Boolean {
        val cap = active[token] ?: return false
        return cap.isValid(nowProvider())
    }

    /**
     * 检查指定 method 是否被 capability 允许
     *
     * 返回 false 的三种情况：
     * - token 不存在（已 revoke 或从未 issue）
     * - 已过期
     * - method 不在 [AppCapability.allowedMethods] 白名单中
     */
    fun isMethodAllowed(token: String, method: String): Boolean {
        val cap = active[token] ?: return false
        if (!cap.isValid(nowProvider())) return false
        return method in cap.allowedMethods
    }

    /**
     * 检查指定 tool 是否被 capability 允许
     *
     * [AppCapability.allowedTools] 为 null 时返回 true（向后兼容：默认不限制）
     */
    fun isToolAllowed(token: String, toolName: String): Boolean {
        val cap = active[token] ?: return false
        if (!cap.isValid(nowProvider())) return false
        return cap.allowedTools == null || toolName in cap.allowedTools
    }

    /**
     * 阶段 6：校验工具参数是否在参数约束范围内
     *
     * @param token capability token
     * @param toolName 工具名
     * @param arguments 参数 map
     * @return 空 map = 全部通过；非空 = paramName -> 失败原因
     */
    fun validateToolArgs(
        token: String,
        toolName: String,
        arguments: Map<String, Any?>,
    ): Map<String, String> {
        val cap = active[token] ?: return mapOf("_capability" to "capability not found")
        if (!cap.isValid(nowProvider())) return mapOf("_capability" to "capability expired")
        val toolRules = cap.allowedToolArgs[toolName] ?: return emptyMap()

        val violations = mutableMapOf<String, String>()
        for ((paramName, rules) in toolRules) {
            val value = arguments[paramName] ?: continue
            for (rule in rules) {
                val err = validateSingleParam(paramName, value, rule) ?: continue
                violations[paramName] = err
                break // 一个字段只返回第一个违规
            }
        }
        return violations
    }

    private fun validateSingleParam(name: String, value: Any, rule: ParamRule): String? {
        return when (rule) {
            is ParamRule.MaxLength -> {
                val s = value.toString()
                if (s.length > rule.max) "${name} 长度 ${s.length} > 上限 ${rule.max}" else null
            }
            is ParamRule.MaxValue -> {
                val n = (value as? Number)?.toLong() ?: return null
                if (n > rule.max) "${name} 值 $n > 上限 ${rule.max}" else null
            }
            is ParamRule.MinValue -> {
                val n = (value as? Number)?.toLong() ?: return null
                if (n < rule.min) "${name} 值 $n < 下限 ${rule.min}" else null
            }
            is ParamRule.Pattern -> {
                val s = value.toString()
                if (!rule.regex.matches(s)) "${name} 不匹配要求格式" else null
            }
            is ParamRule.AllowedValues -> {
                if (value !in rule.values) "${name} 不允许的值: $value" else null
            }
        }
    }

    /**
     * 主动失效 capability（MCP App 实例销毁时调用）
     *
     * 幂等：重复 revoke 不会抛异常
     */
    fun revoke(token: String) {
        active.remove(token)
    }

    /**
     * 清理所有过期 capability（可选 GC 兜底）
     *
     * 通常不需要主动调用：[revoke] 在 WebView 销毁时已主动失效；
     * 仅在 issuer 长期存活（如多 Renderer 共享）时用于防内存泄漏
     */
    fun purgeExpired() {
        val now = nowProvider()
        active.entries.removeIf { (_, cap) -> cap.expiresAtMs <= now }
    }

    /** 当前活跃 capability 数量（用于测试和调试） */
    val activeCount: Int get() = active.size
}
