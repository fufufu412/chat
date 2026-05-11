# MCP 服务器启动时连通性测试设计

## 概述

在 `SplashActivity` 启动时，自动并发测试所有已配置的 MCP 服务器连通性。连接失败的服务器将从数据库中移除，不将其工具注入到可用工具列表中。

## 需求

- 启动时自动测试所有 MCP 服务器连通性
- 测试在后台运行，不阻塞启动流程
- 连接失败的服务器清除其保存的工具数据
- 测试完成后显示 Toast 提示结果
- 单服务器测试不设置额外超时，依赖网络层超时机制

## 架构

### 组件

**SplashActivity 新增方法：**

| 方法 | 职责 |
|------|------|
| `startMCPConnectivityTest()` | 启动后台 MCP 测试任务 |
| `testAllMCPServers()` | 并发测试所有服务器，返回结果 |
| `testSingleServer(server)` | 测试单个服务器连通性 |
| `handleMCPTestResult(result)` | 处理结果，显示提示 |

### 数据流

```
SplashActivity.onCreate()
    │
    ├─→ 其他初始化任务（并行等待）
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
        收集结果，更新 SecureStorage
            │
            ↓
        handleMCPTestResult() 显示 Toast
```

## 详细设计

### 1. 启动测试入口

```kotlin
private fun startMCPConnectivityTest() {
    lifecycleScope.launch {
        try {
            val result = testAllMCPServers()
            handleMCPTestResult(result)
        } catch (e: Exception) {
            Log.e(TAG, "MCP 测试异常: ${e.message}")
        }
    }
}
```

在 `onCreate()` 中，不加入 `deferredTasks`，独立启动：

```kotlin
// 启动 MCP 连通性测试（后台运行，不阻塞）
startMCPConnectivityTest()

// 其他任务并行执行并等待...
withTimeoutOrNull(MAX_WAIT_TIME_MS) {
    deferredTasks.awaitAll()
}
```

### 2. 并发测试所有服务器

```kotlin
private suspend fun testAllMCPServers(): MCPTestResult {
    val servers = secureStorage.getMCPServers()
    if (servers.isEmpty()) {
        return MCPTestResult(0, 0)
    }

    val results = servers.map { server ->
        async(Dispatchers.IO) {
            val success = testSingleServer(server)
            ServerTestResult(server.id, server.name, success)
        }
    }.awaitAll()

    val successIds = results.filter { it.success }.map { it.serverId }
    val failedNames = results.filter { !it.success }.map { it.serverName }

    // 更新存储：仅保留成功的服务器
    val validServers = servers.filter { it.id in successIds }
    secureStorage.saveMCPServers(validServers)

    // 同步更新 MCPManager 内存状态
    mcpManager.loadServers(validServers)

    return MCPTestResult(successIds.size, failedNames)
}
```

### 3. 单服务器测试

```kotlin
private suspend fun testSingleServer(server: MCPServerConfig): Boolean {
    return try {
        mcpManager.connectAndFetchTools(server.id).success
    } catch (e: Exception) {
        Log.w(TAG, "MCP 服务器 ${server.name} 测试失败: ${e.message}")
        false
    }
}
```

不设置额外超时，依赖 Ktor HTTP 客户端的默认超时机制。

### 4. 结果处理与提示

```kotlin
private fun handleMCPTestResult(result: MCPTestResult) {
    if (result.failedNames.isNotEmpty()) {
        val message = buildString {
            append("MCP 连接: ${result.successCount}个成功")
            if (result.failedNames.isNotEmpty()) {
                append("，${result.failedNames.size}个失败已移除")
            }
        }
        Toast.makeText(
            this@SplashActivity,
            message,
            Toast.LENGTH_LONG
        ).show()
    }
}
```

### 5. 数据类

```kotlin
data class ServerTestResult(
    val serverId: String,
    val serverName: String,
    val success: Boolean
)

data class MCPTestResult(
    val successCount: Int,
    val failedNames: List<String>  // 失败的服务器名称列表
)
```

## 错误处理

| 场景 | 处理方式 |
|------|----------|
| 单服务器连接失败 | 标记为失败，继续测试其他服务器 |
| 单服务器抛出异常 | 捕获异常，标记为失败 |
| 所有服务器测试完成 | 更新存储，显示提示 |
| 整体测试异常 | 记录日志，不影响启动 |

## 依赖

- `MCPManager.connectAndFetchTools()` - 已有方法，连接并获取工具
- `SecureStorage.getMCPServers()` / `saveMCPServers()` - 已有方法，读写服务器配置

## 测试要点

1. 无 MCP 服务器配置时，不执行测试
2. 所有服务器连接成功时，不显示提示
3. 部分服务器失败时，显示 Toast 提示失败数量
4. 测试不阻塞启动流程，用户可快速进入主界面
5. 失败的服务器从数据库中正确移除
