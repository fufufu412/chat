package com.example.chat.ui.splash.initializer

import android.util.Log
import android.widget.Toast
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.MCPServerConfig
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP 服务器初始化器
 *
 * 负责应用启动时的 MCP 服务器连通性测试，支持：
 * - 缓存机制（3小时内不重复测试）
 * - 并发测试多个服务器
 * - 失败时清除工具缓存
 */
@Singleton
class MCPInitializer @Inject constructor(
    private val mcpManager: MCPManager,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "MCPInitializer"
        private const val MCP_CACHE_TTL_MS = 3 * 60 * 60 * 1000L // 3小时
    }

    private data class ServerTestResult(
        val serverId: String,
        val serverName: String,
        val success: Boolean,
        val message: String?
    )

    private data class MCPTestResult(
        val successCount: Int,
        val failedNames: List<String>
    )

    /**
     * 执行 MCP 初始化
     * 测试服务器连通性并更新状态
     */
    suspend fun initialize(context: android.content.Context): Boolean {
        val servers = secureStorage.getMCPServers()
        if (servers.isEmpty()) {
            Log.d(TAG, "没有配置 MCP 服务器，跳过初始化")
            return true
        }

        val currentTime = System.currentTimeMillis()

        // 检查是否所有服务器都在缓存有效期内
        val allCached = servers.all { server ->
            server.lastConnectTime != null &&
            (currentTime - server.lastConnectTime) < MCP_CACHE_TTL_MS
        }

        if (allCached) {
            Log.d(TAG, "MCP 连接状态在缓存有效期内，跳过测试")
            mcpManager.loadServers(servers)
            return true
        }

        // 有服务器需要测试
        val result = testAllMCPServers(servers)
        withContext(Dispatchers.Main) {
            handleMCPTestResult(context, result)
        }

        return result.failedNames.isEmpty()
    }

    /**
     * 并发测试所有 MCP 服务器
     */
    private suspend fun testAllMCPServers(servers: List<MCPServerConfig>): MCPTestResult {
        if (servers.isEmpty()) {
            return MCPTestResult(0, emptyList())
        }

        val currentTime = System.currentTimeMillis()

        // 过滤出需要测试的服务器（缓存过期或从未测试过）
        val serversToTest = servers.filter { server ->
            server.lastConnectTime == null ||
            (currentTime - server.lastConnectTime) >= MCP_CACHE_TTL_MS
        }

        // 缓存有效的服务器直接使用缓存结果
        val cachedResults = servers.filter { server ->
            server.lastConnectTime != null &&
            (currentTime - server.lastConnectTime) < MCP_CACHE_TTL_MS
        }.map { server ->
            ServerTestResult(
                serverId = server.id,
                serverName = server.name,
                success = server.lastConnectSuccess,
                message = null
            )
        }

        // 并发测试需要测试的服务器
        val testResults = if (serversToTest.isNotEmpty()) {
            coroutineScope {
                serversToTest.map { server ->
                    async(Dispatchers.IO) {
                        val testResult = mcpManager.testConnection(server)
                        ServerTestResult(
                            serverId = server.id,
                            serverName = server.name,
                            success = testResult.success,
                            message = testResult.message
                        )
                    }
                }.awaitAll()
            }
        } else {
            emptyList()
        }

        // 更新测试过的服务器状态
        testResults.forEach { result ->
            secureStorage.updateMCPServerStatus(
                serverId = result.serverId,
                success = result.success,
                time = currentTime
            )

            // 连接失败时清除工具缓存
            if (!result.success) {
                secureStorage.clearMCPTools(result.serverId)
                Log.w(TAG, "MCP 服务器 ${result.serverName} 连接失败: ${result.message}")
            }
        }

        // 合并结果
        val allResults = cachedResults + testResults

        // 同步更新 MCPManager 内存状态
        val updatedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(updatedServers)

        val failedNames = allResults.filter { !it.success }.map { it.serverName }
        return MCPTestResult(
            successCount = allResults.count { it.success },
            failedNames = failedNames
        )
    }

    /**
     * 处理 MCP 测试结果，显示提示
     */
    private fun handleMCPTestResult(context: android.content.Context, result: MCPTestResult) {
        if (result.failedNames.isNotEmpty()) {
            val message = buildString {
                append("MCP 连接: ${result.successCount}个成功")
                append("，失败: ")
                append(result.failedNames.joinToString(", "))
            }
            Toast.makeText(
                context.applicationContext,
                message,
                Toast.LENGTH_LONG
            ).show()
        }
    }
}