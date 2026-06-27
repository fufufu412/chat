package com.example.chat.core.protocol.local

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.tool.ToolStructuredResult
import com.example.chat.core.protocol.MCPTool
import com.example.chat.core.protocol.ToolMeta
import com.example.chat.core.protocol.UIReference
import com.example.chat.core.protocol.UIResource
import com.example.chat.infra.cli.core.LocalToolCenter
import com.example.chat.infra.cli.core.ToolResult
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers

/**
 * 进程内 MCP Server 外观。
 *
 * 设计目的：让本地工具（[com.example.chat.infra.cli.tools.*]）复用现有 MCP App 渲染管线，
 * 无需为每个工具单独写 WebView 卡片渲染逻辑。
 *
 * 与 [com.example.chat.core.protocol.MCPManager] 的关系：
 * - 注册后通过 [MCPManager.registerLocalMCPServer] 把 tools 注册到 MCPManager 的可用工具列表
 * - MCPManager.invokeTool 时会先查 localToolHandlers（自动由 registerLocalMCPServer 注入）
 * - MCPManager.fetchUIResource 时遇到 serverId=="local" 会委托本类的 readResource
 *
 * 工具元数据：当前手写 MCPTool 定义（id/name/description/meta），未来可改为从
 * `@Tool`/`@ToolMethod` 注解反射生成 inputSchema / outputSchema。
 */
@Singleton
class LocalMCPServer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val llmProviderFactory: LLMProviderFactory,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        const val SERVER_ID = "local"
        const val SERVER_NAME = "本地工具"
        const val SCHEDULE_APP_UI_URI = "ui://local/schedule-app"
        private const val TAG = "LocalMCPServer"
    }

    /** 实例属性：MCPManager 通过此 serverId 注册 handler 与查找工具 */
    val serverId: String = SERVER_ID
    val name: String = SERVER_NAME

    private val gson = Gson()

    /**
     * 工具元数据表：key = toolName（与 LocalToolCenter.callByMethodName 一致），
     * value = (description, uiResourceUri?)。空 uiResourceUri 表示该工具不绑定 UI 资源。
     */
    private data class ToolMeta2(
        val description: String,
        val uiResourceUri: String? = null
    )

    private val toolMetas: Map<String, ToolMeta2> = mapOf(
        // ScheduleTool —— 只有 3 个"创建类"工具触发 MCP App 面板渲染。
        // 修复："getAllReminders"/"cancelReminder" 等查询/操作类工具不再挂 uiResourceUri。
        // 根因：这些工具被 LLM 误用于每次普通对话，导致每次回复都生成新的 MCP App 卡片。
        // 修复后：只有"创建提醒"时显示一次 MCP App 面板；查询/取消只返回文本，不渲染 UI 卡片。
        "createOneTimeReminder" to ToolMeta2(
            description = "创建一次性定时提醒，到时间后向用户发送消息",
            uiResourceUri = SCHEDULE_APP_UI_URI
        ),
        "createDailyReminder" to ToolMeta2(
            description = "创建每日重复提醒，在指定时间点触发",
            uiResourceUri = SCHEDULE_APP_UI_URI
        ),
        "createIntervalReminder" to ToolMeta2(
            description = "创建按固定时间间隔重复的提醒",
            uiResourceUri = SCHEDULE_APP_UI_URI
        ),
        // 查询/操作类工具：返回文本结果即可，不渲染 MCP App 卡片
        "getAllReminders" to ToolMeta2(
            description = "获取当前所有已启用的提醒详情列表"
        ),
        "cancelReminder" to ToolMeta2(
            description = "取消已创建的定时提醒"
        )
    )

    /**
     * 返回所有注册工具的 [MCPTool] 定义（用于 MCPManager 注册到 availableTools）。
     * meta 仅在工具绑定了 UI 资源时填充。
     */
    fun getToolDefinitions(): List<MCPTool> = toolMetas.map { (name, meta) ->
        MCPTool(
            id = name,
            name = name,
            description = meta.description,
            inputSchema = JsonObject(),
            outputSchema = JsonObject(),
            meta = meta.uiResourceUri?.let { ToolMeta(ui = UIReference(resourceUri = it)) }
        )
    }

    /**
     * MCP resources/read 实现：解析 ui://local/<resource-id> → assets/mcp-apps/<resource-id>.html。
     *
     * 复用现有 assets 路径约定（与 runtime.js / error_page.html 同目录），保持 host 侧
     * CSP 注入和 per-instance origin 处理逻辑零改动。
     *
     * 资源 ID 不需要带 .html 后缀（内部自动追加，与 MCP App 规范保持 UI 友好）。
     */
    suspend fun readResource(uri: String): UIResource? = withContext(Dispatchers.IO) {
        val prefix = "ui://$SERVER_ID/"
        if (!uri.startsWith(prefix)) {
            Log.w(TAG, "readResource: 不支持的 URI scheme: $uri")
            return@withContext null
        }
        val resourceId = uri.removePrefix(prefix)
        // 简单路径校验：禁止 .. / 绝对路径 / 特殊字符
        if (resourceId.isBlank() || resourceId.contains("..") || resourceId.contains("/") || resourceId.contains("\\")) {
            Log.w(TAG, "readResource: 非法的 resourceId: $resourceId")
            return@withContext null
        }
        // 当前 MCP App 只服务 HTML 资源，自动追加 .html 后缀
        // 若资源 ID 已带扩展名（如 .html），保持原样
        val assetPath = if (resourceId.endsWith(".html", ignoreCase = true)) {
            "mcp-apps/$resourceId"
        } else {
            "mcp-apps/$resourceId.html"
        }
        try {
            val text = context.assets.open(assetPath).bufferedReader().use { it.readText() }
            UIResource(
                uri = uri,
                mimeType = "text/html;profile=mcp-app",
                text = text
            )
        } catch (e: Exception) {
            Log.e(TAG, "readResource: 加载 assets/$assetPath 失败", e)
            null
        }
    }

    /**
     * MCP tools/call 实现：转发到 LocalToolCenter，并把 ToolResult 转换为 InvokeResult。
     *
     * 返回的 InvokeResult 必须满足：
     * - `result` 是 `{"content": [...], "structuredContent": {...}}` 形式（与远程 MCP server 一致）
     * - 若 value 是 [ToolStructuredResult]，把 userMessage 放进 content[0].text，
     *   structured 字段放进 structuredContent
     * - 错误返回 InvokeResult(success=false, error=msg)
     */
    suspend fun invokeTool(toolName: String, arguments: Map<String, Any?>): com.example.chat.core.protocol.InvokeResult {
        val toolCenter = LocalToolCenter.getInstance(context, llmProviderFactory, preferencesStorage)
        val toolResult = toolCenter.callByMethodNameSuspend(toolName, arguments, roleId = null)
        return when (toolResult) {
            is ToolResult.Success -> buildSuccessResult(toolResult.value)
            is ToolResult.Error -> com.example.chat.core.protocol.InvokeResult(
                success = false,
                result = null,
                error = toolResult.message
            )
            is ToolResult.PendingAuthorization -> com.example.chat.core.protocol.InvokeResult(
                success = false,
                result = null,
                error = "需要授权: ${toolResult.operation.name}"
            )
        }
    }

    private fun buildSuccessResult(value: Any?): com.example.chat.core.protocol.InvokeResult {
        val content = JsonArray()
        val result = JsonObject()
        when (value) {
            is ToolStructuredResult -> {
                content.add(JsonObject().apply {
                    addProperty("type", "text")
                    addProperty("text", value.userMessage)
                })
                if (value.structured.isNotEmpty()) {
                    val structuredObj = mapToJsonObject(value.structured)
                    if (structuredObj.size() > 0) {
                        result.add("structuredContent", structuredObj)
                    }
                }
            }
            null -> {
                content.add(JsonObject().apply {
                    addProperty("type", "text")
                    addProperty("text", "执行成功")
                })
            }
            else -> {
                content.add(JsonObject().apply {
                    addProperty("type", "text")
                    addProperty("text", value.toString())
                })
            }
        }
        result.add("content", content)
        return com.example.chat.core.protocol.InvokeResult(
            success = true,
            result = result,
            error = null
        )
    }

    private fun mapToJsonObject(map: Map<String, Any?>): JsonObject {
        val obj = JsonObject()
        for ((key, v) in map) {
            obj.add(key, gson.toJsonTree(v))
        }
        return obj
    }
}