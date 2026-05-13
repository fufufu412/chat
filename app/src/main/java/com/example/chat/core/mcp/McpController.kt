package com.example.chat.core.mcp

import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.MCPToolWithEnabled
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP 工具控制器
 * 负责管理 MCP 服务器的连接、工具状态
 *
 * 设计原则：
 * - 纯状态 + suspend API
 * - 不拥有生命周期，由 ViewModel 传入 CoroutineScope
 * - 不使用 GlobalScope
 */
@Singleton
class McpController @Inject constructor(
    private val mcpManager: MCPManager,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "McpController"
    }

    private val _availableTools = MutableStateFlow<List<MCPToolWithEnabled>>(emptyList())
    val availableTools: StateFlow<List<MCPToolWithEnabled>> = _availableTools.asStateFlow()

    private val _enabledTools = MutableStateFlow<Set<String>>(emptySet())
    val enabledTools: StateFlow<Set<String>> = _enabledTools.asStateFlow()

    /**
     * 初始化 MCP（同步）
     */
    fun initialize() {
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        Log.d(TAG, "MCP servers loaded: ${savedServers.size}")
    }

    /**
     * 观察工具状态（由 ViewModel 传入 scope）
     */
    fun observeTools(scope: CoroutineScope) {
        scope.launch {
            mcpManager.availableTools.collect { tools ->
                _availableTools.value = tools
            }
        }
        scope.launch {
            mcpManager.enabledTools.collect { enabledIds ->
                _enabledTools.value = enabledIds
            }
        }
    }

    /**
     * 连接所有已启用的服务器（suspend）
     */
    suspend fun connectAllEnabled() {
        mcpManager.connectAllEnabled()
    }

    /**
     * 切换工具启用状态
     */
    fun toggleTool(toolId: String) {
        mcpManager.toggleTool(toolId)
    }

    /**
     * 刷新所有工具（suspend）
     */
    suspend fun refreshTools() {
        mcpManager.refreshAllTools()
    }

    /**
     * 获取 MCPManager 实例（供 MCPAppsRenderer 使用）
     */
    fun getMCPManager(): MCPManager = mcpManager
}
