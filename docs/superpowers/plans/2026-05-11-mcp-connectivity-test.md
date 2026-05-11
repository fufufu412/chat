# MCP 服务器启动时连通性测试实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在应用启动时自动并发测试所有 MCP 服务器连通性，失败的服务器清除工具缓存并标记状态，不删除配置。

**Architecture:** 新增轻量级 `testConnection()` 方法做握手探测，修改 `updateAvailableTools()` 过滤失败服务器，使用 `ProcessLifecycleOwner` 确保任务完成。

**Tech Stack:** Kotlin, Coroutines, Hilt, AndroidX Lifecycle

---

## 文件结构

| 文件 | 操作 | 职责 |
|------|------|------|
| `app/src/main/java/com/example/chat/core/protocol/MCPModels.kt` | 修改 | 添加 `lastConnectSuccess`, `lastConnectTime` 字段 |
| `app/src/main/java/com/example/chat/core/protocol/MCPManager.kt` | 修改 | 添加 `testConnection()` 方法，修改 `updateAvailableTools()` |
| `app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt` | 修改 | 添加 `clearMCPTools()`, `updateMCPServerStatus()` 方法 |
| `app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt` | 修改 | 添加 MCP 连通性测试逻辑 |

---

### Task 1: 扩展 MCPServerConfig 数据类

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/protocol/MCPModels.kt:10-18`

- [ ] **Step 1: 添加新字段到 MCPServerConfig**

```kotlin
data class MCPServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val transportType: TransportType = TransportType.HTTP_STREAMABLE,
    val authToken: String? = null,  // Bearer token for authentication
    val enabled: Boolean = true,
    val tools: List<MCPTool> = emptyList(),

    // 连接状态字段
    val lastConnectSuccess: Boolean = true,  // 上次连接是否成功
    val lastConnectTime: Long? = null        // 上次连接时间戳
)
```

- [ ] **Step 2: 添加 ConnectionTestResult 数据类**

在 `MCPModels.kt` 文件末尾添加：

```kotlin
/**
 * 连接测试结果
 */
data class ConnectionTestResult(
    val success: Boolean,
    val message: String?
)
```

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/protocol/MCPModels.kt
git commit -m "feat: add lastConnectSuccess and lastConnectTime to MCPServerConfig"
```

---

### Task 2: SecureStorage 新增 MCP 状态管理方法

**Files:**
- Modify: `app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt:337-350`

- [ ] **Step 1: 添加 clearMCPTools 方法**

在 `getMCPServers()` 方法后添加：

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
```

- [ ] **Step 2: 添加 updateMCPServerStatus 方法**

```kotlin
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

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt
git commit -m "feat: add clearMCPTools and updateMCPServerStatus to SecureStorage"
```

---

### Task 3: MCPManager 新增轻量级探测方法

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/protocol/MCPManager.kt`

- [ ] **Step 1: 添加 testConnection 方法**

在 `MCPManager` 类中，`connectAndFetchTools` 方法前添加：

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
```

- [ ] **Step 2: 添加必要的 import**

确保文件顶部有以下 import（如果尚未存在）：

```kotlin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
```

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/protocol/MCPManager.kt
git commit -m "feat: add testConnection method for lightweight MCP server probing"
```

---

### Task 4: MCPManager 修改工具注入过滤逻辑

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/protocol/MCPManager.kt:535-562`

- [ ] **Step 1: 修改 updateAvailableTools 方法**

找到 `updateAvailableTools()` 方法，修改过滤条件：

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

    val currentEnabled = _enabledTools.value.toMutableSet()
    // If empty (first load), initialize with all available tool names
    if (currentEnabled.isEmpty() && tools.isNotEmpty()) {
        currentEnabled.addAll(tools.map { it.tool.name })
    } else {
        currentEnabled.retainAll(tools.map { it.tool.name }.toSet())
    }
    _enabledTools.value = currentEnabled

    _availableTools.value = tools
}
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/core/protocol/MCPManager.kt
git commit -m "fix: filter out tools from servers with lastConnectSuccess=false"
```

---

### Task 5: SplashActivity 添加 MCP 连通性测试

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt`

- [ ] **Step 1: 添加必要的 import**

在文件顶部添加：

```kotlin
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import android.widget.Toast
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ConnectionTestResult
```

- [ ] **Step 2: 注入 MCPManager**

在类中添加依赖注入：

```kotlin
@Inject
lateinit var mcpManager: MCPManager
```

- [ ] **Step 3: 添加数据类**

在 `companion object` 前添加：

```kotlin
// MCP 测试结果数据类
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
```

- [ ] **Step 4: 添加 startMCPConnectivityTest 方法**

```kotlin
/**
 * 启动 MCP 服务器连通性测试
 * 使用应用级 scope，确保任务完成
 */
private fun startMCPConnectivityTest() {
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

- [ ] **Step 5: 添加 testAllMCPServers 方法**

```kotlin
/**
 * 并发测试所有 MCP 服务器
 */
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

- [ ] **Step 6: 添加 handleMCPTestResult 方法**

```kotlin
/**
 * 处理 MCP 测试结果，显示提示
 */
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

- [ ] **Step 7: 在 onCreate 中调用**

在 `lifecycleScope.launch` 块内，`navigateIfNotYet()` 调用之前添加：

```kotlin
// 启动 MCP 连通性测试（后台运行，不阻塞）
startMCPConnectivityTest()
```

- [ ] **Step 8: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt
git commit -m "feat: add MCP server connectivity test on app startup"
```

---

### Task 6: 最终验证与提交

- [ ] **Step 1: 编译验证**

```bash
./gradlew :app:compileDebugKotlin
```

- [ ] **Step 2: 检查所有修改**

```bash
git status
git diff --stat
```

- [ ] **Step 3: 推送到远程（如需要）**

```bash
git push origin task/prompt-runtime-infrastructure-1746634200
```

---

## 测试要点

1. 无 MCP 服务器配置时，不执行测试
2. 所有服务器连接成功时，不显示提示
3. 部分服务器失败时，显示 Toast 提示失败数量
4. 测试不阻塞启动流程，用户可快速进入主界面
5. 失败的服务器配置保留，工具缓存被清除
6. 失败的服务器标记 `lastConnectSuccess = false`
7. Activity 销毁后测试仍能完成
8. 并发测试不会导致状态覆盖
9. `lastConnectSuccess = false` 的服务器工具不会被注入到 LLM
10. 手动重试成功后，工具恢复注入
