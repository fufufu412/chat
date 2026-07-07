package com.example.chat.core.agent.tool.artifact

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.core.protocol.InvokeResult
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer
import com.example.chat.core.protocol.local.LocalMCPServer
import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP App 拦截器：把 MCP ui:// 资源的工具调用产物转为 [ToolArtifact.McpAppArtifact]。
 *
 * 触发条件：[ToolExecuteResult.mcpAppUri] 非空（本地工具由 @ToolMethod 注解声明，远端由 _meta.ui.resourceUri 声明）。
 * serverId 表示"工具来自哪个 Server"（语义不污染），mcpAppUri 表示"是否触发 UI"。
 * UI URI 由 ToolExecutor 从工具元数据查得并放入 result.mcpAppUri，本拦截器直接消费。
 *
 * ## 去重机制
 * 同一个 session 内，同一个 `serverId + uiUri` 只创建一次 MCP App 卡片。
 * 后续同组合的工具调用，不创建新卡片，仅走侧信道推送 [notifyToolResult] 让已有面板消费。
 * 通过 [clearDedupKeys] 在 session 切换/销毁时清空去重记录。
 *
 * ## 侧信道推送
 * 无论 mcpAppUri 是否为空，只要同 serverId 下已有活跃 WebView，
 * 就将工具结果（CallToolResult { content, structuredContent }）推送给它们，
 * 让已有面板能据此更新 UI（如 cancelReminder 后刷新列表）。
 */
@Singleton
class McpAppInterceptor @Inject constructor(
    private val bus: ToolArtifactBus,
    private val mcpManager: MCPManager,
    private val renderer: MCPAppsRenderer
) : ToolInterceptor {

    companion object {
        private const val TAG = "McpAppInterceptor"
    }

    private val gson = Gson()

    /**
     * per-session 去重集合：key = "$serverId:$uiUri"
     * 首次出现时 putIfAbsent 返回 null → publish McpAppArtifact
     * 重复出现时 putIfAbsent 返回旧值 → 跳过 publish，仅走侧信道推送
     */
    private val emittedMcpAppKeys = ConcurrentHashMap<String, Boolean>()

    override val name: String = "McpAppInterceptor"

    override suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int {
        val serverId = result.serverId ?: return 0
        var artifactCount = 0

        // ── 1. mcpAppUri 非空 → 去重后决定是否 publish McpAppArtifact ──
        val uiUri = result.mcpAppUri
        if (uiUri != null) {
            val key = "$serverId:$uiUri"
            if (emittedMcpAppKeys.putIfAbsent(key, true) == null) {
                // 首次出现 → 创建新面板
                val serverName = if (serverId == LocalMCPServer.SERVER_ID) {
                    GeneratedToolRegistryBridge.displayInfo[toolName]?.category ?: "本地工具"
                } else {
                    mcpManager.getServerNameById(serverId) ?: toolName
                }
                val sessionId: String? = (result.extra?.get("sessionId") as? String)
                Log.d(TAG, "MCP App ready: tool=$toolName server=$serverName uri=$uiUri sessionId=$sessionId")
                bus.publish(
                    ToolArtifact.McpAppArtifact(
                        toolName = toolName,
                        serverId = serverId,
                        serverName = serverName,
                        uiUri = uiUri,
                        sessionId = sessionId,
                    )
                )
                artifactCount = 1
            } else {
                // 已存在 → 跳过 publish，仅推送结果
                Log.d(TAG, "MCP App already exists: key=$key, skip artifact, side-channel only for tool=$toolName")
            }
        }

        // ── 2. 侧信道推送：将工具结果推送到具体 MCP App ──
        // 精度优化：传入 uiUri 让投递按 (serverId, uiUri) 复合键精确定位，
        // 避免同 server 下多个 MCP App 互相串味（image-search-app 不会收到 music-search 的 result）。
        // uiUri 为 null 时降级到原 serverId 广播行为（向后兼容）
        val invokeResult = result.invokeResult ?: buildInvokeResultFromToolExecuteResult(result)
        if (invokeResult != null) {
            renderer.notifyToolResult(
                serverId = serverId,
                invokeResult = invokeResult,
                uiUri = uiUri,
            )
            Log.d(TAG, "Side-channel notifyToolResult: tool=$toolName serverId=$serverId uiUri=$uiUri hasInvokeResult=${result.invokeResult != null}")
        }

        return artifactCount
    }

    /**
     * 从 ToolExecuteResult 构建 InvokeResult（用于本地工具，其 invokeResult 为 null）。
     *
     * 复用 LocalMCPServer.buildSuccessResult() 的逻辑：
     * - text → content[0].text
     * - structured → structuredContent
     */
    private fun buildInvokeResultFromToolExecuteResult(result: ToolExecuteResult): InvokeResult? {
        return try {
            val jsonResult = JsonObject()
            val content = JsonArray()
            content.add(JsonObject().apply {
                addProperty("type", "text")
                addProperty("text", result.text)
            })
            jsonResult.add("content", content)
            if (result.structured.isNotEmpty()) {
                jsonResult.add("structuredContent", gson.toJsonTree(result.structured))
            }
            InvokeResult(
                success = !result.isError,
                result = jsonResult,
                error = if (result.isError) result.text else null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to build InvokeResult from ToolExecuteResult", e)
            null
        }
    }

    /**
     * 清空去重记录（session 切换/销毁时调用）。
     * 清空后，下次同 serverId+uiUri 的工具调用会重新创建 MCP App 卡片。
     */
    fun clearDedupKeys() {
        emittedMcpAppKeys.clear()
        Log.d(TAG, "Dedup keys cleared")
    }

    /**
     * 检查指定 key 是否已发布（供 BotResponseProcessor 后处理去重使用）。
     */
    fun hasEmittedKey(serverId: String, uiUri: String): Boolean {
        return emittedMcpAppKeys.containsKey("$serverId:$uiUri")
    }
}
