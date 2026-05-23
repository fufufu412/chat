# Agent 架构升级：Orchestrator + SubAgent 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将当前 handler 式的 executor agent 重构为 Claude Code 风格的 Orchestrator + SubAgent 架构，子 agent 拥有独立 ReAct 推理循环。

**Architecture:** OrchestratorAgent 作为主编排器，通过 spawn_agent / spawn_parallel 委派任务给 SubAgent。SubAgent 拥有独立 TAO 循环，直接调用工具（tool_call），完成后返回结果摘要。两层限制：子 agent 不能再 spawn 子 agent。

**Tech Stack:** Kotlin, Android, Hilt DI, Coroutines, Gson

**Design Spec:** `docs/design/agent-architecture-upgrade.md`

---

## File Structure

### 新增文件

| 文件 | 职责 |
|------|------|
| `core/agent/model/ToolScope.kt` | 工具范围枚举 (LOCAL/MCP/ALL) |
| `core/agent/model/SubAgentTask.kt` | 子 agent 任务数据类 |
| `core/agent/model/SubAgentResult.kt` | 子 agent 结果数据类 |
| `core/agent/tool/ToolExecutor.kt` | 工具直接执行器（替代 ToolExecutorAgent） |
| `core/agent/tool/ToolRegistry.kt` | 工具注册中心（替代 AgentRegistry） |
| `core/agent/sub/SubAgentOutputParser.kt` | 子 agent JSON 输出解析 |
| `core/agent/sub/SubAgentPromptBuilder.kt` | 子 agent prompt 构建 |
| `core/agent/sub/SubAgentPlanner.kt` | 子 agent 规划器 |
| `core/agent/sub/SubAgent.kt` | 子 agent 独立 ReAct 循环 |
| `core/agent/sub/SubAgentSpawner.kt` | 子 agent 工厂 + 生命周期管理 |
| `core/agent/orchestrator/OrchestratorOutputParser.kt` | 主 agent JSON 输出解析 |
| `core/agent/orchestrator/OrchestratorPromptBuilder.kt` | 主 agent prompt 构建 |
| `core/agent/orchestrator/OrchestratorPlanner.kt` | 主 agent 规划器 |
| `core/agent/orchestrator/OrchestratorAgent.kt` | 主编排器 |
| `assets/prompts/orchestrator_system_template.json` | 主 agent system prompt 模板 |
| `assets/prompts/subagent_system_template.json` | 子 agent system prompt 模板 |
| `assets/skills/orchestrator_agent.md` | 主 agent 编排 skill |

### 修改文件

| 文件 | 变更 |
|------|------|
| `core/agent/model/AgentModels.kt` | AgentAction 新增 SpawnAgent/SpawnParallel/ToolCall，删除 Delegate |
| `core/agent/model/AgentCallback.kt` | 新增子 agent 回调方法（默认空实现） |
| `core/agent/model/AgentConfig.kt` | 新增 subAgentMaxSteps/subAgentTimeoutMs |
| `core/prompt/ReActPromptRuntime.kt` | 改为使用 ToolRegistry 而非 ToolExecutorAgent |
| `core/chat/ReActChatCoordinator.kt` | ReActAgent → OrchestratorAgent |
| `di/AppModule.kt` | DI 绑定切换 |

### 删除文件

| 文件 | 原因 |
|------|------|
| `core/agent/executor/ToolExecutorAgent.kt` | 被 ToolExecutor 替代 |
| `core/agent/executor/LocalToolAgent.kt` | 逻辑下沉到 ToolExecutor |
| `core/agent/executor/McpToolAgent.kt` | 逻辑下沉到 ToolExecutor |
| `core/agent/executor/AgentRegistry.kt` | 被 ToolRegistry 替代 |
| `core/agent/react/ReActPlanner.kt` | 被 OrchestratorPlanner 替代 |
| `core/agent/react/ReActPromptBuilder.kt` | 被 OrchestratorPromptBuilder 替代 |
| `core/agent/react/ReActOutputParser.kt` | 被 OrchestratorOutputParser 替代 |
| `core/agent/react/ReActAgent.kt` | 被 OrchestratorAgent 替代 |

---

## Task 1: 扩展数据模型（model 层）

**Files:**
- Create: `app/src/main/java/com/example/chat/core/agent/model/ToolScope.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/model/SubAgentTask.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/model/SubAgentResult.kt`
- Modify: `app/src/main/java/com/example/chat/core/agent/model/AgentModels.kt`
- Modify: `app/src/main/java/com/example/chat/core/agent/model/AgentCallback.kt`
- Modify: `app/src/main/java/com/example/chat/core/agent/model/AgentConfig.kt`

- [ ] **Step 1: 创建 ToolScope.kt**

```kotlin
package com.example.chat.core.agent.model

/**
 * 工具范围枚举
 * 用于指定子 agent 可使用的工具集合
 */
enum class ToolScope {
    LOCAL,  // 本地设备工具（LocalToolCenter）
    MCP,    // 外部 MCP 服务
    ALL;    // 全部工具

    companion object {
        fun fromString(value: String): ToolScope {
            return when (value.lowercase()) {
                "local" -> LOCAL
                "mcp" -> MCP
                "all" -> ALL
                else -> ALL
            }
        }
    }
}
```

- [ ] **Step 2: 创建 SubAgentTask.kt**

```kotlin
package com.example.chat.core.agent.model

/**
 * 子 agent 任务定义
 * 由主编排器生成，传递给 SubAgentSpawner 创建子 agent
 */
data class SubAgentTask(
    val prompt: String,
    val toolScope: ToolScope,
    val maxSteps: Int = 10,
    val timeoutMs: Long = 180_000
)
```

- [ ] **Step 3: 创建 SubAgentResult.kt**

```kotlin
package com.example.chat.core.agent.model

import com.example.chat.core.response.ResponseToolCall

/**
 * 子 agent 执行结果
 * summary 是唯一暴露给主 agent scratchpad 的内容
 */
data class SubAgentResult(
    val summary: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val tokensUsed: Int = 0,
    val success: Boolean = true,
    val agentIndex: Int? = null
)
```

- [ ] **Step 4: 重写 AgentModels.kt 中的 AgentAction**

将 `AgentModels.kt` 中的 `sealed class AgentAction` 替换为：

```kotlin
sealed class AgentAction {
    /** 主 agent 专用：委派单个子 agent */
    data class SpawnAgent(
        val prompt: String,
        val toolScope: ToolScope,
        val maxSteps: Int = 10
    ) : AgentAction()

    /** 主 agent 专用：并行委派多个子 agent */
    data class SpawnParallel(
        val agents: List<SpawnAgent>
    ) : AgentAction()

    /** 子 agent 专用：直接调用工具 */
    data class ToolCall(
        val tool: String,
        val args: Map<String, Any?>
    ) : AgentAction()

    /** 主/子 agent 共用：结束 */
    data class Finish(
        val answer: String
    ) : AgentAction()
}
```

注意：同时删除 `AgentAction.Delegate`。

- [ ] **Step 5: 扩展 AgentCallback.kt**

将整个文件替换为：

```kotlin
package com.example.chat.core.agent.model

interface AgentCallback {
    // 主 agent 回调（保留）
    fun onThought(stepIndex: Int, thought: String)
    fun onActionStart(stepIndex: Int, action: AgentAction)
    fun onObservation(stepIndex: Int, observation: String)
    fun onFinish(output: AgentOutput)

    // 子 agent 回调（新增，默认空实现）
    fun onSubAgentStart(stepIndex: Int, task: SubAgentTask) {}
    fun onSubAgentProgress(stepIndex: Int, subStep: Int, thought: String) {}
    fun onSubAgentToolCall(stepIndex: Int, toolName: String, args: String) {}
    fun onSubAgentResult(stepIndex: Int, result: SubAgentResult) {}

    // 并行子 agent 回调（新增）
    fun onParallelStart(stepIndex: Int, tasks: List<SubAgentTask>) {}
    fun onParallelProgress(stepIndex: Int, agentIndex: Int, subStep: Int, thought: String) {}
    fun onParallelResult(stepIndex: Int, results: List<SubAgentResult>) {}
}
```

- [ ] **Step 6: 扩展 AgentConfig.kt**

将整个文件替换为：

```kotlin
package com.example.chat.core.agent.model

data class AgentConfig(
    val globalMaxSteps: Int = 25,
    val thoughtTimeoutMs: Long = 15_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f,
    // 子 agent 配置
    val subAgentMaxSteps: Int = 10,
    val subAgentTimeoutMs: Long = 180_000
)
```

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/model/
git commit -m "feat(agent): extend data models for orchestrator + sub-agent architecture

Add ToolScope enum, SubAgentTask, SubAgentResult data classes.
Replace AgentAction.Delegate with SpawnAgent/SpawnParallel/ToolCall.
Extend AgentCallback with sub-agent lifecycle callbacks.
Add sub-agent config fields to AgentConfig."
```

---

## Task 2: 工具层（ToolExecutor + ToolRegistry）

**Files:**
- Create: `app/src/main/java/com/example/chat/core/agent/tool/ToolScope.kt` — 不需要，已在 model 中
- Create: `app/src/main/java/com/example/chat/core/agent/tool/ToolExecutor.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/tool/ToolRegistry.kt`

**依赖：** Task 1 完成

- [ ] **Step 1: 创建 ToolExecutor.kt**

从 `LocalToolAgent.execute()` 和 `McpToolAgent.execute()` 提取逻辑：

```kotlin
package com.example.chat.core.agent.tool

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.executor.ToolExecuteResult
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.localtool.core.LocalToolCenter
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.localtool.core.ToolResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 统一工具执行器
 *
 * 直接执行工具调用，不包含推理逻辑。
 * 替代原 LocalToolAgent.execute() 和 McpToolAgent.execute()。
 * 内部通过 Mutex 保护设备操作避免并行冲突。
 */
@Singleton
class ToolExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mcpManager: MCPManager
) {
    companion object {
        private const val TAG = "ToolExecutor"
        const val DEFAULT_TIMEOUT_MS = 30_000L
        private val LONG_TIMEOUT_TOOLS = setOf("analyzeImage")
        private const val LONG_TIMEOUT_MS = 120_000L
    }

    // 保护设备操作（截图、点击等）避免并行冲突
    private val deviceMutex = Mutex()

    // 需要互斥保护的本地工具名称
    private val deviceExclusiveTools = setOf(
        "captureScreen", "analyzeImage", "tap", "longPress",
        "inputText", "swipe", "pressBack", "pressHome"
    )

    /**
     * 执行本地工具
     */
    suspend fun executeLocal(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val block: suspend () -> ToolExecuteResult = {
                val toolCenter = LocalToolCenter.getInstance(context)
                val text = when (val result = toolCenter.callByMethodNameSuspend(toolName, args)) {
                    is ToolResult.Success -> result.value?.toString() ?: "执行成功"
                    is ToolResult.Error -> "错误: ${result.message}"
                    is ToolResult.PendingAuthorization -> "需要授权: ${result.operation.name}"
                }
                ToolExecuteResult(text)
            }

            if (toolName in deviceExclusiveTools) {
                deviceMutex.withLock { block() }
            } else {
                block()
            }
        }
    }

    /**
     * 执行 MCP 工具
     */
    suspend fun executeMcp(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val serverId = mcpManager.getServerIdByToolName(toolName)
                ?: return@safeExecute ToolExecuteResult("错误: 未找到工具 '$toolName' 对应的MCP服务")
            val result = mcpManager.invokeTool(serverId, toolName, args)
            if (result.success) {
                ToolExecuteResult(
                    text = result.result?.toString() ?: "执行成功",
                    serverId = serverId,
                    invokeResult = result
                )
            } else {
                ToolExecuteResult(
                    text = "错误: ${result.error}",
                    serverId = serverId,
                    invokeResult = result
                )
            }
        }
    }

    /**
     * 根据工具名自动路由执行
     */
    suspend fun execute(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            executeLocal(toolName, args)
        } else {
            executeMcp(toolName, args)
        }
    }

    /**
     * 获取指定工具的超时时间
     */
    fun getTimeoutMs(toolName: String): Long {
        return if (toolName in LONG_TIMEOUT_TOOLS) LONG_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
    }

    private suspend fun safeExecute(
        toolName: String,
        block: suspend () -> ToolExecuteResult
    ): ToolExecuteResult {
        return try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "执行工具 $toolName 失败: ${e.message}", e)
            ToolExecuteResult("错误: 执行失败 - ${e.message}")
        }
    }
}
```

- [ ] **Step 2: 创建 ToolRegistry.kt**

从 `AgentRegistry`、`LocalToolAgent.getToolDefinitions()`、`McpToolAgent.getToolDefinitions()` 提取逻辑：

```kotlin
package com.example.chat.core.agent.tool

import com.example.chat.core.agent.model.ToolScope
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具注册中心
 *
 * 管理所有可用工具定义，按 ToolScope 过滤。
 * 替代原 AgentRegistry + ToolExecutorAgent.getToolDefinitions()。
 */
@Singleton
class ToolRegistry @Inject constructor(
    private val mcpManager: MCPManager,
    private val toolExecutor: ToolExecutor
) {
    /**
     * 按 ToolScope 获取工具定义列表
     */
    fun getToolDefinitions(scope: ToolScope): List<ToolDefinition> {
        return when (scope) {
            ToolScope.LOCAL -> LocalToolProvider.getLocalTools()
            ToolScope.MCP -> mcpManager.getEnabledToolDefinitions()
            ToolScope.ALL -> LocalToolProvider.getLocalTools() + mcpManager.getEnabledToolDefinitions()
        }
    }

    /**
     * 获取本地工具的状态上下文（用于 prompt 注入）
     */
    fun getLocalStatusContext(): String {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        return if (a11yEnabled) {
            "无障碍服务状态: 已启用。analyzeImage 将直接返回 UI 树结构化数据（精确坐标），无需先调用 captureScreen 截图。"
        } else {
            "无障碍服务状态: 未启用。analyzeImage 需要配合 captureScreen 截图使用，通过视觉模型分析图片。"
        }
    }

    /**
     * 获取本地工具能力摘要（用于主 agent 的能力域描述）
     */
    fun getLocalToolSummary(): String {
        val tools = LocalToolProvider.getLocalTools()
        val toolNames = tools.joinToString("、") { it.function.name }
        return "能力概览：$toolNames\n工具数量：${tools.size}个"
    }

    /**
     * 获取 MCP 工具能力摘要
     */
    fun getMcpToolSummary(): String {
        val tools = mcpManager.getEnabledToolDefinitions()
        if (tools.isEmpty()) return "当前无已启用的MCP服务"
        val toolNames = tools.joinToString("、") { it.function.name }
        return "可用工具：$toolNames\n工具数量：${tools.size}个"
    }

    /**
     * 获取工具执行器
     */
    fun getToolExecutor(): ToolExecutor = toolExecutor
}
```

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/tool/
git commit -m "feat(agent): add ToolExecutor and ToolRegistry

ToolExecutor unifies local + MCP tool execution with device mutex.
ToolRegistry manages tool definitions filtered by ToolScope."
```

---

## Task 3: 子 agent 层

**Files:**
- Create: `app/src/main/java/com/example/chat/core/agent/sub/SubAgentOutputParser.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/sub/SubAgentPromptBuilder.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/sub/SubAgentPlanner.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/sub/SubAgent.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/sub/SubAgentSpawner.kt`

**依赖：** Task 1 + Task 2 完成

- [ ] **Step 1: 创建 SubAgentOutputParser.kt**

```kotlin
package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * 子 agent 输出解析器
 *
 * 解析 LLM 输出为 tool_call 或 finish 动作。
 * 复用 ReActOutputParser 的 JSON 提取和修复逻辑。
 */
class SubAgentOutputParser(private val gson: Gson) {

    companion object {
        private const val TAG = "SubAgentOutputParser"
    }

    data class ParsedOutput(val thought: String, val action: AgentAction?)

    fun parse(content: String): ParsedOutput {
        val jsonStr = extractJson(content)

        // 第一次尝试
        try {
            val json = gson.fromJson(jsonStr, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (_: Exception) {}

        // 第二次尝试：修复引号
        try {
            val repaired = repairJsonQuotes(jsonStr)
            val json = gson.fromJson(repaired, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 解析失败: ${e.message}")
        }

        // Fallback
        val naturalText = content.substringBefore("{").trim()
        val fallbackAnswer = if (naturalText.length > 10) naturalText else "执行遇到问题，需要重新尝试"
        return ParsedOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
    }

    private fun parseJsonObject(json: JsonObject, originalContent: String): ParsedOutput {
        val thought = json.get("thought")?.asString ?: originalContent
        val actionObj = json.getAsJsonObject("action")

        val action = if (actionObj != null) {
            when (actionObj.get("type")?.asString) {
                "tool_call" -> {
                    val tool = actionObj.get("tool")?.asString ?: ""
                    val args = if (actionObj.has("args")) {
                        @Suppress("UNCHECKED_CAST")
                        gson.fromJson(actionObj.get("args"), Map::class.java) as? Map<String, Any?>
                            ?: emptyMap()
                    } else emptyMap()
                    AgentAction.ToolCall(tool, args)
                }
                "finish" -> {
                    val answer = actionObj.get("answer")?.asString ?: thought
                    AgentAction.Finish(answer)
                }
                else -> null
            }
        } else null

        return ParsedOutput(thought, action)
    }

    private fun extractJson(content: String): String {
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }
        val jsonRegex = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }
        return content
    }

    private fun repairJsonQuotes(json: String): String {
        val sb = StringBuilder(json)
        var i = 0
        var inString = false
        while (i < sb.length) {
            val c = sb[i]
            if (c == '\\' && i + 1 < sb.length) { i += 2; continue }
            if (c == '"') {
                if (!inString) {
                    inString = true
                } else {
                    val afterQuote = sb.substring(i + 1).trimStart()
                    if (afterQuote.isEmpty() || afterQuote[0] in charArrayOf(',', '}', ']', ':')) {
                        inString = false
                    } else {
                        sb.replace(i, i + 1, "\\\"")
                        i += 2; continue
                    }
                }
            }
            i++
        }
        return sb.toString()
    }
}
```

- [ ] **Step 2: 创建 SubAgentPromptBuilder.kt**

```kotlin
package com.example.chat.core.agent.sub

import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson

/**
 * 子 agent Prompt 构建器
 *
 * 构建子 agent 的 system prompt（含具体工具定义）和 user prompt。
 */
class SubAgentPromptBuilder(
    private val gson: Gson,
    private val agentSkillLoader: AgentSkillLoader
) {
    companion object {
        private const val MAX_OBSERVATION_LENGTH = 8000
    }

    /**
     * 构建子 agent 的 system prompt
     */
    fun buildSystemPrompt(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        statusContext: String? = null
    ): String {
        val sb = StringBuilder()

        sb.appendLine("你是一个任务执行 agent。通过调用工具完成分配的任务。")
        sb.appendLine()
        sb.appendLine("## 你的任务")
        sb.appendLine(task.prompt)
        sb.appendLine()

        if (statusContext != null) {
            sb.appendLine("## 当前状态")
            sb.appendLine(statusContext)
            sb.appendLine()
        }

        // 加载对应 scope 的 skill 指导
        val skillId = when (task.toolScope) {
            com.example.chat.core.agent.model.ToolScope.LOCAL -> "local_agent"
            com.example.chat.core.agent.model.ToolScope.MCP -> "mcp_agent"
            com.example.chat.core.agent.model.ToolScope.ALL -> "local_agent"
        }
        val skill = agentSkillLoader.loadSkill(skillId)
        if (skill != null) {
            sb.appendLine("## 工作指南")
            sb.appendLine(skill)
            sb.appendLine()
        }

        sb.appendLine("## 可用工具")
        if (tools.isEmpty()) {
            sb.appendLine("暂无可用工具")
        } else {
            for (tool in tools) {
                val params = gson.toJson(tool.function.parameters)
                sb.appendLine("- ${tool.function.name}: ${tool.function.description}")
                sb.appendLine("  参数: $params")
            }
        }

        sb.appendLine()
        sb.appendLine("""## 执行规则
每步输出一个 JSON：

### 调用工具
```json
{"thought": "分析当前状态，决定下一步操作", "action": {"type": "tool_call", "tool": "工具名称", "args": {"参数": "值"}}}
```

### 任务完成
```json
{"thought": "任务已完成", "action": {"type": "finish", "answer": "完成情况的简洁总结"}}
```

## 要求
1. 每步操作后观察结果，决定下一步
2. 遇到错误时尝试替代方案
3. 任务完成后立即 finish，不要执行多余操作
4. finish 的 answer 要包含关键结果数据，因为调用方依赖你的返回值""")

        return sb.toString()
    }

    /**
     * 构建子 agent 的 user prompt（含 scratchpad）
     */
    fun buildUserPrompt(
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        val recentSteps = scratchpad.takeLast(3)
        if (recentSteps.isNotEmpty()) {
            sb.appendLine("## 已执行的步骤")
            if (scratchpad.size > 3) {
                sb.appendLine("（更早的 ${scratchpad.size - 3} 步已省略）")
            }
            for (step in recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                if (step.action is AgentAction.ToolCall) {
                    sb.appendLine("Action: tool_call(${step.action.tool})")
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(MAX_OBSERVATION_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        sb.appendLine("请输出第 $stepIndex 步的 JSON：")
        return sb.toString()
    }
}
```

- [ ] **Step 3: 创建 SubAgentPlanner.kt**

```kotlin
package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.PlanResult
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.react.ReActLLMCaller
import com.example.chat.core.protocol.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 子 agent 规划器
 *
 * 构建 prompt → 调 LLM → 解析输出 → 返回 PlanResult
 */
class SubAgentPlanner(
    private val promptBuilder: SubAgentPromptBuilder,
    private val llmCaller: ReActLLMCaller,
    private val outputParser: SubAgentOutputParser
) {
    companion object {
        private const val TAG = "SubAgentPlanner"
    }

    suspend fun plan(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        scratchpad: List<ReActStep>,
        stepIndex: Int,
        statusContext: String? = null
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== SubAgent Plan Step $stepIndex/${task.maxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)
        val userPrompt = promptBuilder.buildUserPrompt(scratchpad, stepIndex)

        val llmResult = llmCaller.call(systemPrompt, userPrompt)
        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return@withContext PlanResult(
                thought = "工具执行遇到问题",
                action = null,
                tokensUsed = 0
            )
        }

        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "SubAgent Thought: ${parsed.thought}")

        PlanResult(
            thought = parsed.thought,
            action = parsed.action,
            tokensUsed = llmResult.tokensUsed
        )
    }
}
```

- [ ] **Step 4: 创建 SubAgent.kt**

```kotlin
package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.ReviewDecision
import com.example.chat.core.agent.model.SubAgentResult
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.react.ReActReviewer
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * 子 agent —— 独立 ReAct 循环
 *
 * 每次 spawn 创建新实例，任务完成后 GC 回收。
 * 拥有独立的 TAO（Thought-Action-Observation）循环，
 * 直接调用工具（tool_call），完成后返回结果摘要。
 */
class SubAgent(
    private val task: SubAgentTask,
    private val planner: SubAgentPlanner,
    private val reviewer: ReActReviewer,
    private val toolExecutor: ToolExecutor,
    private val toolRegistry: ToolRegistry,
    private val gson: Gson,
    private val agentIndex: Int? = null
) {
    companion object {
        private const val TAG = "SubAgent"
    }

    /**
     * 运行子 agent 的 TAO 循环
     *
     * @param parentStepIndex 父 agent 的当前步骤索引（用于回调）
     * @param callback 可选的 agent 回调
     */
    suspend fun run(
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): SubAgentResult = withContext(Dispatchers.IO) {
        val tools = toolRegistry.getToolDefinitions(task.toolScope)
        val statusContext = if (task.toolScope != com.example.chat.core.agent.model.ToolScope.MCP) {
            toolRegistry.getLocalStatusContext()
        } else null

        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()
        val subReviewer = ReActReviewer() // 子 agent 独立的 reviewer 实例

        for (stepIndex in 1..task.maxSteps) {
            val stepStart = System.currentTimeMillis()

            // 1. Plan
            val planResult = planner.plan(task, tools, scratchpad, stepIndex, statusContext)
            totalTokens += planResult.tokensUsed
            callback?.onSubAgentProgress(parentStepIndex, stepIndex, planResult.thought)

            val action = planResult.action

            // 2. Finish 或无法解析
            if (action == null || action is AgentAction.Finish) {
                val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)

                return@withContext SubAgentResult(
                    summary = answer,
                    toolCalls = allToolCalls,
                    steps = steps,
                    tokensUsed = totalTokens,
                    success = true,
                    agentIndex = agentIndex
                )
            }

            // 3. Execute tool_call
            if (action is AgentAction.ToolCall) {
                callback?.onSubAgentToolCall(parentStepIndex, action.tool, gson.toJson(action.args))

                val timeoutMs = toolExecutor.getTimeoutMs(action.tool)
                val observation = withTimeoutOrNull(timeoutMs) {
                    val result = toolExecutor.execute(action.tool, action.args)

                    // 记录工具调用
                    allToolCalls.add(ResponseToolCall(
                        id = UUID.randomUUID().toString(),
                        name = action.tool,
                        arguments = gson.toJson(action.args),
                        result = result.text,
                        isSuccess = !result.text.startsWith("错误:")
                    ))

                    result.text
                } ?: "错误: 工具执行超时"

                // 4. Review（构造兼容参数）
                val reviewAction = AgentAction.ToolCall(action.tool, action.args)
                val decision = reviewToolCall(subReviewer, planResult.thought, action, observation, scratchpad)

                when (decision) {
                    is ReviewDecision.Continue -> {
                        Log.d(TAG, "SubAgent Observation: ${observation.take(200)}")
                        val step = ReActStep(stepIndex, planResult.thought, action, observation,
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                    }
                    is ReviewDecision.Retry -> {
                        Log.d(TAG, "SubAgent Retry: ${decision.reason}")
                        val retryObservation = withTimeoutOrNull(timeoutMs) {
                            val result = toolExecutor.execute(action.tool, action.args)
                            allToolCalls.add(ResponseToolCall(
                                id = UUID.randomUUID().toString(),
                                name = action.tool,
                                arguments = gson.toJson(action.args),
                                result = result.text,
                                isSuccess = !result.text.startsWith("错误:")
                            ))
                            result.text
                        } ?: "错误: 工具执行超时"
                        val step = ReActStep(stepIndex, planResult.thought, action, retryObservation,
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                    }
                    is ReviewDecision.Replan -> {
                        Log.d(TAG, "SubAgent Replan: ${decision.feedback}")
                        val step = ReActStep(stepIndex, planResult.thought, action,
                            "${observation}\n[审查反馈] ${decision.feedback}",
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                    }
                }
            }
        }

        // 超过最大步数
        Log.w(TAG, "SubAgent 超过最大步数 ${task.maxSteps}")
        val lastThought = steps.lastOrNull()?.thought ?: "子任务执行未完成"
        SubAgentResult(
            summary = buildPartialSummary(steps, lastThought),
            toolCalls = allToolCalls,
            steps = steps,
            tokensUsed = totalTokens,
            success = false,
            agentIndex = agentIndex
        )
    }

    /**
     * 审查工具调用结果（复用 ReActReviewer 规则）
     */
    private fun reviewToolCall(
        reviewer: ReActReviewer,
        thought: String,
        action: AgentAction.ToolCall,
        observation: String,
        scratchpad: List<ReActStep>
    ): ReviewDecision {
        // 复用规则驱动的审查逻辑
        if (observation.startsWith("错误:") || observation.startsWith("错误：")) {
            val toolKey = "sub:${action.tool}"
            return ReviewDecision.Retry("工具执行出错，重试一次: $observation")
        }
        if (observation.isBlank() || observation.length < 5) {
            return ReviewDecision.Replan("工具返回空结果，请换用其他方式")
        }
        if (observation.contains("需要授权")) {
            return ReviewDecision.Replan("工具需要用户授权，请换用其他方式或直接回答")
        }
        if (observation.contains("超时")) {
            return ReviewDecision.Replan("工具执行超时，请简化请求或换用其他方式")
        }
        return ReviewDecision.Continue
    }

    private fun buildPartialSummary(steps: List<ReActStep>, lastThought: String): String {
        val sb = StringBuilder()
        sb.appendLine("任务未完全完成。已执行 ${steps.size} 步:")
        for (step in steps.takeLast(3)) {
            sb.appendLine("- Step ${step.index}: ${step.thought.take(100)}")
            if (step.observation != null) {
                sb.appendLine("  结果: ${step.observation.take(200)}")
            }
        }
        sb.appendLine("最后状态: $lastThought")
        return sb.toString()
    }
}
```

- [ ] **Step 5: 创建 SubAgentSpawner.kt**

```kotlin
package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.SubAgentResult
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.react.ReActLLMCaller
import com.example.chat.core.agent.react.ReActReviewer
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.google.gson.Gson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 子 agent 工厂 + 生命周期管理
 *
 * 负责创建 SubAgent 实例，注入工具集，启动运行，收集结果。
 * 支持单个和并行 spawn。
 */
@Singleton
class SubAgentSpawner @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val toolExecutor: ToolExecutor,
    private val llmCaller: ReActLLMCaller,
    private val agentSkillLoader: AgentSkillLoader,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "SubAgentSpawner"
    }

    /**
     * 创建并运行单个子 agent
     */
    suspend fun spawn(
        task: SubAgentTask,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): SubAgentResult {
        Log.d(TAG, "Spawning sub-agent: scope=${task.toolScope}, maxSteps=${task.maxSteps}")
        callback?.onSubAgentStart(parentStepIndex, task)

        val outputParser = SubAgentOutputParser(gson)
        val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader)
        val planner = SubAgentPlanner(promptBuilder, llmCaller, outputParser)
        val reviewer = ReActReviewer()

        val subAgent = SubAgent(
            task = task,
            planner = planner,
            reviewer = reviewer,
            toolExecutor = toolExecutor,
            toolRegistry = toolRegistry,
            gson = gson
        )

        val result = withTimeoutOrNull(task.timeoutMs) {
            subAgent.run(parentStepIndex, callback)
        } ?: SubAgentResult(
            summary = "子 agent 执行超时（${task.timeoutMs / 1000}秒）",
            success = false
        )

        callback?.onSubAgentResult(parentStepIndex, result)
        Log.d(TAG, "Sub-agent completed: success=${result.success}, tokens=${result.tokensUsed}")
        return result
    }

    /**
     * 并行创建并运行多个子 agent
     */
    suspend fun spawnParallel(
        tasks: List<SubAgentTask>,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): List<SubAgentResult> {
        Log.d(TAG, "Spawning ${tasks.size} parallel sub-agents")
        callback?.onParallelStart(parentStepIndex, tasks)

        val results = coroutineScope {
            tasks.mapIndexed { index, task ->
                async {
                    val indexedTask = task.copy()
                    val outputParser = SubAgentOutputParser(gson)
                    val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader)
                    val planner = SubAgentPlanner(promptBuilder, llmCaller, outputParser)
                    val reviewer = ReActReviewer()

                    val subAgent = SubAgent(
                        task = indexedTask,
                        planner = planner,
                        reviewer = reviewer,
                        toolExecutor = toolExecutor,
                        toolRegistry = toolRegistry,
                        gson = gson,
                        agentIndex = index
                    )

                    try {
                        withTimeoutOrNull(task.timeoutMs) {
                            subAgent.run(parentStepIndex, callback)
                        } ?: SubAgentResult(
                            summary = "子 agent #$index 执行超时",
                            success = false,
                            agentIndex = index
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Parallel sub-agent #$index failed: ${e.message}", e)
                        SubAgentResult(
                            summary = "子 agent #$index 执行失败: ${e.message}",
                            success = false,
                            agentIndex = index
                        )
                    }
                }
            }.awaitAll()
        }

        callback?.onParallelResult(parentStepIndex, results)
        Log.d(TAG, "Parallel sub-agents completed: ${results.count { it.success }}/${results.size} succeeded")
        return results
    }
}
```

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/sub/
git commit -m "feat(agent): add SubAgent with independent ReAct loop

SubAgent has its own TAO cycle, calls tools directly via ToolExecutor.
SubAgentSpawner manages creation, timeout, parallel execution.
SubAgentPlanner/PromptBuilder/OutputParser handle the LLM interaction."
```

---

## Task 4: 编排层（OrchestratorAgent）

**Files:**
- Create: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorOutputParser.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPromptBuilder.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPlanner.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorAgent.kt`

**依赖：** Task 1 + Task 2 + Task 3 完成

- [ ] **Step 1: 创建 OrchestratorOutputParser.kt**

```kotlin
package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ToolScope
import com.google.gson.Gson
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent 输出解析器
 *
 * 解析 LLM 输出为 spawn_agent / spawn_parallel / finish 动作。
 */
@Singleton
class OrchestratorOutputParser @Inject constructor(private val gson: Gson) {

    companion object {
        private const val TAG = "OrchestratorOutputParser"
    }

    data class ParsedOutput(val thought: String, val action: AgentAction?)

    fun parse(content: String): ParsedOutput {
        val jsonStr = extractJson(content)

        try {
            val json = gson.fromJson(jsonStr, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (_: Exception) {}

        try {
            val repaired = repairJsonQuotes(jsonStr)
            val json = gson.fromJson(repaired, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 解析失败: ${e.message}")
        }

        val naturalText = content.substringBefore("{").trim()
        val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
        return ParsedOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
    }

    private fun parseJsonObject(json: JsonObject, originalContent: String): ParsedOutput {
        val thought = json.get("thought")?.asString ?: originalContent
        val actionObj = json.getAsJsonObject("action")

        val action = if (actionObj != null) {
            when (actionObj.get("type")?.asString) {
                "spawn_agent" -> {
                    val prompt = actionObj.get("prompt")?.asString ?: ""
                    val toolScope = ToolScope.fromString(actionObj.get("tool_scope")?.asString ?: "all")
                    val maxSteps = actionObj.get("max_steps")?.asInt ?: 10
                    AgentAction.SpawnAgent(prompt, toolScope, maxSteps)
                }
                "spawn_parallel" -> {
                    val agentsArray = actionObj.getAsJsonArray("agents")
                    val agents = agentsArray?.map { elem ->
                        val obj = elem.asJsonObject
                        AgentAction.SpawnAgent(
                            prompt = obj.get("prompt")?.asString ?: "",
                            toolScope = ToolScope.fromString(obj.get("tool_scope")?.asString ?: "all"),
                            maxSteps = obj.get("max_steps")?.asInt ?: 10
                        )
                    } ?: emptyList()
                    AgentAction.SpawnParallel(agents)
                }
                "finish" -> {
                    val answer = actionObj.get("answer")?.asString ?: thought
                    AgentAction.Finish(answer)
                }
                else -> null
            }
        } else null

        return ParsedOutput(thought, action)
    }

    private fun extractJson(content: String): String {
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }
        val jsonRegex = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }
        return content
    }

    private fun repairJsonQuotes(json: String): String {
        val sb = StringBuilder(json)
        var i = 0
        var inString = false
        while (i < sb.length) {
            val c = sb[i]
            if (c == '\\' && i + 1 < sb.length) { i += 2; continue }
            if (c == '"') {
                if (!inString) {
                    inString = true
                } else {
                    val afterQuote = sb.substring(i + 1).trimStart()
                    if (afterQuote.isEmpty() || afterQuote[0] in charArrayOf(',', '}', ']', ':')) {
                        inString = false
                    } else {
                        sb.replace(i, i + 1, "\\\"")
                        i += 2; continue
                    }
                }
            }
            i++
        }
        return sb.toString()
    }
}
```

- [ ] **Step 2: 创建 OrchestratorPromptBuilder.kt**

```kotlin
package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.prompt.ReActPromptRuntime
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent Prompt 构建器
 *
 * 构建主编排器的 system prompt（能力域摘要模式）和 user prompt。
 */
@Singleton
class OrchestratorPromptBuilder @Inject constructor(
    private val reactPromptRuntime: ReActPromptRuntime,
    private val agentSkillLoader: AgentSkillLoader,
    private val toolRegistry: ToolRegistry
) {
    companion object {
        private const val MAX_OBSERVATION_LENGTH = 8000
    }

    /**
     * 构建主 agent 的 system prompt
     *
     * 使用 orchestrator_system 模板，注入能力域摘要而非具体工具参数
     */
    fun buildSystemPrompt(
        role: BotRole,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList()
    ): String {
        // 构建能力域描述
        val capabilityDescriptions = buildCapabilityDescriptions()

        // 加载编排 skill
        val orchestratorSkill = agentSkillLoader.loadSkill("orchestrator_agent")

        // 使用 ReActPromptRuntime 渲染通用部分（时间/位置/记忆）
        val sections = mutableMapOf<String, Any>()

        // 位置时间部分 - 通过 renderSystemPrompt 的 sections 机制
        // 使用空 agents 列表调用 renderSystemPrompt，但我们实际上需要替换 agentDescriptions
        sections["agentDescriptions"] = capabilityDescriptions
        sections["maxSteps"] = maxSteps.toString()

        // 复用 ReActPromptRuntime 的渲染能力
        val systemPrompt = reactPromptRuntime.renderOrchestratorPrompt(
            role = role,
            capabilityDescriptions = capabilityDescriptions,
            maxSteps = maxSteps,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            toolRecords = toolRecords
        )

        return if (orchestratorSkill != null) {
            "$systemPrompt\n\n$orchestratorSkill"
        } else {
            systemPrompt
        }
    }

    /**
     * 构建能力域描述（取代旧的 agentDescriptions）
     */
    private fun buildCapabilityDescriptions(): String {
        val sb = StringBuilder()

        // LOCAL 能力域
        sb.appendLine("### local — 本地设备操作")
        sb.appendLine(toolRegistry.getLocalToolSummary())
        sb.appendLine("当前状态：${toolRegistry.getLocalStatusContext()}")

        val localSkill = agentSkillLoader.loadSkill("local_agent")
        if (localSkill != null) {
            sb.appendLine()
            sb.appendLine("工作指南：")
            sb.appendLine(localSkill)
        }

        // MCP 能力域
        sb.appendLine()
        sb.appendLine("### mcp — 外部MCP服务")
        sb.appendLine(toolRegistry.getMcpToolSummary())

        return sb.toString()
    }

    /**
     * 构建 user prompt
     */
    fun buildUserPrompt(
        userMessage: String,
        conversationHistory: ConversationContext,
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        val recentMessages = conversationHistory.messages.takeLast(6)
        if (recentMessages.isNotEmpty()) {
            sb.appendLine("## 对话历史")
            for (msg in recentMessages) {
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                sb.appendLine("$sender: ${msg.content}")
            }
            sb.appendLine()
        }

        val recentSteps = scratchpad.takeLast(3)
        if (recentSteps.isNotEmpty()) {
            sb.appendLine("## 已执行的步骤")
            if (scratchpad.size > 3) {
                sb.appendLine("（更早的 ${scratchpad.size - 3} 步已省略）")
            }
            for (step in recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                when (step.action) {
                    is AgentAction.SpawnAgent -> {
                        sb.appendLine("Action: spawn_agent(scope=${step.action.toolScope})")
                    }
                    is AgentAction.SpawnParallel -> {
                        sb.appendLine("Action: spawn_parallel(${step.action.agents.size} agents)")
                    }
                    else -> {}
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(MAX_OBSERVATION_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        sb.appendLine("## 用户消息")
        sb.appendLine(userMessage)
        sb.appendLine()
        sb.appendLine("请输出第 $stepIndex 步的 JSON：")

        return sb.toString()
    }

    /**
     * 构建归纳润色 Prompt（复用旧逻辑）
     */
    fun buildSummarizePrompt(
        role: BotRole,
        reactResult: String,
        conversationContext: String = "",
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap()
    ): String {
        return reactPromptRuntime.renderSummarizePrompt(
            role = role,
            reactResult = reactResult,
            conversationContext = conversationContext,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            behaviorParams = behaviorParams
        )
    }
}
```

- [ ] **Step 3: 创建 OrchestratorPlanner.kt**

```kotlin
package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.PlanResult
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.react.ReActLLMCaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent 规划器
 *
 * 构建 prompt → 调 LLM → 解析输出 → 返回 PlanResult
 */
@Singleton
class OrchestratorPlanner @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: ReActLLMCaller,
    private val outputParser: OrchestratorOutputParser
) {
    companion object {
        private const val TAG = "OrchestratorPlanner"
    }

    suspend fun plan(
        input: AgentInput,
        config: AgentConfig,
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Plan Step $stepIndex/${config.globalMaxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            maxSteps = config.globalMaxSteps,
            locationInfo = input.locationInfo
        )
        val userPrompt = promptBuilder.buildUserPrompt(
            userMessage = input.userMessage,
            conversationHistory = input.conversationContext,
            scratchpad = scratchpad,
            stepIndex = stepIndex
        )

        val llmResult = llmCaller.call(systemPrompt, userPrompt)
        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return@withContext PlanResult(
                thought = "抱歉，处理时遇到问题",
                action = null,
                tokensUsed = 0
            )
        }

        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "Orchestrator Thought: ${parsed.thought}")

        PlanResult(
            thought = parsed.thought,
            action = parsed.action,
            tokensUsed = llmResult.tokensUsed
        )
    }
}
```

- [ ] **Step 4: 创建 OrchestratorAgent.kt**

```kotlin
package com.example.chat.core.agent.orchestrator

import android.content.Context
import com.example.chat.core.agent.BaseAgent
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.react.ReActSummarizer
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主编排器 Agent
 *
 * TAO 循环，决定 spawn_agent / spawn_parallel / finish。
 * 替代原 ReActAgent。
 */
@Singleton
class OrchestratorAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val planner: OrchestratorPlanner,
    private val summarizer: ReActSummarizer,
    private val spawner: SubAgentSpawner,
    private val gson: Gson
) : BaseAgent() {

    override val id: String = "orchestrator_agent"
    override val name: String = "编排器Agent"
    override val description: String = "主编排器，通过委派子Agent完成复杂任务"

    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()
        val maxSteps = config.globalMaxSteps

        for (stepIndex in 1..maxSteps) {
            val stepStart = System.currentTimeMillis()

            // 1. Plan
            val planResult = planner.plan(input, config, scratchpad, stepIndex)
            totalTokens += planResult.tokensUsed
            agentCallback?.onThought(stepIndex, planResult.thought)

            val action = planResult.action

            // 2. Finish 或无法解析
            if (action == null || action is AgentAction.Finish) {
                val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)

                val completionContext = buildCompletionContext(scratchpad, answer)
                val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 3. Execute: SpawnAgent
            agentCallback?.onActionStart(stepIndex, action)

            when (action) {
                is AgentAction.SpawnAgent -> {
                    val task = SubAgentTask(
                        prompt = action.prompt,
                        toolScope = action.toolScope,
                        maxSteps = action.maxSteps.coerceAtMost(config.subAgentMaxSteps),
                        timeoutMs = config.subAgentTimeoutMs
                    )

                    // 通知工具执行回调
                    toolExecutionCallback?.onToolStart("spawn_agent", gson.toJson(mapOf(
                        "prompt" to action.prompt.take(100),
                        "scope" to action.toolScope.name
                    )))

                    val result = spawner.spawn(task, stepIndex, agentCallback)
                    totalTokens += result.tokensUsed
                    allToolCalls.addAll(result.toolCalls)

                    // 将子 agent 的工具调用逐个通知回调
                    for (tc in result.toolCalls) {
                        toolExecutionCallback?.onToolStart(tc.name, tc.arguments)
                        toolExecutionCallback?.onToolResult(
                            tc.name, tc.result ?: "", !tc.isSuccess
                        )
                    }

                    val observation = result.summary
                    agentCallback?.onObservation(stepIndex, observation)

                    val step = ReActStep(stepIndex, planResult.thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }

                is AgentAction.SpawnParallel -> {
                    val tasks = action.agents.map { spawnAction ->
                        SubAgentTask(
                            prompt = spawnAction.prompt,
                            toolScope = spawnAction.toolScope,
                            maxSteps = spawnAction.maxSteps.coerceAtMost(config.subAgentMaxSteps),
                            timeoutMs = config.subAgentTimeoutMs
                        )
                    }

                    toolExecutionCallback?.onToolStart("spawn_parallel", gson.toJson(mapOf(
                        "count" to tasks.size
                    )))

                    val results = spawner.spawnParallel(tasks, stepIndex, agentCallback)
                    for (result in results) {
                        totalTokens += result.tokensUsed
                        allToolCalls.addAll(result.toolCalls)

                        for (tc in result.toolCalls) {
                            toolExecutionCallback?.onToolStart(tc.name, tc.arguments)
                            toolExecutionCallback?.onToolResult(
                                tc.name, tc.result ?: "", !tc.isSuccess
                            )
                        }
                    }

                    // 合并所有并行结果为一条 observation
                    val observation = results.mapIndexed { index, result ->
                        "[子agent ${index + 1}] ${result.summary}"
                    }.joinToString("\n")

                    agentCallback?.onObservation(stepIndex, observation)

                    val step = ReActStep(stepIndex, planResult.thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }

                else -> {
                    // 不应该到这里（ToolCall 是子 agent 专用）
                    logW("Unexpected action type in orchestrator: ${action::class.simpleName}")
                    val step = ReActStep(stepIndex, planResult.thought, action, "错误: 不支持的动作类型",
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
            }
        }

        logW("超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        val completionContext = buildCompletionContext(scratchpad, lastThought)
        val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
        AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
    }

    private fun buildCompletionContext(scratchpad: List<ReActStep>, finishAnswer: String): String {
        if (scratchpad.isEmpty()) return finishAnswer
        val sb = StringBuilder()
        sb.appendLine("## 已完成的操作步骤")
        for (step in scratchpad) {
            sb.appendLine("步骤${step.index}: ${step.thought}")
            if (step.observation != null) {
                sb.appendLine("执行结果: ${step.observation.take(3000)}")
            }
        }
        sb.appendLine()
        sb.appendLine("## 最终结论")
        sb.appendLine(finishAnswer)
        return sb.toString()
    }
}
```

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/orchestrator/
git commit -m "feat(agent): add OrchestratorAgent as main coordinator

OrchestratorAgent runs TAO loop with spawn_agent/spawn_parallel/finish.
OrchestratorPlanner builds prompts with capability summaries.
OrchestratorOutputParser handles spawn_agent/spawn_parallel/finish parsing."
```

---

## Task 5: Prompt 模板文件

**Files:**
- Create: `app/src/main/assets/prompts/orchestrator_system_template.json`
- Create: `app/src/main/assets/prompts/subagent_system_template.json`
- Create: `app/src/main/assets/skills/orchestrator_agent.md`
- Modify: `app/src/main/java/com/example/chat/core/prompt/ReActPromptRuntime.kt`

**依赖：** Task 4 完成

- [ ] **Step 1: 创建 orchestrator_system_template.json**

```json
{
  "id": "orchestrator_system",
  "name": "编排器系统模板",
  "description": "主编排器的系统 Prompt，注入能力域摘要而非具体工具参数",
  "category": "CHAT",
  "version": "1.0.0",
  "template": "{{locationTimeSection}}\n\n你是一个任务编排器。你的职责是理解用户需求，将任务分解并委派给子 agent 执行。\n\n{{memorySection}}\n\n{{toolContextSection}}\n\n## 可用能力域\n{{capabilityDescriptions}}\n\n## 你的行动方式\n\n每步输出一个 JSON：\n\n### 委派子 agent 执行任务\n```json\n{\"thought\": \"分析和推理过程\", \"action\": {\"type\": \"spawn_agent\", \"prompt\": \"清晰的任务描述\", \"tool_scope\": \"local\", \"max_steps\": 10}}\n```\n\n### 并行委派多个子 agent\n```json\n{\"thought\": \"这些任务互不依赖\", \"action\": {\"type\": \"spawn_parallel\", \"agents\": [{\"prompt\": \"任务1\", \"tool_scope\": \"local\", \"max_steps\": 5}, {\"prompt\": \"任务2\", \"tool_scope\": \"mcp\", \"max_steps\": 5}]}}\n```\n\n### 直接回答（无需工具）\n```json\n{\"thought\": \"可以直接回答\", \"action\": {\"type\": \"finish\", \"answer\": \"最终回答\"}}\n```\n\n## 编排规则\n1. 复杂任务拆分成独立子任务，每个子任务一个子 agent\n2. 子 agent 无法看到对话历史，prompt 中必须包含所有必要信息和上下文\n3. 如果 B 依赖 A 的结果，先 spawn A，拿到结果后将 A 的结果写入 B 的 prompt\n4. 无依赖关系的任务用 spawn_parallel 并行执行\n5. 简单问题（闲聊、知识问答）直接 finish，不要过度分解\n6. 最多执行 {{maxSteps}} 步，尽量少步完成",
  "variables": [
    {"name": "locationTimeSection", "type": "STRING", "required": false, "defaultValue": ""},
    {"name": "memorySection", "type": "STRING", "required": false, "defaultValue": ""},
    {"name": "toolContextSection", "type": "STRING", "required": false, "defaultValue": ""},
    {"name": "capabilityDescriptions", "type": "STRING", "required": true, "description": "能力域摘要"},
    {"name": "maxSteps", "type": "STRING", "required": true}
  ],
  "metadata": {"author": "system", "tags": ["orchestrator", "system", "agent"]}
}
```

- [ ] **Step 2: 创建 orchestrator_agent.md**

```markdown
## 编排策略

### 何时直接 finish
- 闲聊、问候、知识问答
- 不需要任何工具的纯对话

### 何时 spawn_agent
- 需要执行设备操作（截图、点击、输入、启动应用）
- 需要调用外部 MCP 服务
- 需要多步操作才能完成的任务

### 何时 spawn_parallel
- 多个查询互不依赖（如同时查多个城市天气）
- 获取不同来源的信息进行对比

### Prompt 编写规则
给子 agent 的 prompt 必须：
1. 包含完整的任务描述，不依赖对话历史
2. 如果依赖前一步结果，将结果数据写入 prompt
3. 明确期望的输出格式和关键信息
4. 简洁明了，不要冗余

### 步数建议
- 简单查询: max_steps=5
- 中等操作: max_steps=10
- 复杂设备自动化: max_steps=15
```

- [ ] **Step 3: 在 ReActPromptRuntime 中添加 renderOrchestratorPrompt 方法**

在 `ReActPromptRuntime.kt` 文件末尾（`buildFallbackSummarizePrompt` 方法之后，类的闭合花括号之前）添加：

```kotlin
    companion object {
        // ... 保留现有常量 ...
        const val ORCHESTRATOR_SYSTEM = "orchestrator_system"
    }

    /**
     * 渲染编排器系统模板
     *
     * 使用能力域摘要替代具体工具参数
     */
    fun renderOrchestratorPrompt(
        role: BotRole,
        capabilityDescriptions: String,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList()
    ): String {
        val sections = mutableMapOf<String, Any>()
        val errors = mutableListOf<String>()

        // 1. 位置时间部分
        val locationTimeContext = if (locationInfo != null) {
            variableResolver.resolveLocationContext(locationInfo)
        } else {
            variableResolver.resolveTimeContext()
        }
        val locationTimeResult = promptRuntime.render(PromptRuntime.CHAT_LOCATION_TIME, locationTimeContext)
        if (locationTimeResult.success) {
            sections["locationTimeSection"] = locationTimeResult.result
        } else {
            errors.addAll(locationTimeResult.errors)
        }

        // 2. 记忆线索部分
        if (memoryFragments.isNotEmpty()) {
            val memoryContext = mapOf<String, Any>("hasMemory" to true, "memoryFragments" to memoryFragments)
            val memoryResult = promptRuntime.render(PromptRuntime.CHAT_MEMORY_HINTS, memoryContext)
            if (memoryResult.success) {
                sections["memorySection"] = memoryResult.result
            }
        }

        // 3. 工具执行记录部分
        if (toolRecords.isNotEmpty()) {
            val toolContext = mapOf<String, Any>("hasToolRecords" to true, "toolRecords" to toolRecords)
            val toolResult = promptRuntime.render(PromptRuntime.CHAT_TOOL_CONTEXT, toolContext)
            if (toolResult.success) {
                sections["toolContextSection"] = toolResult.result
            }
        }

        // 4. 能力域描述
        sections["capabilityDescriptions"] = capabilityDescriptions
        sections["maxSteps"] = maxSteps.toString()

        if (errors.isNotEmpty()) {
            Log.w(TAG, "Orchestrator system prompt render errors: $errors")
        }

        val result = promptRuntime.render(ORCHESTRATOR_SYSTEM, sections)
        if (result.success) {
            return result.result
        }

        // 降级 fallback
        Log.w(TAG, "Orchestrator system template render failed, using fallback")
        return buildFallbackOrchestratorPrompt(capabilityDescriptions, maxSteps)
    }

    private fun buildFallbackOrchestratorPrompt(capabilityDescriptions: String, maxSteps: Int): String {
        return """你是一个任务编排器。你的职责是理解用户需求，将任务分解并委派给子 agent 执行。

## 可用能力域
$capabilityDescriptions

## 你的行动方式
每步输出 JSON，支持 spawn_agent / spawn_parallel / finish。
最多执行 $maxSteps 步。简单问题直接 finish。"""
    }
```

同时将 companion object 中的 `REACT_SYSTEM` 和 `REACT_SUMMARIZE` 常量保留。

- [ ] **Step 4: Commit**

```bash
git add app/src/main/assets/prompts/orchestrator_system_template.json
git add app/src/main/assets/skills/orchestrator_agent.md
git add app/src/main/java/com/example/chat/core/prompt/ReActPromptRuntime.kt
git commit -m "feat(agent): add orchestrator prompt templates and skill

Add orchestrator_system_template.json for capability-summary prompts.
Add orchestrator_agent.md skill with orchestration guidelines.
Extend ReActPromptRuntime with renderOrchestratorPrompt method."
```

---

## Task 6: 接入层适配

**Files:**
- Modify: `app/src/main/java/com/example/chat/di/AppModule.kt`
- Modify: `app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt`

**依赖：** Task 1-5 全部完成

- [ ] **Step 1: 修改 AppModule.kt**

在 `provideChatCoordinator` 方法中，将 `reActAgent: com.example.chat.core.agent.react.ReActAgent` 改为 `orchestratorAgent: com.example.chat.core.agent.orchestrator.OrchestratorAgent`：

将 AppModule.kt 中的这段：
```kotlin
    // ChatCoordinator - 聊天协调器（ReAct Agent 版本）
    @Provides
    @Singleton
    fun provideChatCoordinator(
        responseGenerator: ResponseGenerator,
        intentRecognizer: IntentRecognizer,
        intentLLMRecognizer: IntentLLMRecognizer,
        intentProcessorFactory: IntentProcessorFactory,
        roleManager: RoleManager,
        mcpManager: MCPManager,
        preferencesStorage: PreferencesStorage,
        slidingWindowMemory: SlidingWindowMemory,
        chatLogger: ChatLogger,
        messageContextBuilder: MessageContextBuilder,
        locationCache: LocationCache,
        toolContextManager: com.example.chat.core.memory.ToolContextManager,
        promptRuntime: PromptRuntime,
        reActAgent: com.example.chat.core.agent.react.ReActAgent
    ): ChatCoordinator = com.example.chat.core.chat.ReActChatCoordinator(
        responseGenerator, intentRecognizer, intentLLMRecognizer,
        intentProcessorFactory, roleManager, mcpManager,
        preferencesStorage, slidingWindowMemory, chatLogger,
        messageContextBuilder, locationCache, toolContextManager, promptRuntime,
        reActAgent
    )
```

替换为：
```kotlin
    // ChatCoordinator - 聊天协调器（Orchestrator Agent 版本）
    @Provides
    @Singleton
    fun provideChatCoordinator(
        responseGenerator: ResponseGenerator,
        intentRecognizer: IntentRecognizer,
        intentLLMRecognizer: IntentLLMRecognizer,
        intentProcessorFactory: IntentProcessorFactory,
        roleManager: RoleManager,
        mcpManager: MCPManager,
        preferencesStorage: PreferencesStorage,
        slidingWindowMemory: SlidingWindowMemory,
        chatLogger: ChatLogger,
        messageContextBuilder: MessageContextBuilder,
        locationCache: LocationCache,
        toolContextManager: com.example.chat.core.memory.ToolContextManager,
        promptRuntime: PromptRuntime,
        orchestratorAgent: com.example.chat.core.agent.orchestrator.OrchestratorAgent
    ): ChatCoordinator = com.example.chat.core.chat.ReActChatCoordinator(
        responseGenerator, intentRecognizer, intentLLMRecognizer,
        intentProcessorFactory, roleManager, mcpManager,
        preferencesStorage, slidingWindowMemory, chatLogger,
        messageContextBuilder, locationCache, toolContextManager, promptRuntime,
        orchestratorAgent
    )
```

- [ ] **Step 2: 修改 ReActChatCoordinator.kt**

将 `ReActChatCoordinator` 的构造函数中的 `reActAgent: ReActAgent` 改为 `orchestratorAgent: OrchestratorAgent`，并更新所有引用。

具体变更：

1. import 行：删除 `import com.example.chat.core.agent.react.ReActAgent`，添加 `import com.example.chat.core.agent.orchestrator.OrchestratorAgent`

2. 构造函数参数：`private val reActAgent: ReActAgent` → `private val orchestratorAgent: OrchestratorAgent`

3. `generateViaReAct` 方法中：`reActAgent.run(` → `orchestratorAgent.run(`

4. `logReActExecution` 方法中：将 `AgentAction.Delegate` 的引用更新：
   - `action is AgentAction.Delegate && tc.name == action.tool` → `action is AgentAction.ToolCall && tc.name == action.tool`（对应子 agent 的工具调用）
   - `AgentAction.Delegate -> sb.appendLine("Action: delegate(${action.agent}, ${action.tool})")` → `AgentAction.SpawnAgent -> sb.appendLine("Action: spawn_agent(scope=${action.toolScope})")`
   - `is AgentAction.Delegate -> "Step${step.index}: ${action.tool}@${action.agent} → ..."` → `is AgentAction.SpawnAgent -> "Step${step.index}: spawn(${action.toolScope}) → ..."`

5. 补充新 action 类型的日志处理：
   - `AgentAction.SpawnParallel` 和 `AgentAction.ToolCall` 的分支

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/di/AppModule.kt
git add app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt
git commit -m "feat(agent): wire OrchestratorAgent into DI and ChatCoordinator

Replace ReActAgent with OrchestratorAgent in AppModule DI bindings.
Update ReActChatCoordinator to use OrchestratorAgent.
Update log methods for new AgentAction types."
```

---

## Task 7: 清理旧代码

**Files:**
- Delete: `app/src/main/java/com/example/chat/core/agent/executor/ToolExecutorAgent.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/executor/LocalToolAgent.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/executor/McpToolAgent.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/executor/AgentRegistry.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/react/ReActPlanner.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/react/ReActPromptBuilder.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/react/ReActOutputParser.kt`
- Delete: `app/src/main/java/com/example/chat/core/agent/react/ReActAgent.kt`
- Modify: `app/src/main/java/com/example/chat/core/agent/react/ReActSummarizer.kt` (更新依赖)

**依赖：** Task 6 完成且端到端验证通过

- [ ] **Step 1: 删除 executor/ 包中的旧文件**

注意：保留 `ToolExecuteResult` 数据类，它仍被 `ToolExecutor` 使用。需要将其移至 `tool/` 包或保留在 `executor/` 中。

最简方案：将 `ToolExecuteResult` 从 `ToolExecutorAgent.kt` 提取到独立文件 `core/agent/tool/ToolExecuteResult.kt`：

```kotlin
package com.example.chat.core.agent.tool

import com.example.chat.core.protocol.InvokeResult

/**
 * 工具执行结果
 */
data class ToolExecuteResult(
    val text: String,
    val serverId: String? = null,
    val invokeResult: InvokeResult? = null
)
```

然后更新 `ToolExecutor.kt` 的 import 从 `core.agent.executor.ToolExecuteResult` 改为 `core.agent.tool.ToolExecuteResult`。

然后删除旧文件：
```bash
rm app/src/main/java/com/example/chat/core/agent/executor/ToolExecutorAgent.kt
rm app/src/main/java/com/example/chat/core/agent/executor/LocalToolAgent.kt
rm app/src/main/java/com/example/chat/core/agent/executor/McpToolAgent.kt
rm app/src/main/java/com/example/chat/core/agent/executor/AgentRegistry.kt
```

- [ ] **Step 2: 删除 react/ 包中被替代的文件**

```bash
rm app/src/main/java/com/example/chat/core/agent/react/ReActPlanner.kt
rm app/src/main/java/com/example/chat/core/agent/react/ReActPromptBuilder.kt
rm app/src/main/java/com/example/chat/core/agent/react/ReActOutputParser.kt
rm app/src/main/java/com/example/chat/core/agent/react/ReActAgent.kt
```

- [ ] **Step 3: 更新 ReActSummarizer.kt 的依赖**

`ReActSummarizer` 当前依赖 `ReActPromptBuilder`（已删除）。将其改为依赖 `OrchestratorPromptBuilder`：

```kotlin
package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.orchestrator.OrchestratorPromptBuilder
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReActSummarizer @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: ReActLLMCaller
) {
    companion object {
        private const val TAG = "ReActSummarizer"
    }

    suspend fun summarize(
        rawAnswer: String,
        role: BotRole,
        locationInfo: LocationInfo? = null
    ): String = withContext(Dispatchers.IO) {
        try {
            val summarizePrompt = promptBuilder.buildSummarizePrompt(
                role = role,
                reactResult = rawAnswer,
                locationInfo = locationInfo
            )
            val llmResult = llmCaller.call(summarizePrompt, "请根据以上信息，以你的角色风格回复用户。")
            if (llmResult == null) {
                Log.w(TAG, "Summarize LLM call failed, using raw answer")
                rawAnswer
            } else {
                val result = llmResult.content.trim()
                result.ifEmpty {
                    Log.w(TAG, "Summarize result is empty, using raw answer")
                    rawAnswer
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
            rawAnswer
        }
    }
}
```

- [ ] **Step 4: 清理 ReActPromptRuntime.kt 中不再需要的方法**

删除 `renderSystemPrompt` 方法（使用 `List<ToolExecutorAgent>` 参数的版本）和 `buildAgentDescriptions` 方法，保留 `renderOrchestratorPrompt`、`renderSummarizePrompt` 及相关方法。

同时删除 `import com.example.chat.core.agent.executor.ToolExecutorAgent`。

- [ ] **Step 5: 如果 executor/ 目录为空则删除**

```bash
rmdir app/src/main/java/com/example/chat/core/agent/executor/ 2>/dev/null || true
```

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "refactor(agent): remove old executor/handler architecture

Delete ToolExecutorAgent, LocalToolAgent, McpToolAgent, AgentRegistry.
Delete ReActPlanner, ReActPromptBuilder, ReActOutputParser, ReActAgent.
Move ToolExecuteResult to tool/ package.
Update ReActSummarizer to use OrchestratorPromptBuilder.
Clean up ReActPromptRuntime unused methods."
```

---

## Task 8: 编译验证

- [ ] **Step 1: 尝试编译项目**

```bash
cd D:/APP/chat && ./gradlew assembleDebug 2>&1 | tail -50
```

如果有编译错误，逐个修复：
- 缺失 import → 添加正确 import
- 类型不匹配 → 更新引用
- 方法签名变化 → 适配

- [ ] **Step 2: 修复所有编译错误并 commit**

```bash
git add -A
git commit -m "fix(agent): resolve compilation errors after architecture refactor"
```

---

## Self-Review 自检

### 1. Spec 覆盖检查
- [x] AgentAction 新增 SpawnAgent/SpawnParallel/ToolCall — Task 1 Step 4
- [x] SubAgentTask/SubAgentResult 数据类 — Task 1 Step 2-3
- [x] ToolExecutor 替代 LocalToolAgent/McpToolAgent — Task 2 Step 1
- [x] ToolRegistry 替代 AgentRegistry — Task 2 Step 2
- [x] SubAgent 独立 ReAct 循环 — Task 3 Step 4
- [x] SubAgentSpawner 单个/并行 — Task 3 Step 5
- [x] OrchestratorAgent 主编排器 — Task 4 Step 4
- [x] Prompt 模板文件 — Task 5 Step 1-2
- [x] DI 适配 — Task 6 Step 1
- [x] ReActChatCoordinator 适配 — Task 6 Step 2
- [x] 旧代码清理 — Task 7
- [x] 回调扩展 — Task 1 Step 5
- [x] 设备 Mutex 保护 — Task 2 Step 1

### 2. Placeholder 扫描
- 无 TBD/TODO/implement later

### 3. 类型一致性
- `SubAgentTask` 字段 (prompt, toolScope, maxSteps, timeoutMs) — 在 Task 1、Task 3、Task 4 中一致使用
- `SubAgentResult` 字段 (summary, toolCalls, steps, tokensUsed, success, agentIndex) — 一致
- `AgentAction.SpawnAgent` (prompt, toolScope, maxSteps) — 解析器和使用方一致
- `OrchestratorPromptBuilder.buildSummarizePrompt` — 在 Task 4 Step 2 定义，Task 7 Step 3 中 ReActSummarizer 使用，签名一致
