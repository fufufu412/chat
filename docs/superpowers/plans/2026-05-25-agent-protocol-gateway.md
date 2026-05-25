# Agent 通信协议 Gateway 架构重构 - 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将编排器的 Markdown 文本协议重构为 Gateway + 可插拔 Protocol 架构，实现版本化、结构化、模块化的 Agent 通信协议（Phase 1：纯重构，行为不变）。

**Architecture:** 引入 `protocol/` 层负责 LLM 输出解码，`gateway/` 层负责请求验证和动作路由到独立 Handler。OrchestratorAgent 瘦身为纯 TAO 循环 + Gateway 调用。DAG 拓扑执行从 OrchestratorAgent 提取为独立模块。

**Tech Stack:** Kotlin, Android, Coroutines

**Spec:** `docs/superpowers/specs/2026-05-25-agent-protocol-gateway-design.md`

---

## 文件结构

### 新建文件

| 文件路径 | 职责 |
|----------|------|
| `core/agent/protocol/AgentRequest.kt` | 统一请求体（AgentRequest + RequestAction + AgentSpec） |
| `core/agent/protocol/AgentResponse.kt` | 统一响应体（AgentResponse + AgentResultEntry + ResultStatus） |
| `core/agent/protocol/AgentProtocol.kt` | 协议接口 |
| `core/agent/protocol/ProtocolRegistry.kt` | 协议注册表 + 自动检测 |
| `core/agent/protocol/markdown/MarkdownV1Protocol.kt` | V1 Markdown 协议实现 |
| `core/agent/gateway/AgentGateway.kt` | 网关入口 + GatewayResult |
| `core/agent/gateway/RequestValidator.kt` | 请求 Schema 验证 |
| `core/agent/gateway/ActionRouter.kt` | 动作路由器 |
| `core/agent/gateway/ResponseFormatter.kt` | 响应格式化 |
| `core/agent/gateway/GatewayObserver.kt` | 可观测性接口 + Log 实现 |
| `core/agent/gateway/handler/SpawnAgentHandler.kt` | 单代理 Handler |
| `core/agent/gateway/handler/SpawnParallelHandler.kt` | 并行/DAG Handler |
| `core/agent/gateway/handler/DAGExecutor.kt` | DAG 拓扑执行引擎 |
| `core/agent/gateway/handler/FinishHandler.kt` | 完成 Handler |
| `core/agent/gateway/handler/AskUserHandler.kt` | 用户询问 Handler |

### 修改文件

| 文件路径 | 修改内容 |
|----------|----------|
| `core/agent/orchestrator/OrchestratorAgent.kt` | 瘦身：删除 action 分发和 DAG 执行，改为调用 Gateway |
| `core/agent/orchestrator/OrchestratorPromptBuilder.kt` | 从 Protocol 获取格式说明 |

### 不变文件

| 文件路径 | 说明 |
|----------|------|
| `core/agent/parser/MarkdownActionParser.kt` | 保留，作为 MarkdownV1Protocol 内部实现 |
| `core/agent/orchestrator/OrchestratorOutputParser.kt` | 保留，作为 MarkdownV1Protocol 内部实现 |
| `core/agent/orchestrator/OrchestratorPlanner.kt` | LLM 调用策略，不变 |
| `core/agent/sub/*` | 子代理系统，不变 |
| `core/agent/model/AgentModels.kt` | 保留现有 AgentAction 等，新增映射函数 |
| `core/agent/infra/*` | 基础设施层，不变 |
| `core/agent/humanassist/*` | 人工协助系统，不变 |

> **注意：** 以下所有文件路径前缀省略 `app/src/main/java/com/example/chat/`。

---

### Task 1: 创建 Protocol 数据模型

**Files:**
- Create: `core/agent/protocol/AgentRequest.kt`
- Create: `core/agent/protocol/AgentResponse.kt`

- [ ] **Step 1: 创建 AgentRequest.kt**

```kotlin
package com.example.chat.core.agent.protocol

/**
 * 协议无关的统一请求体，Gateway 唯一接收的数据结构
 */
data class AgentRequest(
    val protocolVersion: String,
    val thought: String?,
    val confidence: Float?,
    val action: RequestAction
)

/**
 * 请求动作密封类
 */
sealed class RequestAction {
    data class SpawnAgent(
        val skillId: String,
        val prompt: String,
        val maxSteps: Int = 10
    ) : RequestAction()

    data class SpawnParallel(
        val agents: List<AgentSpec>
    ) : RequestAction()

    data class Finish(
        val answer: String
    ) : RequestAction()

    data class AskUser(
        val question: String,
        val options: List<String>? = null,
        val context: String? = null
    ) : RequestAction()
}

/**
 * 并行/DAG 模式下的单个 Agent 规格
 */
data class AgentSpec(
    val id: String? = null,
    val skillId: String,
    val prompt: String,
    val maxSteps: Int = 10,
    val dependsOn: List<String> = emptyList()
)
```

- [ ] **Step 2: 创建 AgentResponse.kt**

```kotlin
package com.example.chat.core.agent.protocol

/**
 * 统一响应体
 */
data class AgentResponse(
    val success: Boolean,
    val results: List<AgentResultEntry>,
    val error: String? = null
)

data class AgentResultEntry(
    val agentId: String?,
    val skillId: String,
    val summary: String,
    val status: ResultStatus
)

enum class ResultStatus {
    SUCCESS, FAILED, TIMEOUT
}
```

- [ ] **Step 3: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/protocol/AgentRequest.kt app/src/main/java/com/example/chat/core/agent/protocol/AgentResponse.kt
git commit -m "feat(protocol): add unified AgentRequest and AgentResponse data models"
```

---

### Task 2: 创建 AgentProtocol 接口 + ProtocolRegistry

**Files:**
- Create: `core/agent/protocol/AgentProtocol.kt`
- Create: `core/agent/protocol/ProtocolRegistry.kt`

- [ ] **Step 1: 创建 AgentProtocol.kt**

```kotlin
package com.example.chat.core.agent.protocol

/**
 * 可插拔协议接口
 * 每个版本的协议负责：解码 LLM 输出、生成格式说明、编码响应
 */
interface AgentProtocol {
    /** 协议版本标识，如 "markdown-v1" / "toolcall-v2" */
    val version: String

    /** 解码 LLM 输出为统一请求体，解析失败返回 null */
    fun decode(llmOutput: String): AgentRequest?

    /** 返回注入 system prompt 的输出格式说明 */
    fun formatInstructions(): String

    /** ToolCall 模式返回工具定义，Markdown 模式返回 null */
    fun toolDefinitions(): List<Map<String, Any>>?

    /** 编码响应为注入 scratchpad 的 observation 文本 */
    fun encodeResponse(response: AgentResponse): String
}
```

- [ ] **Step 2: 创建 ProtocolRegistry.kt**

```kotlin
package com.example.chat.core.agent.protocol

import android.util.Log

/**
 * 协议注册表，支持多版本共存和自动检测
 */
object ProtocolRegistry {
    private const val TAG = "ProtocolRegistry"

    // 按注册顺序保存，新版本后注册
    private val protocols = linkedMapOf<String, AgentProtocol>()

    fun register(protocol: AgentProtocol) {
        protocols[protocol.version] = protocol
        Log.d(TAG, "注册协议: ${protocol.version}")
    }

    fun get(version: String): AgentProtocol? = protocols[version]

    /** 获取最新注册的协议 */
    fun current(): AgentProtocol {
        return protocols.values.lastOrNull()
            ?: throw IllegalStateException("没有注册任何协议")
    }

    /**
     * 自动检测协议版本：新版本优先尝试 decode，返回第一个成功的
     * 解决了"无法区分旧格式和解析失败"的核心问题
     */
    fun autoDetect(llmOutput: String): Pair<AgentProtocol, AgentRequest>? {
        // 新版本优先
        for (protocol in protocols.values.reversed()) {
            try {
                protocol.decode(llmOutput)?.let {
                    Log.d(TAG, "协议自动检测命中: ${protocol.version}")
                    return protocol to it
                }
            } catch (e: Exception) {
                Log.w(TAG, "协议 ${protocol.version} 解码异常: ${e.message}")
            }
        }
        Log.w(TAG, "所有协议均无法解析 LLM 输出")
        return null
    }

    /** 清除所有注册（用于测试） */
    fun clear() {
        protocols.clear()
    }
}
```

- [ ] **Step 3: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/protocol/AgentProtocol.kt app/src/main/java/com/example/chat/core/agent/protocol/ProtocolRegistry.kt
git commit -m "feat(protocol): add AgentProtocol interface and ProtocolRegistry"
```

---

### Task 3: 创建 MarkdownV1Protocol

封装现有 `OrchestratorOutputParser` 和 `MarkdownActionParser`，输出统一 `AgentRequest`。

**Files:**
- Create: `core/agent/protocol/markdown/MarkdownV1Protocol.kt`

- [ ] **Step 1: 创建 MarkdownV1Protocol.kt**

这个类作为适配器，将现有解析逻辑的输出映射为新的统一数据结构。

```kotlin
package com.example.chat.core.agent.protocol.markdown

import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.orchestrator.OrchestratorOutputParser
import com.example.chat.core.agent.protocol.*

/**
 * V1 Markdown 协议实现
 * 封装现有 OrchestratorOutputParser，输出统一 AgentRequest
 */
class MarkdownV1Protocol : AgentProtocol {

    override val version: String = "markdown-v1"

    private val parser = OrchestratorOutputParser()

    override fun decode(llmOutput: String): AgentRequest? {
        val parsed = parser.parse(llmOutput)
        val action = parsed.action ?: return null

        return AgentRequest(
            protocolVersion = version,
            thought = parsed.thought,
            confidence = parsed.confidence,
            action = mapAction(action)
        )
    }

    override fun formatInstructions(): String {
        // 返回当前 prompt 模板中关于输出格式的部分
        // 这段文本原本硬编码在 orchestrator_system_template.json 中
        // Phase 1 先返回空字符串，由 PromptBuilder 继续使用模板
        // Phase 2 时将格式说明迁移到这里
        return ""
    }

    override fun toolDefinitions(): List<Map<String, Any>>? = null

    override fun encodeResponse(response: AgentResponse): String {
        if (!response.success && response.error != null) {
            return "执行失败: ${response.error}"
        }

        return response.results.joinToString("\n\n") { entry ->
            buildString {
                if (entry.agentId != null) {
                    append("[${entry.agentId}] ")
                }
                append("子代理(${entry.skillId})执行结果: ")
                append(entry.summary)
                if (entry.status != ResultStatus.SUCCESS) {
                    append(" [状态: ${entry.status}]")
                }
            }
        }
    }

    /**
     * 将现有 AgentAction 映射为新的 RequestAction
     */
    private fun mapAction(action: AgentAction): RequestAction {
        return when (action) {
            is AgentAction.SpawnAgent -> RequestAction.SpawnAgent(
                skillId = action.skillId,
                prompt = action.prompt,
                maxSteps = action.maxSteps
            )
            is AgentAction.SpawnParallel -> RequestAction.SpawnParallel(
                agents = action.agents.map { agent ->
                    AgentSpec(
                        id = agent.agentId,
                        skillId = agent.skillId,
                        prompt = agent.prompt,
                        maxSteps = agent.maxSteps,
                        dependsOn = agent.dependsOn
                    )
                }
            )
            is AgentAction.Finish -> RequestAction.Finish(
                answer = action.answer
            )
            is AgentAction.AskUser -> RequestAction.AskUser(
                question = action.question,
                options = action.options,
                context = action.context
            )
            is AgentAction.ToolCall -> {
                // 编排器不应该产出 ToolCall，如果出现则降级为 Finish
                RequestAction.Finish(
                    answer = "编排器产出了不支持的 ToolCall 动作"
                )
            }
        }
    }
}
```

- [ ] **Step 2: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/protocol/markdown/MarkdownV1Protocol.kt
git commit -m "feat(protocol): implement MarkdownV1Protocol adapter over existing parser"
```

---

### Task 4: 创建 RequestValidator

**Files:**
- Create: `core/agent/gateway/RequestValidator.kt`

- [ ] **Step 1: 创建 RequestValidator.kt**

```kotlin
package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction

data class ValidationResult(
    val isValid: Boolean,
    val errors: List<String>
)

/**
 * 请求 Schema 验证器
 * 在 Gateway 层拦截非法请求，避免传到执行层
 */
class RequestValidator {

    fun validate(request: AgentRequest): ValidationResult {
        val errors = mutableListOf<String>()

        when (val action = request.action) {
            is RequestAction.SpawnAgent -> {
                if (action.skillId.isBlank()) errors += "skill_id 不能为空"
                if (action.prompt.isBlank()) errors += "prompt 不能为空"
                if (action.maxSteps !in 1..50) errors += "max_steps 应在 [1,50] 范围内，当前值: ${action.maxSteps}"
            }
            is RequestAction.SpawnParallel -> {
                if (action.agents.isEmpty()) errors += "agents 列表不能为空"
                action.agents.forEachIndexed { index, agent ->
                    if (agent.skillId.isBlank()) errors += "agents[$index].skill_id 不能为空"
                    if (agent.prompt.isBlank()) errors += "agents[$index].prompt 不能为空"
                    if (agent.maxSteps !in 1..50) errors += "agents[$index].max_steps 应在 [1,50] 范围内"
                }
                validateDAG(action.agents, errors)
            }
            is RequestAction.Finish -> {
                if (action.answer.isBlank()) errors += "answer 不能为空"
            }
            is RequestAction.AskUser -> {
                if (action.question.isBlank()) errors += "question 不能为空"
            }
        }

        return ValidationResult(errors.isEmpty(), errors)
    }

    private fun validateDAG(agents: List<AgentSpec>, errors: MutableList<String>) {
        val hasAnyDep = agents.any { it.dependsOn.isNotEmpty() }
        if (!hasAnyDep) return

        // 检查所有有依赖的 agent 是否有 id
        val ids = agents.mapNotNull { it.id }.toSet()

        agents.forEachIndexed { index, agent ->
            if (agent.dependsOn.isNotEmpty() && agent.id == null) {
                // 有依赖但自己没有 id 不是错误，只是无法被别人依赖
            }
            for (dep in agent.dependsOn) {
                if (dep !in ids) {
                    errors += "agents[$index] 依赖的 '$dep' 不存在于 agents 列表中"
                }
            }
        }

        // 环检测
        if (hasCycle(agents)) {
            errors += "DAG 存在循环依赖"
        }
    }

    /**
     * 使用 Kahn 算法检测环：如果拓扑排序无法处理所有节点则有环
     */
    private fun hasCycle(agents: List<AgentSpec>): Boolean {
        val idToIndex = mutableMapOf<String, Int>()
        agents.forEachIndexed { index, agent ->
            agent.id?.let { idToIndex[it] = index }
        }

        val inDegree = IntArray(agents.size)
        val dependents = Array(agents.size) { mutableListOf<Int>() }

        agents.forEachIndexed { index, agent ->
            for (depId in agent.dependsOn) {
                val depIndex = idToIndex[depId] ?: continue
                inDegree[index]++
                dependents[depIndex].add(index)
            }
        }

        val queue = ArrayDeque<Int>()
        for (i in agents.indices) {
            if (inDegree[i] == 0) queue.add(i)
        }

        var processed = 0
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            processed++
            for (dep in dependents[node]) {
                inDegree[dep]--
                if (inDegree[dep] == 0) queue.add(dep)
            }
        }

        return processed < agents.size
    }
}
```

- [ ] **Step 2: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/gateway/RequestValidator.kt
git commit -m "feat(gateway): add RequestValidator with DAG cycle detection"
```

---

### Task 5: 提取 DAGExecutor

从 `OrchestratorAgent.kt:333-441` 提取 DAG 执行逻辑为独立模块。

**Files:**
- Create: `core/agent/gateway/handler/DAGExecutor.kt`

- [ ] **Step 1: 创建 DAGExecutor.kt**

从 `OrchestratorAgent.executeDAGParallel()` (行 333-441) 原样提取，适配新数据结构：

```kotlin
package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.SubAgentResult
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.sub.SubAgentSpawner

/**
 * DAG 拓扑执行引擎
 * 从 OrchestratorAgent.executeDAGParallel() 提取
 *
 * 职责：
 * 1. Kahn 算法拓扑排序得到执行层级
 * 2. 逐层并行执行 SubAgent
 * 3. 每层完成后将结果注入下层 prompt 的 {{agentId.result}} 占位符
 * 4. 结果按原始顺序保序返回
 */
class DAGExecutor(
    private val spawner: SubAgentSpawner
) {
    companion object {
        private const val TAG = "DAGExecutor"
    }

    /**
     * 执行 DAG 并行任务
     *
     * @param agents DAG 中的所有 agent 规格
     * @param sessionId 会话 ID
     * @param callback 回调接口
     * @param enrichPrompt 可选的 prompt 增强函数（注入上下文等）
     * @return 按原始顺序排列的结果列表
     */
    suspend fun execute(
        agents: List<AgentSpec>,
        sessionId: String,
        callback: AgentCallback?,
        enrichPrompt: (suspend (String, String?) -> String)? = null
    ): List<SubAgentResult> {
        // 1. 构建 id → index 映射
        val idToIndex = mutableMapOf<String, Int>()
        agents.forEachIndexed { index, agent ->
            agent.id?.let { idToIndex[it] = index }
        }

        // 2. 拓扑排序（Kahn 算法）
        val inDegree = IntArray(agents.size)
        val dependents = Array(agents.size) { mutableListOf<Int>() }

        agents.forEachIndexed { index, agent ->
            for (depId in agent.dependsOn) {
                val depIndex = idToIndex[depId] ?: continue
                inDegree[index]++
                dependents[depIndex].add(index)
            }
        }

        // 3. 分层
        val layers = mutableListOf<List<Int>>()
        val ready = mutableListOf<Int>()
        for (i in agents.indices) {
            if (inDegree[i] == 0) ready.add(i)
        }

        while (ready.isNotEmpty()) {
            val layer = ready.toList()
            layers.add(layer)
            ready.clear()
            for (nodeIndex in layer) {
                for (dep in dependents[nodeIndex]) {
                    inDegree[dep]--
                    if (inDegree[dep] == 0) ready.add(dep)
                }
            }
        }

        // 4. 循环依赖检测：强制加入未处理的节点
        val processed = layers.flatten().toSet()
        val remaining = agents.indices.filter { it !in processed }
        if (remaining.isNotEmpty()) {
            Log.w(TAG, "检测到循环依赖，强制执行剩余节点: $remaining")
            layers.add(remaining)
        }

        Log.d(TAG, "[DAG 分层结果] ${layers.size} 层: ${layers.map { layer -> layer.map { agents[it].id ?: "unnamed_$it" } }}")

        // 5. 逐层执行
        val resultArray = arrayOfNulls<SubAgentResult>(agents.size)
        val resultMap = mutableMapOf<String, String>()

        for ((layerIndex, layer) in layers.withIndex()) {
            Log.d(TAG, "[DAG 执行第 ${layerIndex + 1}/${layers.size} 层] 节点: ${layer.map { agents[it].id ?: "unnamed_$it" }}")

            // 构建本层任务，替换依赖占位符
            val layerTasks = layer.map { agentIndex ->
                val agent = agents[agentIndex]
                var prompt = agent.prompt

                // 替换依赖结果占位符
                for (depId in agent.dependsOn) {
                    val depResult = resultMap[depId] ?: ""
                    prompt = prompt.replace("{{${depId}.result}}", depResult)
                    prompt = prompt.replace("{{${depId}}}", depResult)
                }

                // 可选的 prompt 增强
                val finalPrompt = if (enrichPrompt != null) {
                    enrichPrompt(prompt, agent.skillId)
                } else {
                    prompt
                }

                SubAgentTask(
                    prompt = finalPrompt,
                    maxSteps = agent.maxSteps,
                    skillId = agent.skillId,
                    sessionId = sessionId
                )
            }

            // 并行执行本层
            val layerResults = spawner.spawnParallel(layerTasks, callback)

            // 收集结果
            for ((i, agentIndex) in layer.withIndex()) {
                val result = layerResults.getOrNull(i) ?: SubAgentResult(
                    summary = "执行失败",
                    success = false
                )
                resultArray[agentIndex] = result

                val agentId = agents[agentIndex].id
                if (agentId != null) {
                    resultMap[agentId] = result.summary
                }
            }
        }

        // 6. 按原始顺序返回
        return resultArray.map { it ?: SubAgentResult(summary = "未执行", success = false) }
    }
}
```

- [ ] **Step 2: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/gateway/handler/DAGExecutor.kt
git commit -m "refactor(gateway): extract DAGExecutor from OrchestratorAgent"
```

---

### Task 6: 创建 4 个 Handler

**Files:**
- Create: `core/agent/gateway/handler/SpawnAgentHandler.kt`
- Create: `core/agent/gateway/handler/SpawnParallelHandler.kt`
- Create: `core/agent/gateway/handler/FinishHandler.kt`
- Create: `core/agent/gateway/handler/AskUserHandler.kt`

- [ ] **Step 1: 创建 FinishHandler.kt**

最简单的 handler，先创建它：

```kotlin
package com.example.chat.core.agent.gateway.handler

import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus

/**
 * 处理 Finish 动作：直接包装 answer 为 AgentResponse
 */
class FinishHandler {

    fun handle(action: RequestAction.Finish): AgentResponse {
        return AgentResponse(
            success = true,
            results = listOf(
                AgentResultEntry(
                    agentId = null,
                    skillId = "",
                    summary = action.answer,
                    status = ResultStatus.SUCCESS
                )
            )
        )
    }
}
```

- [ ] **Step 2: 创建 AskUserHandler.kt**

```kotlin
package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus

/**
 * 处理 AskUser 动作：转发到 HumanAssistManager
 */
class AskUserHandler(
    private val humanAssistManager: HumanAssistManager
) {
    companion object {
        private const val TAG = "AskUserHandler"
    }

    suspend fun handle(
        action: RequestAction.AskUser,
        sessionId: String
    ): AgentResponse {
        return try {
            val response = humanAssistManager.askUser(
                sessionId = sessionId,
                reason = AskUserReason.AGENT_ASK,
                question = action.question,
                options = action.options ?: emptyList(),
                context = action.context ?: ""
            )

            AgentResponse(
                success = true,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = "",
                        summary = if (response != null) "用户回复: $response" else "用户未响应（超时）",
                        status = if (response != null) ResultStatus.SUCCESS else ResultStatus.TIMEOUT
                    )
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "用户协助请求失败", e)
            AgentResponse(
                success = false,
                results = emptyList(),
                error = "用户协助请求失败: ${e.message}"
            )
        }
    }
}
```

- [ ] **Step 3: 创建 SpawnAgentHandler.kt**

```kotlin
package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.sub.SubAgentSpawner

/**
 * 处理 SpawnAgent 动作：创建单个子代理
 */
class SpawnAgentHandler(
    private val spawner: SubAgentSpawner
) {
    companion object {
        private const val TAG = "SpawnAgentHandler"
    }

    suspend fun handle(
        action: RequestAction.SpawnAgent,
        sessionId: String,
        callback: AgentCallback?,
        enrichPrompt: (suspend (String, String?) -> String)? = null
    ): ActionRouter.RouteResult {
        return try {
            val prompt = if (enrichPrompt != null) {
                enrichPrompt(action.prompt, action.skillId)
            } else {
                action.prompt
            }

            val task = SubAgentTask(
                prompt = prompt,
                maxSteps = action.maxSteps,
                skillId = action.skillId,
                sessionId = sessionId
            )

            val result = spawner.spawn(task, callback)

            val response = AgentResponse(
                success = result.success,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = action.skillId,
                        summary = result.summary,
                        status = if (result.success) ResultStatus.SUCCESS else ResultStatus.FAILED
                    )
                ),
                error = if (!result.success) "子代理执行失败" else null
            )
            ActionRouter.RouteResult(response, listOf(result))
        } catch (e: Exception) {
            Log.e(TAG, "SpawnAgent 执行异常", e)
            ActionRouter.RouteResult(AgentResponse(
                success = false,
                results = emptyList(),
                error = "子代理执行异常: ${e.message}"
            ))
        }
    }
}
```

- [ ] **Step 4: 创建 SpawnParallelHandler.kt**

```kotlin
package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.sub.SubAgentSpawner

/**
 * 处理 SpawnParallel 动作：纯并行或 DAG 模式
 */
class SpawnParallelHandler(
    private val spawner: SubAgentSpawner,
    private val dagExecutor: DAGExecutor
) {
    companion object {
        private const val TAG = "SpawnParallelHandler"
    }

    suspend fun handle(
        action: RequestAction.SpawnParallel,
        sessionId: String,
        callback: AgentCallback?,
        enrichPrompt: (suspend (String, String?) -> String)? = null
    ): ActionRouter.RouteResult {
        return try {
            val hasDAG = action.agents.any { it.dependsOn.isNotEmpty() }

            val results = if (!hasDAG) {
                Log.d(TAG, "纯并行执行 ${action.agents.size} 个子代理")
                val tasks = action.agents.map { agent ->
                    val prompt = if (enrichPrompt != null) {
                        enrichPrompt(agent.prompt, agent.skillId)
                    } else {
                        agent.prompt
                    }
                    SubAgentTask(
                        prompt = prompt,
                        maxSteps = agent.maxSteps,
                        skillId = agent.skillId,
                        sessionId = sessionId
                    )
                }
                spawner.spawnParallel(tasks, callback)
            } else {
                Log.d(TAG, "DAG 模式执行 ${action.agents.size} 个子代理")
                dagExecutor.execute(
                    agents = action.agents,
                    sessionId = sessionId,
                    callback = callback,
                    enrichPrompt = enrichPrompt
                )
            }

            val entries = results.mapIndexed { index, result ->
                val agent = action.agents.getOrNull(index)
                AgentResultEntry(
                    agentId = agent?.id,
                    skillId = agent?.skillId ?: "",
                    summary = result.summary,
                    status = if (result.success) ResultStatus.SUCCESS else ResultStatus.FAILED
                )
            }

            ActionRouter.RouteResult(
                response = AgentResponse(
                    success = entries.any { it.status == ResultStatus.SUCCESS },
                    results = entries
                ),
                rawSubAgentResults = results
            )
        } catch (e: Exception) {
            Log.e(TAG, "SpawnParallel 执行异常", e)
            ActionRouter.RouteResult(AgentResponse(
                success = false,
                results = emptyList(),
                error = "并行执行异常: ${e.message}"
            ))
        }
    }
}
```

- [ ] **Step 5: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/gateway/handler/FinishHandler.kt app/src/main/java/com/example/chat/core/agent/gateway/handler/AskUserHandler.kt app/src/main/java/com/example/chat/core/agent/gateway/handler/SpawnAgentHandler.kt app/src/main/java/com/example/chat/core/agent/gateway/handler/SpawnParallelHandler.kt
git commit -m "feat(gateway): add SpawnAgent, SpawnParallel, Finish, AskUser handlers"
```

---

### Task 7: 创建 ActionRouter + ResponseFormatter + GatewayObserver

**Files:**
- Create: `core/agent/gateway/ActionRouter.kt`
- Create: `core/agent/gateway/ResponseFormatter.kt`
- Create: `core/agent/gateway/GatewayObserver.kt`

- [ ] **Step 1: 创建 ActionRouter.kt**

```kotlin
package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.gateway.handler.*
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.RequestAction

/**
 * 动作路由器：按 RequestAction 类型分发到对应 Handler
 */
class ActionRouter(
    private val spawnAgentHandler: SpawnAgentHandler,
    private val spawnParallelHandler: SpawnParallelHandler,
    private val finishHandler: FinishHandler,
    private val askUserHandler: AskUserHandler
) {
    /**
     * 路由请求到对应 Handler
     *
     * @param request 统一请求体
     * @param sessionId 会话 ID
     * @param callback 回调接口
     * @param enrichPrompt 可选的 prompt 增强函数
     */
    /**
     * 路由结果：AgentResponse + 原始 SubAgentResult 列表（供续接缓存）
     */
    data class RouteResult(
        val response: AgentResponse,
        val rawSubAgentResults: List<SubAgentResult> = emptyList()
    )

    suspend fun route(
        request: AgentRequest,
        sessionId: String,
        callback: AgentCallback?,
        enrichPrompt: (suspend (String, String?) -> String)? = null
    ): RouteResult {
        return when (val action = request.action) {
            is RequestAction.SpawnAgent -> spawnAgentHandler.handle(
                action, sessionId, callback, enrichPrompt
            )
            is RequestAction.SpawnParallel -> spawnParallelHandler.handle(
                action, sessionId, callback, enrichPrompt
            )
            is RequestAction.Finish -> RouteResult(finishHandler.handle(action))
            is RequestAction.AskUser -> RouteResult(askUserHandler.handle(action, sessionId))
        }
    }
}
```

- [ ] **Step 2: 创建 ResponseFormatter.kt**

```kotlin
package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentResponse

/**
 * 响应格式化器：将 AgentResponse 格式化为注入 scratchpad 的 observation 文本
 */
class ResponseFormatter {

    /**
     * 使用对应协议的编码方法格式化响应
     */
    fun format(response: AgentResponse, protocol: AgentProtocol): String {
        return protocol.encodeResponse(response)
    }
}
```

- [ ] **Step 3: 创建 GatewayObserver.kt**

```kotlin
package com.example.chat.core.agent.gateway

import android.util.Log
import com.example.chat.core.agent.protocol.AgentResponse

/**
 * Gateway 可观测性接口
 */
interface GatewayObserver {
    fun onRequestReceived(rawLength: Int, protocol: String)
    fun onValidationResult(result: ValidationResult)
    fun onHandlerStart(actionType: String)
    fun onHandlerComplete(actionType: String, response: AgentResponse, durationMs: Long)
    fun onError(phase: String, error: String)
}

/**
 * 默认 Log 实现
 */
class LogGatewayObserver : GatewayObserver {
    companion object {
        private const val TAG = "AgentGateway"
    }

    override fun onRequestReceived(rawLength: Int, protocol: String) {
        Log.d(TAG, "[Gateway] 协议=$protocol, 原始长度=$rawLength")
    }

    override fun onValidationResult(result: ValidationResult) {
        if (!result.isValid) {
            Log.w(TAG, "[Gateway] 验证失败: ${result.errors}")
        }
    }

    override fun onHandlerStart(actionType: String) {
        Log.d(TAG, "[Gateway] 开始处理: $actionType")
    }

    override fun onHandlerComplete(actionType: String, response: AgentResponse, durationMs: Long) {
        Log.d(TAG, "[Gateway] 完成处理: $actionType, 耗时=${durationMs}ms, 成功=${response.success}")
    }

    override fun onError(phase: String, error: String) {
        Log.e(TAG, "[Gateway] $phase 错误: $error")
    }
}
```

- [ ] **Step 4: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/gateway/ActionRouter.kt app/src/main/java/com/example/chat/core/agent/gateway/ResponseFormatter.kt app/src/main/java/com/example/chat/core/agent/gateway/GatewayObserver.kt
git commit -m "feat(gateway): add ActionRouter, ResponseFormatter, and GatewayObserver"
```

---

### Task 8: 创建 AgentGateway

**Files:**
- Create: `core/agent/gateway/AgentGateway.kt`

- [ ] **Step 1: 创建 AgentGateway.kt**

```kotlin
package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.ProtocolRegistry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.ResultStatus

/**
 * Gateway 处理结果
 */
sealed class GatewayResult {
    data class Success(
        val request: AgentRequest,
        val response: AgentResponse,
        val formattedObservation: String,
        val rawSubAgentResults: List<SubAgentResult> = emptyList()  // 供续接缓存使用
    ) : GatewayResult()

    data class ParseError(val message: String) : GatewayResult()
    data class ValidationError(val errors: List<String>) : GatewayResult()
}

/**
 * Agent 网关入口
 *
 * 处理流程：协议自动检测 → Schema 验证 → Handler 路由 → 响应格式化
 */
class AgentGateway(
    private val validator: RequestValidator,
    private val router: ActionRouter,
    private val responseFormatter: ResponseFormatter,
    private val observer: GatewayObserver = LogGatewayObserver()
) {
    /**
     * 网关主入口：接收 LLM 原始输出，返回格式化后的结果
     *
     * @param llmOutput LLM 原始输出文本
     * @param sessionId 会话 ID
     * @param callback 回调接口
     * @param enrichPrompt 可选的 prompt 增强函数
     */
    suspend fun process(
        llmOutput: String,
        sessionId: String,
        callback: AgentCallback?,
        enrichPrompt: (suspend (String, String?) -> String)? = null
    ): GatewayResult {
        // 1. 协议自动检测 + 解码
        val detected = ProtocolRegistry.autoDetect(llmOutput)
        if (detected == null) {
            // 尝试 fallback：如果输出看起来像直接回答，包装为 Finish
            return fallbackParse(llmOutput)
        }

        val (protocol, request) = detected
        observer.onRequestReceived(llmOutput.length, protocol.version)

        // 2. Schema 验证
        val validation = validator.validate(request)
        observer.onValidationResult(validation)
        if (!validation.isValid) {
            return GatewayResult.ValidationError(validation.errors)
        }

        // 3. 路由到 Handler 执行
        val actionType = request.action::class.simpleName ?: "Unknown"
        observer.onHandlerStart(actionType)

        val startTime = System.currentTimeMillis()
        val routeResult = router.route(request, sessionId, callback, enrichPrompt)
        val durationMs = System.currentTimeMillis() - startTime

        observer.onHandlerComplete(actionType, routeResult.response, durationMs)

        // 4. 格式化响应
        val formatted = responseFormatter.format(routeResult.response, protocol)

        return GatewayResult.Success(
            request = request,
            response = routeResult.response,
            formattedObservation = formatted,
            rawSubAgentResults = routeResult.rawSubAgentResults
        )
    }

    /**
     * Fallback：当所有协议都无法解析时，
     * 如果 LLM 输出看起来像直接回答（无格式标记），包装为 Finish
     */
    private fun fallbackParse(llmOutput: String): GatewayResult {
        val trimmed = llmOutput.trim()
        if (trimmed.length > 10 && !trimmed.contains("## Thought") && !trimmed.contains("## Action")) {
            observer.onError("parse", "Fallback: 将无格式输出包装为 Finish")

            val request = AgentRequest(
                protocolVersion = "fallback",
                thought = null,
                confidence = null,
                action = RequestAction.Finish(answer = trimmed)
            )
            val response = AgentResponse(
                success = true,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = "",
                        summary = trimmed,
                        status = ResultStatus.SUCCESS
                    )
                )
            )

            return GatewayResult.Success(
                request = request,
                response = response,
                formattedObservation = trimmed
            )
        }

        return GatewayResult.ParseError("LLM 输出无法解析为任何已知协议格式")
    }
}
```

- [ ] **Step 2: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/gateway/AgentGateway.kt
git commit -m "feat(gateway): add AgentGateway with auto-detect and fallback"
```

---

### Task 9: 初始化 Protocol 注册

在 ProtocolRegistry 中注册 MarkdownV1Protocol，确保 Gateway 可用。

**Files:**
- Modify: `core/agent/protocol/ProtocolRegistry.kt`

- [ ] **Step 1: 在 ProtocolRegistry 的 init 块中注册 MarkdownV1**

在 `ProtocolRegistry.kt` 的 `object ProtocolRegistry` 中添加 init 块：

```kotlin
    init {
        register(MarkdownV1Protocol())
    }
```

需要在文件顶部添加 import：

```kotlin
import com.example.chat.core.agent.protocol.markdown.MarkdownV1Protocol
```

- [ ] **Step 2: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/protocol/ProtocolRegistry.kt
git commit -m "feat(protocol): register MarkdownV1Protocol in ProtocolRegistry init"
```

---

### Task 10: 重构 OrchestratorAgent 使用 Gateway

这是核心任务。将 `OrchestratorAgent.kt` 的 action 分发逻辑（行 136-310）和 DAG 执行逻辑（行 333-441）替换为 `gateway.process()` 调用。

**Files:**
- Modify: `core/agent/orchestrator/OrchestratorAgent.kt`

- [ ] **Step 1: 阅读当前 OrchestratorAgent 代码**

在修改前，完整阅读 `OrchestratorAgent.kt`，特别关注：
- 构造函数参数（行 30-50 附近）
- run() 方法中 action 分发逻辑（行 136-310）
- executeDAGParallel() 方法（行 333-441）
- enrichPromptWithContext() 方法（行 449-472）
- injectContinuationContext() 方法（行 484-520）
- subAgentStepsCache 的使用

- [ ] **Step 2: 添加 Gateway 作为构造函数参数**

在 OrchestratorAgent 构造函数中添加 `gateway: AgentGateway` 参数。同时需要添加 import：

```kotlin
import com.example.chat.core.agent.gateway.AgentGateway
import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.protocol.RequestAction
```

- [ ] **Step 3: 创建 enrichPrompt lambda**

在 run() 方法内部，创建一个 lambda 供 Gateway 的 Handler 调用。这个 lambda 封装了现有的 `enrichPromptWithContext()` 和 `injectContinuationContext()` 逻辑：

```kotlin
val enrichPrompt: suspend (String, String?) -> String = { prompt, skillId ->
    var enriched = enrichPromptWithContext(prompt, skillId)
    enriched = injectContinuationContext(enriched, skillId)
    enriched
}
```

- [ ] **Step 4: 替换 action 分发逻辑**

将 run() 中 `when (action)` 块（行 136-310）替换为 Gateway 调用。核心替换逻辑：

```kotlin
// 替换原有的 action 分发逻辑
val gatewayResult = gateway.process(
    llmOutput = planResult.rawOutput ?: "",
    sessionId = input.sessionId,
    callback = callback,
    enrichPrompt = enrichPrompt
)

when (gatewayResult) {
    is GatewayResult.Success -> {
        val request = gatewayResult.request

        // 记录步骤到 scratchpad
        scratchpad.add(ReActStep(
            thought = request.thought ?: planResult.thought ?: "",
            action = describeAction(request.action),
            observation = gatewayResult.formattedObservation
        ))

        // 更新子代理步骤缓存（从 rawSubAgentResults 中提取）
        // rawSubAgentResults 携带了 SubAgentResult.steps，用于续接注入
        for (result in gatewayResult.rawSubAgentResults) {
            if (!result.success && result.steps.isNotEmpty()) {
                // 仅失败时缓存步骤，供续接使用（与现有逻辑一致）
                val skillId = extractSkillId(gatewayResult.request.action)
                if (skillId != null) {
                    subAgentStepsCache[skillId] = result.steps
                }
            }
        }

        // 终止检查
        if (request.action is RequestAction.Finish) {
            val answer = (request.action as RequestAction.Finish).answer
            return AgentOutput(finalAnswer = answer, steps = scratchpad)
        }
    }
    is GatewayResult.ParseError -> {
        scratchpad.add(ReActStep(
            thought = "",
            action = "parse_error",
            observation = "输出格式不符合协议: ${gatewayResult.message}"
        ))
    }
    is GatewayResult.ValidationError -> {
        scratchpad.add(ReActStep(
            thought = "",
            action = "validation_error",
            observation = "请求验证失败: ${gatewayResult.errors.joinToString("; ")}"
        ))
    }
}
```

- [ ] **Step 5: 添加辅助方法 describeAction()**

```kotlin
private fun describeAction(action: RequestAction): String {
    return when (action) {
        is RequestAction.SpawnAgent -> "spawn_agent(skill=${action.skillId})"
        is RequestAction.SpawnParallel -> {
            val ids = action.agents.map { it.id ?: it.skillId }
            "spawn_parallel(${ids.joinToString(",")})"
        }
        is RequestAction.Finish -> "finish"
        is RequestAction.AskUser -> "ask_user"
    }
}
```

- [ ] **Step 6: 保留 enrichPromptWithContext 和 injectContinuationContext**

这两个方法保留在 OrchestratorAgent 中不动。它们通过 lambda 传给 Gateway，属于编排器策略而非协议逻辑。

- [ ] **Step 7: 删除 executeDAGParallel() 方法**

该方法的逻辑已经提取到 `DAGExecutor.kt`。删除 `OrchestratorAgent.kt` 中的 `executeDAGParallel()` 方法（行 333-441）。

- [ ] **Step 8: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

如果编译失败，检查：
1. import 语句是否完整
2. 构造函数的 gateway 参数是否在 OrchestratorAgent 被实例化的地方传入
3. 确认 enrichPromptWithContext / injectContinuationContext 的签名是否匹配 lambda

- [ ] **Step 9: 修复 OrchestratorAgent 的实例化处**

搜索代码中创建 `OrchestratorAgent` 的位置，添加 `gateway` 参数：

```bash
grep -rn "OrchestratorAgent(" app/src/main/java/ --include="*.kt"
```

在实例化处创建 Gateway 及其依赖：

```kotlin
val dagExecutor = DAGExecutor(spawner)
val spawnAgentHandler = SpawnAgentHandler(spawner)
val spawnParallelHandler = SpawnParallelHandler(spawner, dagExecutor)
val finishHandler = FinishHandler()
val askUserHandler = AskUserHandler(humanAssistManager)
val router = ActionRouter(spawnAgentHandler, spawnParallelHandler, finishHandler, askUserHandler)
val validator = RequestValidator()
val responseFormatter = ResponseFormatter()
val gateway = AgentGateway(validator, router, responseFormatter)
```

- [ ] **Step 10: 再次编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 11: Commit**

```bash
git add -u app/src/main/java/com/example/chat/core/agent/
git commit -m "refactor(orchestrator): replace action dispatch with Gateway.process() call"
```

---

### Task 11: 更新 OrchestratorPromptBuilder

让 PromptBuilder 从 Protocol 获取格式说明（Phase 1 先保持现有行为，为 Phase 2 预留接口）。

**Files:**
- Modify: `core/agent/orchestrator/OrchestratorPromptBuilder.kt`

- [ ] **Step 1: 阅读当前 PromptBuilder 代码**

阅读 `OrchestratorPromptBuilder.kt`，特别关注 `buildSystemPrompt()` 方法（行 35-59）。了解当前格式说明是从 `orchestrator_system_template.json` 模板中加载的。

- [ ] **Step 2: 添加 Protocol 引用**

在 `OrchestratorPromptBuilder` 中添加对 `ProtocolRegistry` 的引用。Phase 1 不改变现有行为——`formatInstructions()` 返回空字符串，system prompt 继续使用模板：

```kotlin
import com.example.chat.core.agent.protocol.ProtocolRegistry

// 在 buildSystemPrompt() 方法末尾添加注释，标记 Phase 2 的迁移点
// Phase 2: 将模板中的输出格式说明迁移到 protocol.formatInstructions()
// val formatInstructions = ProtocolRegistry.current().formatInstructions()
```

- [ ] **Step 3: 编译验证**

Run: `cd D:/APP/chat && ./gradlew compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPromptBuilder.kt
git commit -m "refactor(prompt): prepare PromptBuilder for Protocol-driven format instructions"
```

---

### Task 12: 端到端验证 + APK 构建

**Files:** 无新建/修改

- [ ] **Step 1: 完整构建**

Run: `cd D:/APP/chat && ./gradlew assembleDebug 2>&1 | tail -20`
Expected: BUILD SUCCESSFUL

- [ ] **Step 2: 检查所有新文件确保无遗漏**

```bash
find app/src/main/java/com/example/chat/core/agent/protocol -name "*.kt" -type f
find app/src/main/java/com/example/chat/core/agent/gateway -name "*.kt" -type f
```

Expected 文件列表：
```
protocol/AgentRequest.kt
protocol/AgentResponse.kt
protocol/AgentProtocol.kt
protocol/ProtocolRegistry.kt
protocol/markdown/MarkdownV1Protocol.kt
gateway/AgentGateway.kt
gateway/RequestValidator.kt
gateway/ActionRouter.kt
gateway/ResponseFormatter.kt
gateway/GatewayObserver.kt
gateway/handler/DAGExecutor.kt
gateway/handler/SpawnAgentHandler.kt
gateway/handler/SpawnParallelHandler.kt
gateway/handler/FinishHandler.kt
gateway/handler/AskUserHandler.kt
```

- [ ] **Step 3: 验证 OrchestratorAgent 已瘦身**

确认 `OrchestratorAgent.kt` 中：
- 不再有 `executeDAGParallel()` 方法
- 不再有 `when (action) is AgentAction.SpawnAgent` 分发逻辑
- 有 `gateway.process()` 调用

- [ ] **Step 4: 最终 Commit**

```bash
git add -A
git commit -m "chore: verify end-to-end build after Gateway architecture refactoring"
```

---

## 迁移说明

### Phase 1 完成后的状态

- `protocol/` 层就绪，MarkdownV1Protocol 封装了现有解析逻辑
- `gateway/` 层就绪，所有 Handler 独立运行
- OrchestratorAgent 瘦身为纯 TAO 循环 + Gateway 调用
- DAG 执行逻辑独立为 DAGExecutor
- **行为完全不变**

### Phase 2 待做（后续 PR）

1. 实现 `ToolCallV2Protocol`
2. `AgentLLMCaller` 支持传入 tools 参数
3. `OrchestratorPromptBuilder` 按 protocol 决定是否注入格式说明
4. 通过配置切换 protocol 版本

### Phase 3 待做（可选）

1. 子代理也迁移到 tool call 模式
2. 废弃 `parser/MarkdownActionParser.kt`
