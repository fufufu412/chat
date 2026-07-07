package com.example.chat.core.protocol.mcpapps

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * MCP App 实例的权限凭证（Phase 1 A-2）
 *
 * 每个 MCP App 实例（一个 WebView + 一个 Bridge）启动时由 Host 颁发一个 capability，
 * 描述该实例允许调用的 JSON-RPC method 与本地 tool。Bridge 在 [MCPAppsBridge.postMessage]
 * 入口处与 [MCPAppsBridge.handleToolsCall] 中进行校验，未授权请求被立即拒绝。
 *
 * 设计原则：
 * - Bridge 实例本身就是 trust boundary（外部无法在同进程内伪造 @JavascriptInterface 调用），
 *   因此 capability 使用简单 UUID 标识，无需 HMAC 签名（避免过度设计）
 * - TTL 默认 30 分钟，作为 WebView 销毁之外的兜底防线
 * - [allowedMethods] 默认覆盖 [MCPAppsProtocol] 所有常量，向后兼容现有 HTML
 * - [allowedTools] 为 null 时表示不限制 tool（向后兼容），非 null 时严格白名单
 *
 * 调用方契约：
 * - 创建 MCP App 实例（WebView）时调用 [AppCapabilityIssuer.issue] 颁发 capability
 * - 销毁 MCP App 实例时调用 [AppCapabilityIssuer.revoke] 立即作废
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
 * Capability 颁发器（Phase 1 A-2）
 *
 * 集中管理所有活跃 capability，支撑以下场景：
 * - [issue]：每次创建 MCP App 实例（WebView）时颁发
 * - [isValid] / [isMethodAllowed] / [isToolAllowed]：Bridge 入口处校验
 * - [revoke]：MCP App 实例销毁时立即作废
 * - [purgeExpired]：可选 GC 兜底，清理过期条目
 *
 * 线程安全：内部使用 [ConcurrentHashMap]，所有操作可并发调用。
 */
class AppCapabilityIssuer(
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) {
    companion object {
        /** 默认 TTL：30 分钟（WebView 一般会话时长上限） */
        const val DEFAULT_TTL_MS: Long = 30 * 60 * 1000L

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
     * @return 颁发的 capability
     */
    fun issue(
        serverId: String,
        uiUri: String,
        instanceId: String,
        allowedMethods: Set<String> = DEFAULT_ALLOWED_METHODS,
        allowedTools: Set<String>? = null,
    ): AppCapability {
        val now = nowProvider()
        val cap = AppCapability(
            token = UUID.randomUUID().toString(),
            appInstanceId = instanceId,
            serverId = serverId,
            uiUri = uiUri,
            allowedMethods = allowedMethods,
            allowedTools = allowedTools,
            issuedAtMs = now,
            expiresAtMs = now + defaultTtlMs,
        )
        active[cap.token] = cap
        return cap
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
