# MCP 服务器启动时连通性测试设计

## 概述

在应用启动时，自动并发测试所有已配置的 MCP 服务器连通性。连接失败的服务器**不删除配置**，仅清除工具缓存并标记状态，用户可在 MCP 管理页面手动重试。

## 需求

- 启动时自动测试所有 MCP 服务器连通性
- 测试在后台运行，不阻塞启动流程
- 连接失败的服务器清除工具缓存，标记为断开状态
- 测试完成后显示 Toast 提示结果
- 使用轻量级探测，不修改 MCPManager 全局状态
- 使用应用级协程作用域，确保任务完成

## 架构隐患与解决方案

### 隐患 1：MCPManager 并发安全

**问题：** `connectAndFetchTools()` 会修改 `_servers.value` 等全局状态，并发调用会导致状态覆盖、工具丢失。

**解决：** 新增轻量级探测方法 `testConnection()`，只做握手验证，不修改全局状态。

### 隐患 2：误删服务器配置

**问题：** 网络波动时删除用户配置是不可接受的 UX，用户会觉得"配置自己没了"。

**解决：** 不删除服务器配置，只清除工具缓存并标记状态。用户可在 MCP 管理页面手动重试。

### 隐患 3：SplashActivity 生命周期

**问题：** `lifecycleScope` 会随 Activity 销毁取消，测试可能中断。

**解决：** 使用应用级协程作用域 `ProcessLifecycleOwner.get().lifecycleScope`。

### 隐患 4：connectAndFetchTools() 太重

**问题：** 它做了完整的连接 + 工具获取，不适合做轻量探测。

**解决：** 新增 `testConnection()` 只做 initialize 握手，成功后再决定是否获取工具。

### 隐患 5：工具注入未过滤失败服务器

**问题：** `MCPManager.updateAvailableTools()` 只检查 `server.enabled && server.tools.isNotEmpty()`，没有检查 `lastConnectSuccess`。即使服务器连接失败，如果之前保存了工具，这些工具仍会被注入到 LLM。

**解决：** 修改 `updateAvailableTools()` 增加 `lastConnectSuccess` 检查。

## 架构

### 新增组件

**MCPManager 新增方法：**

| 方法 | 职责 |
|------|------|
| `testConnection(server)` | 轻量级连接探测，只做握手，不修改全局状态 |

**MCPServerConfig 新增字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `lastConnectSuccess` | Boolean | 上次连接是否成功 |
| `lastConnectTime` | Long? | 上次连接时间戳 |

**SecureStorage 新增方法：**

| 方法 | 职责 |
|------|------|
| `clearMCPTools(serverId)` | 清除指定服务器的工具缓存 |
| `updateMCPServerStatus(serverId, success, time)` | 更新服务器连接状态 |

### 数据流

```
Application.onCreate (via ProcessLifecycleOwner)
    │
    └─→ startMCPConnectivityTest()（后台运行，不等待）
            │
            ↓
        testAllMCPServers()
            │
            ↓
        servers.map { async { testSingleServer(it) } }.awaitAll()
            │
            ↓
        ┌─────────────────┬─────────────────────────────┐
        │   连接成功       │   连接失败                   │
        │   保留工具       │   清除工具缓存               │
        │   标记成功       │   标记 lastConnectSuccess=false │
        └─────────────────┴─────────────────────────────┘
            │
            ↓
        更新 SecureStorage
            │
            ↓
        显示 Toast 提示
```

## 详细设计

### 1. MCPServerConfig 扩展

```kotlin
data class MCPServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val transportType: TransportType = TransportType.HTTP_STREAMABLE,
    val authToken: String? = null,
    val enabled: Boolean = true,
    val tools: List<MCPTool> = emptyList(),

    // 新增字段
    val lastConnectSuccess: Boolean = true,
    val lastConnectTime: Long? = null
)
```

### 2. MCPManager 新增轻量级探测方法

```kotlin
/**
 * 轻量级连接探测
 * 只做 initialize 握手，不修改全局状态，线程安全
 */
suspend fun testConnection(server: MCPServerConfig): ConnectionTestResult {
    return withContext(Dispatchers.IO) {
        var transport: MCPTransport? = null
        try {
            transport = createTransport(server)

            val protocolVersion = when (server.transportType) {
                TransportType.HTTP_STREAMABLE -> "2025-03-26"
                TransportType.HTTP_SSE -> "2024-11-05"
                TransportType.STDIO -> "2025-03-26"
            }

            // For Legacy SSE: Start SSE stream FIRST
            if (server.transportType == TransportType.HTTP_SSE && transport is LegacySSETransport) {
                transport.startSSEStream { }
                val endpointReceived = transport.waitForEndpoint()
                if (!endpointReceived) {
                    return@withContext ConnectionTestResult(false, "Failed to receive endpoint from SSE")
                }
            }

            // Send initialize request only
            val initRequest = MCPRequest(
                jsonrpc = "2.0",
                id = generateId(),
                method = "initialize",
                params = JsonObject().apply {
                    addProperty("protocolVersion", protocolVersion)
                    add("clientInfo", JsonObject().apply {
                        addProperty("name", "ai-chat-android")
                        addProperty("version", "1.0.0")
                    })
                }
            )

            val response = sendRequest(transport, initRequest)

            if (response.status.value >= 400) {
                return@withContext ConnectionTestResult(false, "HTTP ${response.status.value}")
            }

            ConnectionTestResult(true, "Connected")
        } catch (e: Exception) {
            ConnectionTestResult(false, e.message ?: "Unknown error")
        } finally {
            transport?.close()
        }
    }
}

data class ConnectionTestResult(
    val success: Boolean,
    val message: String?
)
```

### 3. SecureStorage 新增方法

```kotlin
/**
 * 清除指定服务器的工具缓存
 */
fun clearMCPTools(serverId: String) {
    val servers = getMCPServers().map { server ->
        if (server.id == serverId) server.copy(tools = emptyList()) else server
    }
    saveMCPServers(servers)
}

/**
 * 更新服务器连接状态
 */
fun updateMCPServerStatus(serverId: String, success: Boolean, time: Long) {
    val servers = getMCPServers().map { server ->
        if (server.id == serverId) {
            server.copy(
                lastConnectSuccess = success,
                lastConnectTime = time
            )
        } else {
            server
        }
    }
    saveMCPServers(servers)
}
```

### 4. SplashActivity 启动测试（使用应用级 Scope）

```kotlin
@Inject
lateinit var mcpManager: MCPManager

private fun startMCPConnectivityTest() {
    // 使用应用级 scope，确保任务完成
    ProcessLifecycleOwner.get().lifecycleScope.launch(Dispatchers.IO) {
        try {
            val result = testAllMCPServers()
            withContext(Dispatchers.Main) {
                handleMCPTestResult(result)
            }
        } catch (e: Exception) {
            Log.e(TAG, "MCP 测试异常: ${e.message}")
        }
    }
}
```

### 5. 并发测试所有服务器

```kotlin
private suspend fun testAllMCPServers(): MCPTestResult {
    val servers = secureStorage.getMCPServers()
    if (servers.isEmpty()) {
        return MCPTestResult(0, emptyList())
    }

    // 并发测试，使用轻量级 testConnection 方法
    val results = coroutineScope {
        servers.map { server ->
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

    val currentTime = System.currentTimeMillis()

    // 更新每个服务器的状态
    results.forEach { result ->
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

    // 同步更新 MCPManager 内存状态
    val updatedServers = secureStorage.getMCPServers()
    mcpManager.loadServers(updatedServers)

    val failedNames = results.filter { !it.success }.map { it.serverName }
    return MCPTestResult(
        successCount = results.count { it.success },
        failedNames = failedNames
    )
}
```

### 6. 结果处理与提示

```kotlin
private fun handleMCPTestResult(result: MCPTestResult) {
    if (result.failedNames.isNotEmpty()) {
        val message = buildString {
            append("MCP 连接: ${result.successCount}个成功")
            if (result.failedNames.isNotEmpty()) {
                append("，${result.failedNames.size}个失败")
                append("（可在设置中重试）")
            }
        }
        Toast.makeText(
            applicationContext,
            message,
            Toast.LENGTH_LONG
        ).show()
    }
}
```

### 7. MCPManager 工具注入过滤（关键修改）

修改 `MCPManager.updateAvailableTools()` 方法，增加 `lastConnectSuccess` 检查：

```kotlin
private fun updateAvailableTools() {
    val tools = mutableListOf<MCPToolWithEnabled>()

    // 使用服务器配置，增加 lastConnectSuccess 检查
    _servers.value.filter { server ->
        server.enabled &&
        server.tools.isNotEmpty() &&
        server.lastConnectSuccess  // 新增：只注入连接成功的服务器工具
    }.forEach { server ->
        server.tools.forEach { tool ->
            val existingIndex = tools.indexOfFirst { it.tool.name == tool.name }
            if (existingIndex >= 0) {
                tools[existingIndex] = MCPToolWithEnabled(tool, tools[existingIndex].enabled)
            } else {
                tools.add(MCPToolWithEnabled(tool, true))
            }
        }
    }

    // ... 后续逻辑不变
}
```

**效果：**
- `lastConnectSuccess = false` 的服务器工具不会被注入
- 用户在 MCP 管理页面手动重试成功后，`lastConnectSuccess` 变为 `true`，工具恢复注入
- 连接失败的服务器配置保留，但工具暂时不可用

### 8. 数据类

```kotlin
data class ServerTestResult(
    val serverId: String,
    val serverName: String,
    val success: Boolean,
    val message: String?
)

data class MCPTestResult(
    val successCount: Int,
    val failedNames: List<String>
)
```

## 错误处理

| 场景 | 处理方式 |
|------|----------|
| 单服务器连接失败 | 清除工具缓存，标记状态，继续测试其他服务器 |
| 单服务器抛出异常 | 捕获异常，标记为失败 |
| 所有服务器测试完成 | 更新存储，显示提示 |
| 整体测试异常 | 记录日志，不影响启动 |
| Activity 已销毁 | 使用应用级 scope，任务继续完成 |

## 依赖

- `MCPManager.testConnection()` - **新增**，轻量级连接探测
- `SecureStorage.getMCPServers()` / `saveMCPServers()` - 已有方法
- `SecureStorage.clearMCPTools()` - **新增**
- `SecureStorage.updateMCPServerStatus()` - **新增**
- `ProcessLifecycleOwner` - AndroidX Lifecycle

## 测试要点

1. 无 MCP 服务器配置时，不执行测试
2. 所有服务器连接成功时，不显示提示
3. 部分服务器失败时，显示 Toast 提示失败数量
4. 测试不阻塞启动流程，用户可快速进入主界面
5. 失败的服务器配置保留，工具缓存被清除
6. 失败的服务器标记 `lastConnectSuccess = false`
7. Activity 销毁后测试仍能完成
8. 并发测试不会导致状态覆盖
9. **`lastConnectSuccess = false` 的服务器工具不会被注入到 LLM**
10. **手动重试成功后，工具恢复注入**

## 后续优化

- MCP 管理页面显示连接状态（成功/失败/未测试）
- 支持手动重试连接失败的服务器
- 支持自动重连机制
- 失败统计与告警
