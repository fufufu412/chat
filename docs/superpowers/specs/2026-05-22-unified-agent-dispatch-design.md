# ReAct Agent 统一派发架构设计

## 概述

将当前分离的 MCP_INVOKE 和 LOCAL_CALL_TOOL 处理路径统一为 ReAct Agent 的 delegate 派发模式。主 ReAct Agent 通过显式指定目标 Agent 来派发工具执行任务，同时提供 AgentRegistry 动态注册接口。

## 核心架构

```
ReAct Agent (推理 + 派发)
  │
  ├─ action: delegate → AgentRegistry → LocalToolAgent → LocalToolCenter
  ├─ action: delegate → AgentRegistry → McpToolAgent   → MCPManager
  ├─ action: delegate → AgentRegistry → [自定义Agent]  → ...
  └─ action: finish → 返回最终回答
```

## 核心接口

### ToolExecutorAgent — 子Agent统一接口

```kotlin
interface ToolExecutorAgent {
    val id: String           // 唯一标识，如 "local_agent"
    val name: String         // 显示名称，如 "本地工具Agent"
    val description: String  // 能力描述，用于prompt
    suspend fun execute(toolName: String, args: Map<String, Any?>): String
    fun getToolDefinitions(): List<ToolDefinition>
}
```

### AgentRegistry — 动态注册中心

```kotlin
class AgentRegistry {
    private val builtInAgents = mutableMapOf<String, ToolExecutorAgent>()
    private val customAgents = mutableMapOf<String, ToolExecutorAgent>()

    fun register(agent: ToolExecutorAgent) { customAgents[agent.id] = agent }
    fun unregister(id: String) { customAgents.remove(id) }
    fun getAllAgents(): List<ToolExecutorAgent> = builtInAgents.values + customAgents.values
    fun getAgent(id: String): ToolExecutorAgent? = builtInAgents[id] ?: customAgents[id]
}
```

## 内置Agent

| Agent ID | 名称 | 职责 | 底层 |
|----------|------|------|------|
| `local_agent` | 本地工具Agent | 设备操作、截图、定位、提醒、新闻 | LocalToolCenter |
| `mcp_agent` | MCP工具Agent | 外部MCP服务调用 | MCPManager |

## 动作格式变更

旧格式（invoke_tool）：
```json
{"action": "invoke_tool", "tool": "getLocation", "args": {}}
```

新格式（delegate）：
```json
{"action": "delegate", "agent": "local_agent", "tool": "getLocation", "args": {}}
```

LLM 需要显式指定目标 Agent，实现"派发"语义。

## ReAct Prompt 变更

### 动作类型

| 旧 | 新 | 说明 |
|----|-----|------|
| `invoke_tool` | `delegate` | 统一为派发语义 |
| `finish` | `finish` | 不变 |

### 系统Prompt新增Agent描述段

```
## 可用Agent

你可以通过委派(delegate)任务给专门的Agent来执行操作：

### 本地工具Agent (local_agent)
负责执行设备本地操作，包括：
- 设备信息查询（品牌、型号、系统版本等）
- 应用管理（安装、卸载、启动、查询）
- 屏幕截图与视觉分析
- 地理定位
- 定时提醒
- 新闻获取
- 网络/系统信息

可用工具：getLocation, captureScreen, analyzeImage, getInstalledApps, ...

### MCP工具Agent (mcp_agent)
负责执行外部MCP服务操作，可用工具取决于已启用的MCP服务。
可用工具：[动态从MCPManager获取]

### 动作格式
使用delegate动作委派任务：
{"action": "delegate", "agent": "agent_id", "tool": "tool_name", "args": {...}}
```

## 数据流与执行流程

### ReAct 循环变更

```
1. LLM 输出 → 解析 action
2. if action == "delegate":
   a. 从 AgentRegistry 查找 agent
   b. 调用 agent.execute(toolName, args)
   c. 返回结果作为 Observation
3. if action == "finish":
   a. 返回最终回答
```

### AgentModels 变更

```kotlin
// 旧
sealed class AgentAction {
    data class InvokeTool(val tool: String, val args: Map<String, Any?>) : AgentAction()
    data class Finish(val answer: String) : AgentAction()
}

// 新
sealed class AgentAction {
    data class Delegate(val agent: String, val tool: String, val args: Map<String, Any?>) : AgentAction()
    data class Finish(val answer: String) : AgentAction()
}
```

### ReActAgent 核心变更

```kotlin
// 旧：直接调用 ToolExecutionHandler
is AgentAction.InvokeTool -> {
    val result = toolExecutionHandler.executeToolCalls(...)
}

// 新：通过 AgentRegistry 派发
is AgentAction.Delegate -> {
    val agent = agentRegistry.getAgent(action.agent)
        ?: return@map "错误: 未找到Agent '${action.agent}'，可用Agent: ${agentRegistry.getAllAgents().map { it.id }}"
    val result = agent.execute(action.tool, action.args)
    result  // 作为 Observation
}
```

## SkillRegistry → AgentRegistry 的关系

现有 `SkillRegistry` 有 `Skill` 接口和 `toToolDefinitions()`，但未接入 ReActAgent。将 Skill 接口扩展为 ToolExecutorAgent，SkillRegistry 扩展为 AgentRegistry。

理由：
- Skill 已有 id/name/description/execute，与 ToolExecutorAgent 高度重合
- 避免两套注册机制并存
- Skill 的 `toToolDefinitions()` 直接复用

## 需要修改的文件

| 文件 | 变更 |
|------|------|
| `AgentModels.kt` | `InvokeTool` → `Delegate`，增加 `agent` 字段 |
| `ReActAgent.kt` | 解析 delegate 动作，通过 AgentRegistry 派发 |
| `ReActPromptBuilder.kt` | 构建 Agent 描述段，替换 invoke_tool 为 delegate |
| `react_system_template.json` | 更新动作类型定义 |
| `ReActPromptRuntime.kt` | 渲染 Agent 描述 + 工具列表 |
| `SkillRegistry.kt` | 扩展为 AgentRegistry |

## 需要新增的文件

| 文件 | 说明 |
|------|------|
| `ToolExecutorAgent.kt` | 子Agent接口定义 |
| `LocalToolAgent.kt` | 本地工具Agent实现 |
| `McpToolAgent.kt` | MCP工具Agent实现 |

## FastPath 兼容

FastPath（Function Calling 模式）暂不改动，保持现有 IntentType + Strategy 路由。理由：
- FastPath 是简单场景的快速通道，不涉及 ReAct 推理
- ToolExecutionHandler 已能正确路由 local/MCP
- 后续可按需统一

ReAct 模式完全绕过 IntentRecognizer，直接通过 AgentRegistry 派发。

## 错误处理

| 场景 | 处理 |
|------|------|
| Agent ID 不存在 | 返回 Observation: "错误: 未找到Agent '{id}'，可用Agent: [列表]" |
| 工具名不存在 | 由子Agent返回错误信息 |
| 子Agent执行异常 | catch 异常，返回 Observation: "执行失败: {message}" |
| Agent未注册任何工具 | 仍可 delegate，但 getToolDefinitions() 返回空列表 |
