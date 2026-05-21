# Agent 协作架构升级设计

> 日期：2026-05-21
> 状态：待审批
> 目标：将现有 ReAct Agent 升级为支持多 Agent 协作的层级委托架构

---

## 1. 背景与目标

### 1.1 现有架构局限

当前采用策略模式 + ReAct Agent 混合架构，存在以下局限：

| 局限 | 影响 |
|------|------|
| 工具执行线性 | 多个独立工具无法并行，响应延迟高 |
| 无规划阶段 | 无法处理需要多步骤规划的复杂任务 |
| 缺乏状态管理 | 无法暂停/恢复任务，无法追踪进度 |
| 错误处理简单 | 失败后无重试机制，无智能恢复 |
| 单 Agent 模式 | 无法委托子任务，无法并行协作 |

### 1.2 升级目标

- **多 Agent 协作**：支持层级委托模式，主 Agent 协调子 Agent
- **并行执行**：基于 DAG 的任务依赖分析和并行调度
- **智能重试**：LLM 深度分析错误，自动修正参数重试
- **会话状态**：任务进度追踪，支持取消传播
- **渐进集成**：复用现有代码，保持向后兼容

---

## 2. 架构设计

### 2.1 整体架构

```
┌─────────────────────────────────────────────────────────────────┐
│                     AgentOrchestrator                           │
│  职责：请求路由、复杂度判断、生命周期绑定                          │
├─────────────────────────────────────────────────────────────────┤
│  入口：复杂度判断 → 简单请求走快速通道，复杂请求走 DAG 流程        │
└───────────────────────────┬─────────────────────────────────────┘
                            │
        ┌───────────────────┴───────────────────┐
        ▼ (简单)                                ▼ (复杂)
┌───────────────┐                     ┌───────────────┐
│ FastPath      │                     │ PlannerAgent  │
│ (现有策略)    │                     │ 输出：DAG任务图│
└───────────────┘                     └───────┬───────┘
                                              │
                                              ▼
                                    ┌─────────────────────┐
                                    │     DAGEngine       │
                                    ├─────────────────────┤
                                    │ ┌─────────────────┐ │
                                    │ │ DAGBuilder(LLM) │ │
                                    │ └────────┬────────┘ │
                                    │          ▼          │
                                    │ ┌─────────────────┐ │
                                    │ │ DAGValidator    │ │
                                    │ │ (规则验证)      │ │
                                    │ └────────┬────────┘ │
                                    │          ▼          │
                                    │ ┌─────────────────┐ │
                                    │ │ DAGScheduler    │ │
                                    │ │ ┌─────────────┐ │ │
                                    │ │ │RetryHandler │ │ │ ← 内聚重试
                                    │ │ │(节点级重试) │ │ │
                                    │ │ └─────────────┘ │ │
                                    │ └────────┬────────┘ │
                                    └──────────┼──────────┘
                                               │
                                               ▼
                                    ┌─────────────────────┐
                                    │   ExecutorAgent     │
                                    │   执行任务节点       │
                                    │   调用现有工具层     │
                                    └─────────────────────┘
                                               │
                                               ▼
                                    ┌─────────────────────┐
                                    │ ValidationHook      │
                                    │ (可选后处理钩子)     │
                                    └─────────────────────┘
```

### 2.2 核心组件职责

| 组件 | 职责 | 输入 | 输出 |
|------|------|------|------|
| AgentOrchestrator | 请求路由、复杂度判断、生命周期管理 | 用户请求 | 最终响应 |
| PlannerAgent | 任务分解、DAG 规划 | 用户请求 | DAG 任务图 |
| DAGEngine | DAG 构建、验证、调度 | DAG 定义 | 执行结果 |
| DAGBuilder | LLM 生成初始 DAG | 任务描述 | 原始 DAG |
| DAGValidator | 规则验证和修正 | 原始 DAG | 有效 DAG |
| DAGScheduler | 并行调度执行 | 有效 DAG | 节点执行结果 |
| RetryHandler | 节点级智能重试 | 失败节点 | 重试结果 |
| ExecutorAgent | 执行单个任务节点 | TaskNode | 执行结果 |
| ValidationHook | 可选后处理验证 | 执行结果 | 验证报告 |

### 2.3 数据流

```
用户请求
    │
    ▼
┌─────────────────┐
│ AgentOrchestrator│
│ 1. 复杂度判断    │
└────────┬────────┘
         │
    ┌────┴────┐
    ▼         ▼
 简单请求   复杂请求
    │         │
    ▼         ▼
┌─────────┐ ┌─────────────┐
│FastPath │ │PlannerAgent │
│(现有)   │ │1. LLM 规划  │
└─────────┘ └──────┬──────┘
                   │
                   ▼
           ┌───────────────┐
           │  DAGEngine    │
           │ 1. Build DAG  │
           │ 2. Validate   │
           │ 3. Schedule   │
           └───────┬───────┘
                   │
         ┌─────────┼─────────┐
         ▼         ▼         ▼
      Node A    Node B    Node C  (并行)
         │         │         │
         └─────────┼─────────┘
                   │
                   ▼
           ┌───────────────┐
           │ ExecutorAgent │
           │ 执行 + 重试   │
           └───────┬───────┘
                   │
                   ▼
           ┌───────────────┐
           │ValidationHook │
           │ (可选)        │
           └───────┬───────┘
                   │
                   ▼
              最终响应
```

---

## 3. 详细设计

### 3.1 AgentOrchestrator

**职责：**
- 接收用户请求，判断复杂度
- 简单请求走 FastPath（复用现有策略）
- 复杂请求触发 DAG 流程
- 绑定 CoroutineScope，支持取消传播

**接口定义：**

```kotlin
class AgentOrchestrator(
    private val context: Context,
    private val strategyFactory: ResponseStrategyFactory,
    private val plannerAgent: PlannerAgent,
    private val dagEngine: DAGEngine,
    private val executorAgent: ExecutorAgent,
    private val complexityAnalyzer: ComplexityAnalyzer,
    private val gson: Gson
) {
    /**
     * 执行请求
     * @param scope 外部提供的 CoroutineScope，用于取消传播
     * @param request 生成请求
     * @param callback 执行回调
     */
    suspend fun execute(
        scope: CoroutineScope,
        request: GenerationRequest,
        callback: AgentExecutionCallback? = null
    ): Response

    /**
     * 判断请求复杂度
     */
    fun analyzeComplexity(request: GenerationRequest): ComplexityLevel
}

enum class ComplexityLevel {
    SIMPLE,      // 单工具调用或纯对话
    MODERATE,    // 多工具顺序调用
    COMPLEX      // 需要规划和并行执行
}

interface AgentExecutionCallback {
    fun onPlanGenerated(dag: TaskDAG)
    fun onNodeStart(node: TaskNode)
    fun onNodeComplete(node: TaskNode, result: NodeResult)
    fun onNodeRetry(node: TaskNode, attempt: Int, reason: String)
    fun onProgress(progress: Float)
}
```

**复杂度判断规则：**

```kotlin
class ComplexityAnalyzer {
    fun analyze(request: GenerationRequest): ComplexityLevel {
        // 1. 检查意图类型
        if (request.intent.intent in setOf(IntentType.CHAT, IntentType.LOCAL_TOOL_CALL)) {
            // 单一工具调用 → SIMPLE
            return ComplexityLevel.SIMPLE
        }

        // 2. 检查是否包含多步骤关键词
        val multiStepKeywords = listOf("然后", "接着", "之后", "同时", "并行")
        val userMessage = request.context.currentMessage
        if (multiStepKeywords.any { it in userMessage }) {
            return ComplexityLevel.COMPLEX
        }

        // 3. 检查可用工具数量
        val toolCount = request.tools?.size ?: 0
        if (toolCount > 3) {
            return ComplexityLevel.MODERATE
        }

        return ComplexityLevel.SIMPLE
    }
}
```

### 3.2 PlannerAgent

**职责：**
- 分析用户请求，生成任务分解计划
- 输出结构化的 DAG 定义

**接口定义：**

```kotlin
class PlannerAgent(
    private val llmConnector: LLMConnector,
    private val gson: Gson
) {
    /**
     * 规划任务
     */
    suspend fun plan(request: GenerationRequest): TaskDAG
}

/**
 * 任务 DAG 定义
 */
data class TaskDAG(
    val id: String = UUID.randomUUID().toString(),
    val nodes: List<TaskNode>,
    val edges: List<TaskEdge>,
    val metadata: Map<String, Any> = emptyMap()
)

/**
 * 任务节点
 */
data class TaskNode(
    val id: String,
    val type: NodeType,
    val toolName: String? = null,
    val parameters: Map<String, Any?>? = null,
    val description: String,
    val dependencies: List<String> = emptyList(),  // 依赖节点 ID
    val retryPolicy: RetryPolicy = RetryPolicy.default()
)

enum class NodeType {
    TOOL_CALL,      // 工具调用
    LLM_REASONING,  // LLM 推理
    CONDITION,      // 条件分支
    AGGREGATION     // 结果聚合
}

/**
 * 任务边（依赖关系）
 */
data class TaskEdge(
    val from: String,  // 源节点 ID
    val to: String,    // 目标节点 ID
    val condition: String? = null  // 可选条件表达式
)

/**
 * 重试策略
 */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val initialDelayMs: Long = 1000,
    val backoffMultiplier: Float = 2.0f,
    val enabled: Boolean = true
) {
    companion object {
        fun default() = RetryPolicy()
        fun noRetry() = RetryPolicy(enabled = false, maxAttempts = 1)
    }
}
```

**LLM Prompt 模板：**

```kotlin
val PLANNING_PROMPT = """
你是一个任务规划专家。请分析用户请求，将其分解为可并行执行的任务图。

## 输入
用户请求：{{userMessage}}
可用工具：{{tools}}

## 输出要求
输出 JSON 格式的任务图，包含：
1. nodes: 任务节点列表，每个节点包含：
   - id: 唯一标识
   - type: TOOL_CALL | LLM_REASONING | CONDITION | AGGREGATION
   - toolName: 工具名称（仅 TOOL_CALL 类型）
   - parameters: 工具参数（可引用其他节点结果，如 ${{nodeId.result}}）
   - description: 任务描述
   - dependencies: 依赖的节点 ID 列表
2. edges: 节点间的依赖边

## 规则
1. 无依赖关系的节点应并行执行
2. 有依赖的节点必须等待依赖节点完成
3. 参数可以引用依赖节点的结果：${{nodeId.result.field}}
4. 优先考虑并行性，减少总执行时间

## 示例
用户请求："查询北京天气，同时查询我的日程，如果天气不好提醒我带伞"

输出：
{
  "nodes": [
    {"id": "n1", "type": "TOOL_CALL", "toolName": "getWeather", "parameters": {"city": "北京"}, "description": "查询北京天气", "dependencies": []},
    {"id": "n2", "type": "TOOL_CALL", "toolName": "getCalendarEvents", "parameters": {}, "description": "查询日程", "dependencies": []},
    {"id": "n3", "type": "CONDITION", "description": "判断是否需要提醒", "dependencies": ["n1"]},
    {"id": "n4", "type": "TOOL_CALL", "toolName": "sendNotification", "parameters": {"message": "天气不好，记得带伞"}, "description": "发送提醒", "dependencies": ["n3"]}
  ],
  "edges": [
    {"from": "n1", "to": "n3"},
    {"from": "n3", "to": "n4"}
  ]
}

请输出任务图：
"""
```

### 3.3 DAGEngine

**职责：**
- 整合 DAG 构建、验证、调度
- 提供统一的执行入口

**接口定义：**

```kotlin
class DAGEngine(
    private val builder: DAGBuilder,
    private val validator: DAGValidator,
    private val scheduler: DAGScheduler,
    private val gson: Gson
) {
    /**
     * 执行 DAG
     * @param scope 用于取消传播的 CoroutineScope
     * @param dag 任务 DAG
     * @param context 执行上下文
     * @param callback 执行回调
     */
    suspend fun execute(
        scope: CoroutineScope,
        dag: TaskDAG,
        context: ExecutionContext,
        callback: DAGExecutionCallback? = null
    ): DAGResult
}

data class ExecutionContext(
    val androidContext: Context,
    val conversationContext: ConversationContext,
    val toolDefinitions: List<ToolDefinition>,
    val sessionState: SessionState
)

data class DAGResult(
    val success: Boolean,
    val nodeResults: Map<String, NodeResult>,
    val finalOutput: Any?,
    val executionTrace: ExecutionTrace,
    val error: String? = null
)

data class NodeResult(
    val nodeId: String,
    val success: Boolean,
    val output: Any?,
    val error: String? = null,
    val attempts: Int = 1,
    val executionTimeMs: Long = 0
)

interface DAGExecutionCallback {
    fun onNodeStart(node: TaskNode)
    fun onNodeComplete(node: TaskNode, result: NodeResult)
    fun onNodeRetry(node: TaskNode, attempt: Int, reason: String)
}
```

### 3.4 DAGBuilder

**职责：**
- 调用 LLM 生成初始 DAG
- 解析 LLM 输出为结构化对象

**接口定义：**

```kotlin
class DAGBuilder(
    private val llmConnector: LLMConnector,
    private val gson: Gson
) {
    /**
     * 构建初始 DAG
     */
    suspend fun build(request: GenerationRequest): Result<TaskDAG>
}
```

### 3.5 DAGValidator

**职责：**
- 验证 DAG 结构有效性（无环、连通）
- 验证节点参数合法性
- 验证工具可用性
- 自动修正可修复的问题

**接口定义：**

```kotlin
class DAGValidator(
    private val toolRegistry: ToolRegistry
) {
    /**
     * 验证并修正 DAG
     * @return 验证结果，包含修正后的 DAG 和问题列表
     */
    fun validate(dag: TaskDAG): ValidationResult
}

data class ValidationResult(
    val valid: Boolean,
    val correctedDAG: TaskDAG?,
    val issues: List<ValidationIssue>,
    val corrected: Boolean  // 是否进行了自动修正
)

data class ValidationIssue(
    val severity: Severity,  // ERROR | WARNING
    val nodeId: String?,
    val message: String,
    val autoFixable: Boolean
)
```

**验证规则：**

```kotlin
class DAGValidator {
    fun validate(dag: TaskDAG): ValidationResult {
        val issues = mutableListOf<ValidationIssue>()

        // 1. 检测环
        if (hasCycle(dag)) {
            issues.add(ValidationIssue(
                severity = Severity.ERROR,
                message = "DAG 包含环，无法执行",
                autoFixable = false
            ))
        }

        // 2. 检查孤立节点
        val orphanNodes = findOrphanNodes(dag)
        orphanNodes.forEach { node ->
            issues.add(ValidationIssue(
                severity = Severity.WARNING,
                nodeId = node.id,
                message = "节点 ${node.id} 无依赖也无被依赖",
                autoFixable = true
            ))
        }

        // 3. 检查工具可用性
        dag.nodes.filter { it.type == NodeType.TOOL_CALL }.forEach { node ->
            if (!toolRegistry.hasTool(node.toolName!!)) {
                issues.add(ValidationIssue(
                    severity = Severity.ERROR,
                    nodeId = node.id,
                    message = "工具 ${node.toolName} 不存在",
                    autoFixable = false
                ))
            }
        }

        // 4. 检查参数引用有效性
        dag.nodes.forEach { node ->
            validateParameterReferences(node, dag)?.let { issues.add(it) }
        }

        // 5. 自动修正
        val correctedDAG = if (issues.any { it.autoFixable }) {
            autoCorrect(dag, issues.filter { it.autoFixable })
        } else dag

        return ValidationResult(
            valid = issues.none { it.severity == Severity.ERROR },
            correctedDAG = correctedDAG,
            issues = issues,
            corrected = correctedDAG != dag
        )
    }
}
```

### 3.6 DAGScheduler

**职责：**
- 分析节点依赖，确定执行顺序
- 并行执行无依赖节点
- 管理节点级重试
- 支持取消传播

**接口定义：**

```kotlin
class DAGScheduler(
    private val executorAgent: ExecutorAgent,
    private val retryHandler: RetryHandler,
    private val resultProcessor: ResultProcessor
) {
    /**
     * 调度执行 DAG
     */
    suspend fun schedule(
        scope: CoroutineScope,
        dag: TaskDAG,
        context: ExecutionContext,
        callback: DAGExecutionCallback? = null
    ): DAGResult
}
```

**并行调度算法：**

```kotlin
class DAGScheduler {
    suspend fun schedule(
        scope: CoroutineScope,
        dag: TaskDAG,
        context: ExecutionContext,
        callback: DAGExecutionCallback? = null
    ): DAGResult {
        val nodeResults = mutableMapOf<String, NodeResult>()
        val completed = mutableSetOf<String>()
        val trace = ExecutionTrace()

        // 拓扑排序 + 层级并行
        val layers = topologicalSortByLayer(dag)

        for (layer in layers) {
            // 检查取消
            if (!scope.isActive) {
                return DAGResult(
                    success = false,
                    nodeResults = nodeResults,
                    finalOutput = null,
                    executionTrace = trace,
                    error = "已取消"
                )
            }

            // 同层节点并行执行
            val layerResults = layer.map { node ->
                async(scope) {
                    executeNodeWithRetry(node, nodeResults, context, callback)
                }
            }.awaitAll()

            // 收集结果
            layerResults.forEach { result ->
                nodeResults[result.nodeId] = result
                completed.add(result.nodeId)
                trace.record(result)
            }

            // 检查是否有失败节点阻断后续
            val failedInLayer = layerResults.filter { !it.success }
            if (failedInLayer.isNotEmpty()) {
                // 检查是否有后续节点依赖失败节点
                val blockedNodes = findBlockedNodes(dag, failedInLayer.map { it.nodeId })
                if (blockedNodes.isNotEmpty()) {
                    // 标记被阻断的节点
                    blockedNodes.forEach { nodeId ->
                        nodeResults[nodeId] = NodeResult(
                            nodeId = nodeId,
                            success = false,
                            output = null,
                            error = "依赖节点失败，被阻断"
                        )
                    }
                }
            }
        }

        // 聚合最终结果
        val finalOutput = aggregateResults(dag, nodeResults)

        return DAGResult(
            success = nodeResults.values.all { it.success },
            nodeResults = nodeResults,
            finalOutput = finalOutput,
            executionTrace = trace
        )
    }

    /**
     * 拓扑排序分层
     * 同层节点可并行执行
     */
    private fun topologicalSortByLayer(dag: TaskDAG): List<List<TaskNode>> {
        val layers = mutableListOf<List<TaskNode>>()
        val remaining = dag.nodes.toMutableList()
        val completed = mutableSetOf<String>()

        while (remaining.isNotEmpty()) {
            // 找出所有依赖已满足的节点
            val ready = remaining.filter { node ->
                node.dependencies.all { it in completed }
            }

            if (ready.isEmpty()) {
                throw IllegalStateException("DAG 存在环，无法继续调度")
            }

            layers.add(ready)
            remaining.removeAll(ready)
            completed.addAll(ready.map { it.id })
        }

        return layers
    }

    /**
     * 执行单个节点（含重试）
     */
    private suspend fun executeNodeWithRetry(
        node: TaskNode,
        completedResults: Map<String, NodeResult>,
        context: ExecutionContext,
        callback: DAGExecutionCallback?
    ): NodeResult {
        callback?.onNodeStart(node)

        // 解析参数（替换引用）
        val resolvedParams = resolveParameters(node.parameters, completedResults)

        // 执行 + 重试
        val result = retryHandler.executeWithRetry(
            node = node.copy(parameters = resolvedParams),
            context = context,
            callback = callback
        )

        callback?.onNodeComplete(node, result)
        return result
    }
}
```

### 3.7 RetryHandler

**职责：**
- 节点执行失败时进行智能重试
- 调用 LLM 分析错误原因
- 修正参数后重试

**接口定义：**

```kotlin
class RetryHandler(
    private val executorAgent: ExecutorAgent,
    private val errorAnalyzer: ErrorAnalyzer,
    private val gson: Gson
) {
    /**
     * 带重试的执行
     */
    suspend fun executeWithRetry(
        node: TaskNode,
        context: ExecutionContext,
        callback: DAGExecutionCallback? = null
    ): NodeResult
}

class ErrorAnalyzer(
    private val llmConnector: LLMConnector,
    private val gson: Gson
) {
    /**
     * 分析错误并生成修正方案
     */
    suspend fun analyze(
        node: TaskNode,
        error: String,
        context: ExecutionContext
    ): ErrorAnalysis
}

data class ErrorAnalysis(
    val errorType: ErrorType,
    val rootCause: String,
    val suggestedFix: FixSuggestion?,
    val retryRecommended: Boolean
)

enum class ErrorType {
    PARAMETER_ERROR,    // 参数格式/类型错误
    TOOL_UNAVAILABLE,   // 工具不可用
    RESOURCE_ERROR,     // 资源不足/不存在
    NETWORK_ERROR,      // 网络问题
    TIMEOUT,            // 超时
    UNKNOWN             // 未知错误
}

data class FixSuggestion(
    val correctedParameters: Map<String, Any?>?,
    val alternativeTool: String?,
    val description: String
)
```

**错误分析 Prompt：**

```kotlin
val ERROR_ANALYSIS_PROMPT = """
你是一个错误分析专家。请分析工具执行失败的原因，并提供修正方案。

## 工具信息
工具名称：{{toolName}}
工具描述：{{toolDescription}}
预期参数：{{expectedParameters}}

## 执行信息
传入参数：{{actualParameters}}
错误信息：{{errorMessage}}

## 分析要求
1. 判断错误类型
2. 分析根本原因
3. 如果是参数问题，提供修正后的参数
4. 判断是否建议重试

## 输出格式
{
  "errorType": "PARAMETER_ERROR | TOOL_UNAVAILABLE | RESOURCE_ERROR | NETWORK_ERROR | TIMEOUT | UNKNOWN",
  "rootCause": "根本原因描述",
  "suggestedFix": {
    "correctedParameters": { ... },  // 修正后的参数（如果有）
    "alternativeTool": "替代工具名称",  // 如果有替代方案
    "description": "修正说明"
  },
  "retryRecommended": true/false
}

请输出分析结果：
"""
```

**重试执行流程：**

```kotlin
class RetryHandler {
    suspend fun executeWithRetry(
        node: TaskNode,
        context: ExecutionContext,
        callback: DAGExecutionCallback?
    ): NodeResult {
        val policy = node.retryPolicy
        var currentAttempt = 1
        var currentParams = node.parameters
        var lastError: String? = null

        while (currentAttempt <= policy.maxAttempts) {
            val startTime = System.currentTimeMillis()

            // 执行节点
            val result = executorAgent.execute(
                node = node.copy(parameters = currentParams),
                context = context
            )

            if (result.success) {
                return result.copy(attempts = currentAttempt)
            }

            lastError = result.error

            // 检查是否应该重试
            if (!policy.enabled || currentAttempt >= policy.maxAttempts) {
                break
            }

            // 分析错误
            val analysis = errorAnalyzer.analyze(node, lastError!!, context)

            if (!analysis.retryRecommended) {
                break
            }

            // 应用修正
            if (analysis.suggestedFix?.correctedParameters != null) {
                currentParams = analysis.suggestedFix.correctedParameters
            }

            callback?.onNodeRetry(node, currentAttempt + 1, analysis.rootCause)

            // 延迟后重试
            val delay = policy.initialDelayMs * (policy.backoffMultiplier.pow(currentAttempt - 1)).toLong()
            delay(delay)

            currentAttempt++
        }

        return NodeResult(
            nodeId = node.id,
            success = false,
            output = null,
            error = lastError,
            attempts = currentAttempt
        )
    }
}
```

### 3.8 ExecutorAgent

**职责：**
- 执行单个任务节点
- 调用现有工具执行层

**接口定义：**

```kotlin
class ExecutorAgent(
    private val toolExecutionHandler: ToolExecutionHandler,
    private val localToolCenter: LocalToolCenter,
    private val mcpManager: MCPManager,
    private val resultProcessor: ResultProcessor,
    private val gson: Gson
) {
    /**
     * 执行任务节点
     */
    suspend fun execute(
        node: TaskNode,
        context: ExecutionContext
    ): NodeResult
}
```

**执行逻辑：**

```kotlin
class ExecutorAgent {
    suspend fun execute(
        node: TaskNode,
        context: ExecutionContext
    ): NodeResult {
        val startTime = System.currentTimeMillis()

        return when (node.type) {
            NodeType.TOOL_CALL -> executeToolCall(node, context)
            NodeType.LLM_REASONING -> executeLLMReasoning(node, context)
            NodeType.CONDITION -> evaluateCondition(node, context)
            NodeType.AGGREGATION -> aggregateResults(node, context)
        }.copy(
            executionTimeMs = System.currentTimeMillis() - startTime
        )
    }

    private suspend fun executeToolCall(
        node: TaskNode,
        context: ExecutionContext
    ): NodeResult {
        val toolName = node.toolName!!
        val params = node.parameters ?: emptyMap()

        // 判断是本地工具还是 MCP 工具
        val isLocalTool = toolName in LocalToolProvider.LOCAL_TOOL_NAMES

        return if (isLocalTool) {
            executeLocalTool(toolName, params, context)
        } else {
            executeMCPTool(toolName, params, context)
        }
    }

    private suspend fun executeLocalTool(
        toolName: String,
        params: Map<String, Any?>,
        context: ExecutionContext
    ): NodeResult {
        val toolCenter = LocalToolCenter.getInstance(context.androidContext)
        val result = toolCenter.callByMethodNameSuspend(toolName, params)

        return when (result) {
            is ToolResult.Success -> {
                val processedOutput = resultProcessor.process(result.value)
                NodeResult(
                    nodeId = "",
                    success = true,
                    output = processedOutput
                )
            }
            is ToolResult.Error -> NodeResult(
                nodeId = "",
                success = false,
                output = null,
                error = result.message
            )
            is ToolResult.PendingAuthorization -> NodeResult(
                nodeId = "",
                success = false,
                output = null,
                error = "需要授权: ${result.operation.name}"
            )
        }
    }
}
```

### 3.9 ResultProcessor

**职责：**
- 处理大结果，调用 LLM 摘要
- 统一结果格式

**接口定义：**

```kotlin
class ResultProcessor(
    private val llmConnector: LLMConnector,
    private val preferencesStorage: PreferencesStorage,
    private val gson: Gson
) {
    /**
     * 处理工具执行结果
     * 如果结果超过阈值，调用 LLM 进行摘要
     */
    suspend fun process(result: Any?): Any?

    companion object {
        const val MAX_RESULT_LENGTH = 4000  // 字符数阈值
    }
}
```

**处理逻辑：**

```kotlin
class ResultProcessor {
    suspend fun process(result: Any?): Any? {
        if (result == null) return null

        val resultString = when (result) {
            is String -> result
            else -> gson.toJson(result)
        }

        // 检查是否需要摘要
        if (resultString.length <= MAX_RESULT_LENGTH) {
            return result
        }

        // 调用 LLM 摘要
        return summarize(resultString)
    }

    private suspend fun summarize(content: String): String {
        val prompt = """
请对以下内容进行摘要，保留关键信息，控制在 2000 字以内：

$content
"""
        val response = llmConnector.complete(prompt)
        return response.choices.firstOrNull()?.message?.content ?: content.take(MAX_RESULT_LENGTH)
    }
}
```

### 3.10 SessionState

**职责：**
- 会话级状态管理
- 任务进度追踪
- 绑定 CoroutineScope 支持取消

**接口定义：**

```kotlin
class SessionState(
    val sessionId: String = UUID.randomUUID().toString(),
    val scope: CoroutineScope
) {
    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress

    private val _status = MutableStateFlow(SessionStatus.IDLE)
    val status: StateFlow<SessionStatus> = _status

    private val _currentDAG = MutableStateFlow<TaskDAG?>(null)
    val currentDAG: StateFlow<TaskDAG?> = _currentDAG

    private val _nodeResults = MutableStateFlow<Map<String, NodeResult>>(emptyMap())
    val nodeResults: StateFlow<Map<String, NodeResult>> = _nodeResults

    /**
     * 更新进度
     */
    fun updateProgress(progress: Float) {
        _progress.value = progress
    }

    /**
     * 更新状态
     */
    fun updateStatus(status: SessionStatus) {
        _status.value = status
    }

    /**
     * 取消执行
     */
    fun cancel() {
        scope.cancel()
        _status.value = SessionStatus.CANCELLED
    }
}

enum class SessionStatus {
    IDLE,
    PLANNING,
    EXECUTING,
    COMPLETED,
    FAILED,
    CANCELLED
}
```

### 3.11 ExecutionTrace

**职责：**
- 记录执行轨迹
- 用于调试和日志

**接口定义：**

```kotlin
class ExecutionTrace {
    private val entries = mutableListOf<TraceEntry>()

    fun record(result: NodeResult) {
        entries.add(TraceEntry(
            timestamp = System.currentTimeMillis(),
            nodeId = result.nodeId,
            success = result.success,
            output = result.output,
            error = result.error,
            attempts = result.attempts,
            executionTimeMs = result.executionTimeMs
        ))
    }

    fun toList(): List<TraceEntry> = entries.toList()

    fun toJson(): String {
        // 序列化为 JSON
    }
}

data class TraceEntry(
    val timestamp: Long,
    val nodeId: String,
    val success: Boolean,
    val output: Any?,
    val error: String?,
    val attempts: Int,
    val executionTimeMs: Long
)
```

### 3.12 ValidationHook

**职责：**
- 可选的后处理验证钩子
- 用户可注册自定义验证逻辑

**接口定义：**

```kotlin
interface ValidationHook {
    /**
     * 验证执行结果
     * @return 验证报告，null 表示验证通过
     */
    suspend fun validate(
        result: DAGResult,
        context: ExecutionContext
    ): ValidationReport?
}

data class ValidationReport(
    val passed: Boolean,
    val issues: List<ValidationIssue>,
    val suggestions: List<String> = emptyList()
)

/**
 * 钩子注册器
 */
class HookRegistry {
    private val hooks = mutableListOf<ValidationHook>()

    fun register(hook: ValidationHook) {
        hooks.add(hook)
    }

    fun unregister(hook: ValidationHook) {
        hooks.remove(hook)
    }

    suspend fun runAll(
        result: DAGResult,
        context: ExecutionContext
    ): List<ValidationReport> {
        return hooks.mapNotNull { it.validate(result, context) }
    }
}
```

---

## 4. 与现有架构集成

### 4.1 集成入口

在 `DefaultChatCoordinator` 中集成 `AgentOrchestrator`：

```kotlin
class DefaultChatCoordinator(
    // 现有依赖...
    private val agentOrchestrator: AgentOrchestrator
) : ChatCoordinator {

    override suspend fun processMessage(
        message: String,
        roleId: String,
        callback: ChatCallback?
    ): ChatResult {
        // 构建请求
        val request = buildRequest(message, roleId)

        // 创建会话 Scope
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // 委托给 AgentOrchestrator
        val response = agentOrchestrator.execute(
            scope = sessionScope,
            request = request,
            callback = adaptCallback(callback)
        )

        return adaptResponse(response)
    }
}
```

### 4.2 FastPath 复用

简单请求直接复用现有策略：

```kotlin
class AgentOrchestrator {
    private suspend fun executeSimple(
        request: GenerationRequest,
        callback: AgentExecutionCallback?
    ): Response {
        // 直接使用现有策略工厂
        val strategy = strategyFactory.getStrategy(request.intent.intent)
        val result = strategy.generate(request)
        return result.response
    }
}
```

### 4.3 工具层复用

`ExecutorAgent` 直接调用现有工具执行层：

- `LocalToolCenter` - 本地工具
- `MCPManager` - MCP 工具
- `ToolExecutionHandler` - 工具执行处理器

无需修改现有工具层代码。

---

## 5. 文件结构

```
app/src/main/java/com/example/chat/core/agent/
├── AgentOrchestrator.kt          # 主协调器
├── ComplexityAnalyzer.kt         # 复杂度分析器
├── BaseAgent.kt                  # Agent 基类
├── agents/
│   ├── PlannerAgent.kt           # 规划 Agent
│   └── ExecutorAgent.kt          # 执行 Agent
├── dag/
│   ├── DAGEngine.kt              # DAG 引擎
│   ├── DAGBuilder.kt             # DAG 构建（LLM）
│   ├── DAGValidator.kt           # DAG 验证（规则）
│   ├── DAGScheduler.kt           # DAG 调度器
│   ├── RetryHandler.kt           # 节点级重试处理
│   ├── TaskNode.kt               # 任务节点模型
│   └── TaskDAG.kt                # 任务 DAG 模型
├── retry/
│   ├── ErrorAnalyzer.kt          # 错误分析（LLM）
│   └── RetryPolicy.kt            # 重试策略
├── processor/
│   └── ResultProcessor.kt        # 结果处理器
├── hooks/
│   ├── ValidationHook.kt         # 验证钩子接口
│   └── HookRegistry.kt           # 钩子注册器
└── state/
    ├── SessionState.kt           # 会话状态
    └── ExecutionTrace.kt         # 执行追踪
```

---

## 6. 依赖注入

```kotlin
@Module
object AgentModule {

    @Provides
    @Singleton
    fun provideAgentOrchestrator(
        context: Context,
        strategyFactory: ResponseStrategyFactory,
        plannerAgent: PlannerAgent,
        dagEngine: DAGEngine,
        executorAgent: ExecutorAgent,
        complexityAnalyzer: ComplexityAnalyzer,
        gson: Gson
    ): AgentOrchestrator {
        return AgentOrchestrator(
            context = context,
            strategyFactory = strategyFactory,
            plannerAgent = plannerAgent,
            dagEngine = dagEngine,
            executorAgent = executorAgent,
            complexityAnalyzer = complexityAnalyzer,
            gson = gson
        )
    }

    @Provides
    @Singleton
    fun provideDAGEngine(
        builder: DAGBuilder,
        validator: DAGValidator,
        scheduler: DAGScheduler,
        gson: Gson
    ): DAGEngine {
        return DAGEngine(builder, validator, scheduler, gson)
    }

    @Provides
    @Singleton
    fun provideDAGScheduler(
        executorAgent: ExecutorAgent,
        retryHandler: RetryHandler,
        resultProcessor: ResultProcessor
    ): DAGScheduler {
        return DAGScheduler(executorAgent, retryHandler, resultProcessor)
    }

    // 其他组件...
}
```

---

## 7. 测试策略

### 7.1 单元测试

| 组件 | 测试重点 |
|------|----------|
| ComplexityAnalyzer | 复杂度判断准确性 |
| DAGValidator | 环检测、参数验证、自动修正 |
| DAGScheduler | 拓扑排序、并行执行、取消传播 |
| RetryHandler | 重试逻辑、错误分析集成 |

### 7.2 集成测试

| 场景 | 验证点 |
|------|--------|
| 简单请求 | FastPath 正确路由 |
| 复杂请求 | DAG 完整执行流程 |
| 并行节点 | 无依赖节点并行执行 |
| 失败重试 | 智能重试正确触发 |
| 取消传播 | Scope 取消级联传播 |

### 7.3 性能测试

| 指标 | 目标 |
|------|------|
| 简单请求延迟 | < 100ms（相比现有无增加） |
| DAG 构建时间 | < 2s |
| 并行效率 | 2 个独立节点执行时间 ≈ 单节点 |

---

## 8. 风险与缓解

| 风险 | 影响 | 缓解措施 |
|------|------|----------|
| LLM 输出格式错误 | DAG 解析失败 | 规则验证 + 自动修正 + 降级到 FastPath |
| DAG 构建延迟 | 用户等待时间长 | 复杂度判断优化 + 进度反馈 |
| 并发竞争 | 状态不一致 | 使用 StateFlow + 原子操作 |
| 内存占用 | 大 DAG 内存溢出 | 节点结果及时清理 + 结果压缩 |

---

## 9. 后续优化方向

1. **跨会话记忆** - 记录历史执行，优化规划策略
2. **DAG 模板库** - 常见任务预定义模板，减少 LLM 调用
3. **流式输出** - DAG 执行过程中流式返回中间结果
4. **可视化调试** - DAG 执行可视化，便于调试

---

## 10. 实施阶段

### 阶段一：基础框架（1-2 周）
- AgentOrchestrator + ComplexityAnalyzer
- FastPath 集成
- SessionState + ExecutionTrace

### 阶段二：DAG 核心（2-3 周）
- DAGBuilder + DAGValidator
- DAGScheduler（单线程）
- TaskNode/TaskDAG 模型

### 阶段三：并行与重试（1-2 周）
- DAGScheduler 并行调度
- RetryHandler + ErrorAnalyzer
- 取消传播

### 阶段四：集成与测试（1-2 周）
- 与现有架构集成
- 单元测试 + 集成测试
- 性能优化

---

## 附录：关键 Prompt 模板

### A. 任务规划 Prompt

```
你是一个任务规划专家。请分析用户请求，将其分解为可并行执行的任务图。

## 输入
用户请求：{{userMessage}}
可用工具：{{tools}}

## 输出要求
输出 JSON 格式的任务图...

[详见 3.2 节]
```

### B. 错误分析 Prompt

```
你是一个错误分析专家。请分析工具执行失败的原因，并提供修正方案。

## 工具信息
工具名称：{{toolName}}
...

[详见 3.7 节]
```

### C. 结果摘要 Prompt

```
请对以下内容进行摘要，保留关键信息，控制在 2000 字以内：

{{content}}
```
