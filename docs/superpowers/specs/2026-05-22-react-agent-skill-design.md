# ReAct Agent + Skill 框架设计

> 日期：2026-05-22
> 状态：待审批
> 目标：用 ReAct 模式替代现有 DefaultChatCoordinator，从现有能力拆分子 Agent/Skill

---

## 1. 背景与目标

### 1.1 现有架构

当前消息处理链路：

```
用户消息 → ChatOrchestrator → DefaultChatCoordinator
  → IntentLLMRecognizer.recognize()     // 第一次 LLM 调用：意图识别
  → IntentProcessorFactory.getProcessor()
  → ResponseGenerator.generateAndLog()
    → ResponseStrategyFactory.getStrategy()  // 按意图选策略
    → Strategy.generate()                    // 第二次 LLM 调用：生成响应
    → ToolExecutionHandler.executeToolCalls() // 如有工具调用
    → ToolExecutionHandler.generateWithToolResults() // 第三次+ LLM 调用
  → processBotResponse()                 // 分句、存记忆、UI 消息
```

### 1.2 现有架构的局限

| 局限 | 影响 |
|------|------|
| 意图 → 策略是硬编码映射 | 新能力必须新增 IntentType + Strategy |
| 工具调用是被动的 | LLM 只能在 Strategy 内部调用工具，不能跨策略组合 |
| 缺乏反思能力 | 工具执行失败后无法调整策略，只能简单重试 |
| 多步骤任务困难 | 需要多个工具协作的场景（如"查天气再提醒我带伞"）难以实现 |

### 1.3 升级目标

- **ReAct 循环**：思考 → 行动 → 观察，支持多步骤自主决策
- **替代 DefaultChatCoordinator**：作为新的消息处理核心
- **复用现有工具层**：LocalToolCenter、MCPManager、ToolExecutionHandler 不变
- **快速通道**：纯对话和确定性流程不进入 ReAct，零额外开销
- **Skill 扩展点**：为未来复杂内部流程预留接口

---

## 2. 架构设计

### 2.1 整体数据流

```
用户消息
  ↓
ChatOrchestrator.processUserMessage()  ← 不变
  ↓
ReActChatCoordinator (替代 DefaultChatCoordinator)
  │
  ├─ 1. 构建用户消息、处理图片       ← 复用现有逻辑
  ├─ 2. 存入短期记忆                 ← 复用 SlidingWindowMemory
  ├─ 3. IntentLLMRecognizer.recognize() ← 复用现有意图识别
  ├─ 4. IntentProcessorFactory.preprocess() ← 复用现有预处理
  │
  ├─ 5. 路由判断（基于 IntentResult）
  │     │
  │     ├─ CHAT + confidence > 0.8
  │     │   → FastPath: ResponseGenerator.generateAndLog() ← 走现有 ChatStrategy
  │     │
  │     ├─ IMAGE_GENERATE
  │     │   → FastPath: ResponseGenerator.generateAndLog() ← 走现有 ImageGenerateStrategy
  │     │
  │     ├─ ROLE_SWITCH / MODEL_SWITCH / SYSTEM_COMMAND / VOICE_INPUT
  │     │   → FastPath: ResponseGenerator.generateAndLog() ← 走现有对应 Strategy
  │     │
  │     └─ MCP_INVOKE / LOCAL_TOOL_CALL / UNKNOWN / 低 confidence
  │         → ReActAgent.run() ← 进入 ReAct 循环
  │
  ├─ 6. 收集工具执行记录             ← ToolContextManager
  └─ 7. processBotResponse()          ← 复用现有分句/存记忆/UI 消息逻辑
```

### 2.2 ReAct 循环

```
ReActAgent.run(input):
  scratchpad = []  // 思考记录

  for step in 1..maxSteps:
    // 1. Thought: LLM 分析当前状态
    llmResponse = callLLM(
      systemPrompt = reactSystemPrompt,
      tools = allAvailableTools,
      conversationHistory = input.context,
      scratchpad = scratchpad
    )

    // 2. 解析 LLM 输出
    parsed = parseReActOutput(llmResponse)

    // 3. Action: 执行动作
    when (parsed.action):
      InvokeTool(name, params):
        observation = toolExecutionHandler.executeToolCalls([toolCall])
        scratchpad.add(Step(thought, action, observation))

      Finish(answer):
        return AgentOutput(finalAnswer = answer, steps = scratchpad)

  // 超过 maxSteps
  return AgentOutput(finalAnswer = fallbackResponse, steps = scratchpad)
```

### 2.3 关键设计决策

| 决策 | 理由 |
|------|------|
| 保留 IntentLLMRecognizer | ReAct 的 Thought 步骤虽然自带意图理解，但快速通道需要先判断是否进入 ReAct |
| 快速通道用 IntentResult 判断 | 复用现有意图识别结果，不引入第二套关键词匹配逻辑 |
| 工具全部直接暴露 | 不把工具包装成 Skill，避免 LLM 选择困难（Tool vs Skill） |
| IMAGE_GENERATE 走 FastPath | 确定性流程（enhance → generate），ReAct 是纯开销 |
| Skill 仅保留接口 | 当前无实现类，未来有内部状态机流程时按需添加 |

---

## 3. 新增文件

### 3.1 文件结构

```
app/src/main/java/com/example/chat/core/agent/
├── ReActAgent.kt              # ReAct 循环引擎
├── ReActChatCoordinator.kt    # 替代 DefaultChatCoordinator
├── AgentConfig.kt             # 配置
├── AgentModels.kt             # 数据模型
├── AgentCallback.kt           # 执行回调接口
├── ReActPromptBuilder.kt      # Prompt 构建器
└── skill/
    ├── Skill.kt               # 接口（扩展点）
    └── SkillRegistry.kt       # 注册中心

app/src/main/assets/prompts/
└── react_agent.json           # ReAct Prompt 模板
```

### 3.2 AgentModels.kt

```kotlin
package com.example.chat.core.agent

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.role.BotRole

/**
 * ReAct Agent 输入
 */
data class AgentInput(
    val userMessage: String,
    val conversationContext: ConversationContext,
    val role: BotRole,
    val sessionId: String,
    val imageBase64List: List<String> = emptyList(),
    val quotedImageBase64: String? = null,
    val locationInfo: com.example.chat.core.response.LocationInfo? = null
)

/**
 * ReAct Agent 输出
 */
data class AgentOutput(
    val finalAnswer: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val totalTokensUsed: Int = 0
)

/**
 * 单个 ReAct 步骤
 */
data class ReActStep(
    val index: Int,
    val thought: String,
    val action: AgentAction?,
    val observation: String?,
    val durationMs: Long
)

/**
 * Agent 动作（密封类）
 */
sealed class AgentAction {
    data class InvokeTool(
        val name: String,
        val params: Map<String, Any?>
    ) : AgentAction()

    data class Finish(
        val answer: String
    ) : AgentAction()
}
```

### 3.3 AgentConfig.kt

```kotlin
package com.example.chat.core.agent

/**
 * Agent 配置
 * globalMaxSteps 可通过 PreferencesStorage 动态读取
 */
data class AgentConfig(
    val globalMaxSteps: Int = 5,
    val thoughtTimeoutMs: Long = 15_000,
    val actionTimeoutMs: Long = 30_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f
)
```

### 3.4 AgentCallback.kt

```kotlin
package com.example.chat.core.agent

/**
 * Agent 执行过程回调
 * 用于向 UI 实时报告 ReAct 步骤进度
 */
interface AgentCallback {
    fun onThought(stepIndex: Int, thought: String)
    fun onActionStart(stepIndex: Int, action: AgentAction)
    fun onObservation(stepIndex: Int, observation: String)
    fun onFinish(output: AgentOutput)
}
```

### 3.5 ReActAgent.kt

```kotlin
package com.example.chat.core.agent

import android.content.Context
import android.util.Log
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.response.ToolExecutionHandler
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import com.google.gson.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReActAgent @Inject constructor(
    @ApplicationContext private val context: Context,  // 通过 DI 注入，不用静态方法
    private val toolExecutionHandler: ToolExecutionHandler,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val promptBuilder: ReActPromptBuilder,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "ReActAgent"
    }

    /**
     * 执行 ReAct 循环
     * config 由调用方实时构建，确保 maxSteps 等配置读取到最新值
     */
    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: com.example.chat.core.response.ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()

        // 收集所有可用工具
        val tools = buildList {
            addAll(LocalToolProvider.getLocalTools())
            addAll(mcpManager.getEnabledToolDefinitions())
        }

        val maxSteps = config.globalMaxSteps

        for (stepIndex in 1..maxSteps) {
            val stepStart = System.currentTimeMillis()
            Log.d(TAG, "=== ReAct Step $stepIndex/$maxSteps ===")

            // 1. 构建 Prompt 并调用 LLM
            val systemPrompt = promptBuilder.buildSystemPrompt(
                role = input.role,
                tools = tools,
                maxSteps = maxSteps
            )
            val userPrompt = promptBuilder.buildUserPrompt(
                userMessage = input.userMessage,
                conversationHistory = input.conversationContext,
                scratchpad = scratchpad,
                stepIndex = stepIndex
            )

            val llmResult = callLLM(systemPrompt, userPrompt, tools)
            if (llmResult == null) {
                Log.e(TAG, "LLM 调用失败")
                return@withContext AgentOutput(
                    finalAnswer = "抱歉，处理时遇到问题",
                    steps = steps,
                    totalTokensUsed = totalTokens
                )
            }
            totalTokens += llmResult.tokensUsed

            // 2. 解析 LLM 输出
            val parsed = parseReActOutput(llmResult.content)
            val thought = parsed.thought
            Log.d(TAG, "Thought: $thought")
            agentCallback?.onThought(stepIndex, thought)

            // 3. 执行 Action
            val action = parsed.action
            if (action == null) {
                // LLM 没有输出有效 action，视为 finish
                val step = ReActStep(stepIndex, thought, null, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                return@withContext AgentOutput(
                    finalAnswer = thought,
                    toolCalls = allToolCalls,
                    steps = steps,
                    totalTokensUsed = totalTokens
                )
            }

            agentCallback?.onActionStart(stepIndex, action)

            when (action) {
                is AgentAction.Finish -> {
                    val step = ReActStep(stepIndex, thought, action, null,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    agentCallback?.let {
                        val output = AgentOutput(
                            finalAnswer = action.answer,
                            toolCalls = allToolCalls,
                            steps = steps,
                            totalTokensUsed = totalTokens
                        )
                        it.onFinish(output)
                    }
                    return@withContext AgentOutput(
                        finalAnswer = action.answer,
                        toolCalls = allToolCalls,
                        steps = steps,
                        totalTokensUsed = totalTokens
                    )
                }

                is AgentAction.InvokeTool -> {
                    // 构建 ResponseToolCall 并执行
                    val toolCall = ResponseToolCall(
                        id = UUID.randomUUID().toString(),
                        name = action.name,
                        arguments = gson.toJson(action.params)
                    )
                    val executedTools = withTimeoutOrNull(config.actionTimeoutMs) {
                        toolExecutionHandler.executeToolCalls(
                            toolCalls = listOf(toolCall),
                            context = context,  // 使用 DI 注入的 ApplicationContext
                            toolExecutionCallback = toolExecutionCallback
                        )
                    } ?: listOf(toolCall.copy(
                        result = "错误: 工具执行超时",
                        isSuccess = false
                    ))

                    allToolCalls.addAll(executedTools)
                    val observation = executedTools.joinToString("\n") { tc ->
                        "${tc.name}: ${tc.result ?: "无结果"}"
                    }
                    Log.d(TAG, "Observation: ${observation.take(200)}")
                    agentCallback?.onObservation(stepIndex, observation)

                    val step = ReActStep(stepIndex, thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
            }
        }

        // 超过最大步数，使用最后一次 thought 作为回答
        Log.w(TAG, "超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        AgentOutput(
            finalAnswer = lastThought,
            toolCalls = allToolCalls,
            steps = steps,
            totalTokensUsed = totalTokens
        )
    }

    /**
     * 调用 LLM
     * 复用现有 LLMProviderFactory + PreferencesStorage 获取配置
     */
    private suspend fun callLLM(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>
    ): LLMCallResult? {
        return try {
            val currentProvider = preferencesStorage.currentProvider
            val roleModelConfig = com.example.chat.core.role.ModelConfig(
                provider = currentProvider,
                baseUrl = preferencesStorage.currentBaseUrl
                    ?: com.example.chat.core.role.ModelConfig.Companion.Defaults.getDefaultBaseUrl(currentProvider),
                modelId = preferencesStorage.currentModelId ?: "",
                apiKey = secureStorage.getModelApiKey(currentProvider)
                    ?: secureStorage.getApiKey() ?: ""
            )
            val connector = LLMProviderFactory.create(currentProvider, roleModelConfig)

            val messages = listOf(
                com.example.chat.core.protocol.APIMessage(role = "system", content = systemPrompt),
                com.example.chat.core.protocol.APIMessage(role = "user", content = userPrompt)
            )

            val request = ChatCompletionRequest(
                model = roleModelConfig.modelId,
                messages = messages,
                stream = false,
                temperature = 0.3f,  // ReAct 推理用低温度
                maxTokens = 2000,
                tools = null,  // 不使用 Function Calling，ReAct 通过 JSON 输出选择工具
                apiKey = roleModelConfig.apiKey ?: "",
                url = "${roleModelConfig.baseUrl.trimEnd('/')}/chat/completions"
            )

            val result = connector.complete(request)
            result.getOrNull()?.let { response ->
                val content = response.choices.firstOrNull()?.message?.content ?: ""
                LLMCallResult(
                    content = content,
                    tokensUsed = response.usage.totalTokens
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "LLM 调用失败: ${e.message}", e)
            null
        }
    }

    /**
     * 解析 ReAct LLM 输出
     * 期望 JSON: {"thought": "...", "action": {"type": "invoke_tool|finish", "name": "...", "params": {...}}}
     */
    private fun parseReActOutput(content: String): ParsedReActOutput {
        return try {
            // 尝试提取 JSON 块
            val jsonStr = extractJson(content)
            val json = gson.fromJson(jsonStr, JsonObject::class.java)

            val thought = json.get("thought")?.asString ?: content
            val actionObj = json.getAsJsonObject("action")

            val action = if (actionObj != null) {
                val type = actionObj.get("type")?.asString
                when (type) {
                    "invoke_tool" -> {
                        val name = actionObj.get("name")?.asString ?: ""
                        val params = if (actionObj.has("params")) {
                            gson.fromJson(actionObj.get("params"), Map::class.java) as? Map<String, Any?>
                                ?: emptyMap()
                        } else emptyMap()
                        AgentAction.InvokeTool(name, params)
                    }
                    "finish" -> {
                        val answer = actionObj.get("answer")?.asString
                            ?: actionObj.get("params")?.asJsonObject?.get("answer")?.asString
                            ?: thought
                        AgentAction.Finish(answer)
                    }
                    else -> null
                }
            } else null

            ParsedReActOutput(thought, action)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 解析失败: ${e.message}")
            // 兜底：提取第一个 { 之前的自然语言部分，避免把 JSON 片段返回给用户
            val naturalText = content.substringBefore("{").trim()
            val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
            ParsedReActOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
        }
    }

    /**
     * 从 LLM 输出中提取 JSON
     * 支持 ```json ... ``` 和裸 JSON
     */
    private fun extractJson(content: String): String {
        // 尝试匹配 ```json ... ```
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }

        // 尝试匹配裸 JSON
        val jsonRegex = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }

        return content
    }

    private data class LLMCallResult(val content: String, val tokensUsed: Int)
    private data class ParsedReActOutput(val thought: String, val action: AgentAction?)
}
```

### 3.6 ReActPromptBuilder.kt

```kotlin
package com.example.chat.core.agent

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.role.BotRole
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReActPromptBuilder @Inject constructor(
    private val gson: Gson
) {
    /**
     * 构建 ReAct System Prompt
     */
    fun buildSystemPrompt(
        role: BotRole,
        tools: List<ToolDefinition>,
        maxSteps: Int
    ): String {
        val toolDescriptions = tools.joinToString("\n") { tool ->
            val params = gson.toJson(tool.function.parameters)
            "- ${tool.function.name}: ${tool.function.description}\n  参数: $params"
        }

        return """你是一个智能助手，使用 ReAct（推理-行动-观察）模式来帮助用户。

## 角色
${role.name}: ${role.description}

## 可用工具
$toolDescriptions

## 执行规则
1. 每步输出一个 JSON，包含 thought 和 action
2. action.type 只有两种值：
   - "invoke_tool": 调用一个工具，必须提供 name 和 params
   - "finish": 任务完成，提供 answer（直接面向用户的最终回答）
3. 根据工具返回的 observation 决定下一步
4. 最多执行 $maxSteps 步，尽量少步完成
5. 如果第一步就能直接回答用户，直接 finish，不要多余调用工具
6. finish 时的 answer 必须是自然语言，直接给用户看

## 输出格式（严格 JSON，不要输出其他内容）
```json
{
  "thought": "我的推理过程...",
  "action": {
    "type": "invoke_tool",
    "name": "工具名称",
    "params": { "参数名": "参数值" }
  }
}
```

或者任务完成时：
```json
{
  "thought": "已经收集到足够信息...",
  "action": {
    "type": "finish",
    "answer": "面向用户的最终回答"
  }
}
```"""
    }

    /**
     * 构建 User Prompt
     * 包含对话历史和已有的 ReAct 步骤
     */
    fun buildUserPrompt(
        userMessage: String,
        conversationHistory: ConversationContext,
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        // 对话历史（最近 6 条）
        val recentMessages = conversationHistory.messages.takeLast(6)
        if (recentMessages.isNotEmpty()) {
            sb.appendLine("## 对话历史")
            for (msg in recentMessages) {
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                sb.appendLine("$sender: ${msg.content}")
            }
            sb.appendLine()
        }

        // 已有的 ReAct 步骤（只保留最近 3 步，防止 prompt 线性增长）
        val recentSteps = scratchpad.takeLast(3)
        if (recentSteps.isNotEmpty()) {
            sb.appendLine("## 已执行的步骤")
            if (scratchpad.size > 3) {
                sb.appendLine("（更早的 ${scratchpad.size - 3} 步已省略）")
            }
            for (step in recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                if (step.action is AgentAction.InvokeTool) {
                    sb.appendLine("Action: invoke_tool(${step.action.name})")
                }
                if (step.observation != null) {
                    // 截断观察结果，复用 ToolContextManager 的长度限制
                    sb.appendLine("Observation: ${step.observation.take(ToolContextManager.MAX_RESULT_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        // 当前用户消息
        sb.appendLine("## 用户消息")
        sb.appendLine(userMessage)
        sb.appendLine()
        sb.appendLine("请输出第 $stepIndex 步的 JSON：")

        return sb.toString()
    }
}
```

### 3.7 Skill 接口（扩展点）

```kotlin
// core/agent/skill/Skill.kt
package com.example.chat.core.agent.skill

import com.example.chat.core.agent.AgentCallback
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.response.ToolExecutionHandler
import com.example.chat.core.role.BotRole

/**
 * Skill 接口
 * 用于封装有内部状态机/多步骤流程的复杂能力
 * 当前无实现类，预留为扩展点
 */
interface Skill {
    val id: String
    val name: String
    val description: String
    val maxSteps: Int

    suspend fun execute(
        input: SkillInput,
        toolExecutor: ToolExecutionHandler,
        callback: AgentCallback?
    ): SkillOutput
}

data class SkillInput(
    val userMessage: String,
    val context: ConversationContext,
    val role: BotRole,
    val params: Map<String, Any?> = emptyMap()
)

data class SkillOutput(
    val result: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val success: Boolean,
    val metadata: Map<String, Any> = emptyMap()
)
```

```kotlin
// core/agent/skill/SkillRegistry.kt
package com.example.chat.core.agent.skill

import com.example.chat.core.protocol.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Skill 注册中心
 * 当前为空，未来有 Skill 实现时在此注册
 */
@Singleton
class SkillRegistry @Inject constructor() {
    private val skills = mutableMapOf<String, Skill>()

    fun register(skill: Skill) {
        skills[skill.id] = skill
    }

    fun unregister(skillId: String) {
        skills.remove(skillId)
    }

    fun getSkill(skillId: String): Skill? = skills[skillId]

    fun getAllSkills(): List<Skill> = skills.values.toList()

    /**
     * 将已注册的 Skill 转换为 ToolDefinition
     * 供 ReAct Agent 识别和调用
     */
    fun toToolDefinitions(): List<ToolDefinition> {
        return skills.values.map { skill ->
            ToolDefinition(
                type = "function",
                function = ToolDefinition.FunctionDef(
                    name = "skill_${skill.id}",
                    description = "[Skill] ${skill.description}",
                    parameters = mapOf(
                        "type" to "object",
                        "properties" to mapOf(
                            "input" to mapOf(
                                "type" to "string",
                                "description" to "传给技能的自然语言输入"
                            )
                        ),
                        "required" to listOf("input")
                    )
                )
            )
        }
    }
}
```

### 3.8 ReAct Prompt 模板文件

```json
// assets/prompts/react_agent.json
{
  "id": "react_agent",
  "name": "ReAct Agent System Prompt",
  "description": "ReAct 推理-行动-观察循环的系统提示词",
  "version": "1.0",
  "template": "...",
  "variables": ["roleName", "roleDescription", "tools", "maxSteps"],
  "cacheable": true,
  "cacheScope": "static"
}
```

---

## 4. 现有文件修改

### 4.1 ReActChatCoordinator.kt（新文件，替代 DefaultChatCoordinator）

```kotlin
package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.agent.*
import com.example.chat.core.intent.*
import com.example.chat.core.memory.*
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.*
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import com.google.gson.Gson
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 聊天协调器
 * 替代 DefaultChatCoordinator
 *
 * 路由策略：
 * - CHAT + 高 confidence → FastPath（现有 ResponseGenerator）
 * - IMAGE_GENERATE / ROLE_SWITCH / MODEL_SWITCH / SYSTEM_COMMAND → FastPath
 * - MCP_INVOKE / LOCAL_TOOL_CALL / UNKNOWN / 低 confidence → ReAct 循环
 */
@Singleton
class ReActChatCoordinator @Inject constructor(
    // === 现有依赖（与 DefaultChatCoordinator 相同）===
    private val responseGenerator: ResponseGenerator,
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val intentProcessorFactory: IntentProcessorFactory,
    private val roleManager: RoleManager,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val chatLogger: ChatLogger,
    private val messageContextBuilder: MessageContextBuilder,
    private val locationCache: LocationCache,
    private val toolContextManager: ToolContextManager,
    private val promptRuntime: PromptRuntime,
    // === 新增依赖 ===
    private val reActAgent: ReActAgent
) : ChatCoordinator {

    companion object {
        private const val TAG = "ReActCoordinator"
        private const val FAST_PATH_CONFIDENCE_THRESHOLD = 0.8f
        // 走快速通道的意图类型（确定性流程，不需要 ReAct）
        private val FAST_PATH_INTENTS = setOf(
            IntentType.IMAGE_GENERATE,
            IntentType.ROLE_SWITCH,
            IntentType.MODEL_SWITCH,
            IntentType.SYSTEM_COMMAND,
            IntentType.VOICE_INPUT
        )
    }

    private val gson = Gson()

    /**
     * 判断是否走快速通道
     */
    private fun shouldUseFastPath(intentResult: IntentResult): Boolean {
        // 确定性意图直接走 FastPath
        if (intentResult.intent in FAST_PATH_INTENTS) return true

        // 纯对话 + 高 confidence → FastPath
        if (intentResult.intent == IntentType.CHAT
            && intentResult.confidence > FAST_PATH_CONFIDENCE_THRESHOLD) {
            return true
        }

        return false
    }

    // ============================================================
    // processUserMessage: 核心修改点
    // 步骤 1-4（构建消息、存记忆、意图识别、预处理）与原有逻辑完全相同
    // 步骤 5 新增路由判断：FastPath vs ReAct
    // ============================================================

    override suspend fun processUserMessage(
        text: String,
        imageUris: List<String>,
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        skipExtraProcessing: Boolean,
        saveLog: Boolean
    ): Result<Response> {
        return try {
            Log.d(TAG, "Processing: ${text.take(50)}...")

            // === 步骤 1-4: 与 DefaultChatCoordinator 完全相同 ===

            // 1. 构建消息内容
            val messageContent = if (quotedMessage != null) {
                "「${quotedMessage.sender}: ${quotedMessage.content}」\n$text"
            } else text

            // 2. 处理图片
            val imageBase64List = mutableListOf<String>()
            imageUris.forEach { uri ->
                messageContextBuilder.processImageToBase64(uri).onSuccess {
                    imageBase64List.add(it)
                }
            }
            val quotedImageBase64 = quotedMessage?.imageBase64

            // 3. 创建用户消息
            val userMessageMetadata = mutableMapOf<String, Any>()
            if (quotedMessage?.isImage == true && !quotedImageBase64.isNullOrEmpty()) {
                userMessageMetadata["quotedImageBase64"] = quotedImageBase64
                userMessageMetadata["quotedSender"] = quotedMessage.sender
                userMessageMetadata["quotedContent"] = quotedMessage.content
            }
            if (imageBase64List.isNotEmpty()) {
                userMessageMetadata["imageBase64List"] = imageBase64List
            }

            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = if (imageUris.isNotEmpty()) MessageType.IMAGE else MessageType.TEXT,
                content = messageContent,
                timestamp = System.currentTimeMillis(),
                metadata = userMessageMetadata.toMap()
            )

            // 4. 存入短期记忆
            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.remember(userMessage)
            }

            // 5. 意图识别
            val intentResult = recognizeIntent(text, sessionId)
            Log.d(TAG, "Intent: ${intentResult.intent}, confidence: ${intentResult.confidence}")

            // 6. 意图预处理
            val processor = intentProcessorFactory.getProcessor(intentResult.intent)
            val initialContext = IntentProcessContext(
                sessionId = sessionId,
                userMessage = userMessage,
                intentResult = intentResult,
                userEmotionState = null,
                botEmotionState = null,
                emotionHistory = null,
                conversationContext = ConversationContext(
                    sessionId = sessionId,
                    messages = emptyList(),
                    longTermSummary = "",
                    metadata = ContextMetadata()
                )
            )
            val processedContext = if (skipExtraProcessing) {
                initialContext
            } else {
                processor.preprocess(initialContext)
                    ?: return Result.failure(IllegalStateException("Preprocess failed"))
            }

            // 7. 获取角色
            val role = roleManager.getActiveRole()
                ?: return Result.failure(IllegalStateException("No active role"))

            // ============================================================
            // 步骤 8: 路由判断 —— 这是与 DefaultChatCoordinator 的核心区别
            // ============================================================

            val response = if (shouldUseFastPath(intentResult)) {
                // === FastPath: 走现有 ResponseGenerator（策略模式）===
                Log.d(TAG, "FastPath: ${intentResult.intent}")
                generateViaFastPath(
                    intentResult, processedContext, role, imageBase64List,
                    quotedImageBase64, sessionId, skipExtraProcessing,
                    processor, toolExecutionCallback, saveLog
                )
            } else {
                // === ReAct: 进入 ReAct 循环 ===
                Log.d(TAG, "ReAct: ${intentResult.intent}")
                generateViaReAct(
                    text, processedContext, role, imageBase64List,
                    quotedImageBase64, sessionId, toolExecutionCallback
                )
            }

            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process user message", e)
            Result.failure(e)
        }
    }

    /**
     * FastPath: 复用现有 ResponseGenerator + 策略模式
     * 逻辑与 DefaultChatCoordinator 步骤 9-12 相同
     */
    private suspend fun generateViaFastPath(
        intentResult: IntentResult,
        processedContext: IntentProcessContext,
        role: BotRole,
        imageBase64List: List<String>,
        quotedImageBase64: String?,
        sessionId: String,
        skipExtraProcessing: Boolean,
        processor: IntentProcessor,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        saveLog: Boolean
    ): Response {
        val locationInfo = locationCache.getCachedLocation()
        val enabledTools = mcpManager.getEnabledToolDefinitions()
        val (userEmotion, botEmotion, emotionHistory) = if (skipExtraProcessing) {
            Triple(null, null, null)
        } else {
            processor.getEmotionData(processedContext)
        }
        val behaviorParams = if (!skipExtraProcessing && processor is ChatIntentProcessor) {
            processor.getBehaviorParams(processedContext)
        } else null

        val botMessageId = UUID.randomUUID().toString()
        val request = GenerationRequest(
            intent = intentResult,
            context = processedContext.conversationContext,
            role = role,
            constraints = GenerationConstraints(
                maxTokens = preferencesStorage.maxTokens,
                temperature = preferencesStorage.temperature
            ),
            imageDataList = imageBase64List,
            quotedImageData = quotedImageBase64,
            tools = enabledTools,
            userEmotionState = userEmotion,
            botEmotionState = botEmotion,
            emotionHistory = emotionHistory,
            behaviorParams = behaviorParams,
            botEmotionHistory = processedContext.botEmotionHistory,
            messageId = botMessageId,
            locationInfo = locationInfo,
            serverSessionContext = mcpManager.getServerSessionContext()
        )

        return responseGenerator.generateAndLog(request, botMessageId, toolExecutionCallback, saveLog)
    }

    /**
     * ReAct: 进入 ReAct 循环
     */
    private suspend fun generateViaReAct(
        userText: String,
        processedContext: IntentProcessContext,
        role: BotRole,
        imageBase64List: List<String>,
        quotedImageBase64: String?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Response {
        val locationInfo = locationCache.getCachedLocation()

        val agentInput = AgentInput(
            userMessage = userText,
            conversationContext = processedContext.conversationContext,
            role = role,
            sessionId = sessionId,
            imageBase64List = imageBase64List,
            quotedImageBase64 = quotedImageBase64,
            locationInfo = locationInfo
        )

        // 每次调用时实时构建 config，确保读到最新设置值
        val config = AgentConfig(
            globalMaxSteps = preferencesStorage.getMaxRecursions(),
            enableFastPath = true
        )

        val agentOutput = reActAgent.run(
            input = agentInput,
            config = config,
            toolExecutionCallback = toolExecutionCallback
        )

        // 记录工具执行到 ToolContextManager
        // 复用 summarizeArguments() 做智能摘要，与 DefaultChatCoordinator 行为一致
        for (tc in agentOutput.toolCalls) {
            if (tc.isSuccess && tc.result != null) {
                val record = ToolExecutionRecord(
                    toolName = tc.name,
                    toolType = if (tc.name in LocalToolProvider.LOCAL_TOOL_NAMES) ToolType.LOCAL else ToolType.MCP,
                    argumentsSummary = summarizeArguments(tc.arguments),
                    resultSummary = sanitizeAndTruncateResult(tc.result),
                    sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                    timestamp = System.currentTimeMillis()
                )
                toolContextManager.recordToolExecution(sessionId, record)
            }
        }

        // 转换为 Response
        val botMessageId = UUID.randomUUID().toString()
        return Response.TextResponse(
            text = agentOutput.finalAnswer,
            metadata = ResponseMetadata(
                intent = IntentType.CHAT,  // ReAct 统一归类
                tokensUsed = agentOutput.totalTokensUsed,
                logMessageId = botMessageId
            ),
            toolCalls = agentOutput.toolCalls.ifEmpty { null }
        )
    }

    // ============================================================
    // processProactiveMessage 和 processBotResponse: 直接从 DefaultChatCoordinator 复制
    // 这两个方法与 ReAct 无关，逻辑完全不变
    // ============================================================

    override suspend fun processProactiveMessage(
        role: BotRole,
        promptKey: String,
        templateVariables: Map<String, Any>,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Result<Response> {
        // 与 DefaultChatCoordinator.processProactiveMessage() 完全相同
        // 此处省略具体代码，实现时直接从 DefaultChatCoordinator 复制
        return try {
            val renderResult = promptRuntime.render(promptKey, templateVariables)
            val prompt = if (renderResult.success) renderResult.result
            else buildFallbackProactivePrompt(role, promptKey, templateVariables)

            val systemMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.BOT,
                type = MessageType.TEXT,
                content = prompt,
                timestamp = System.currentTimeMillis()
            )
            val intentResult = IntentResult.defaultChat(prompt)
            val enabledTools = mcpManager.getEnabledToolDefinitions()
            val locationInfo = locationCache.getCachedLocation()
            val botMessageId = UUID.randomUUID().toString()

            val request = GenerationRequest(
                intent = intentResult,
                context = ConversationContext(
                    sessionId = sessionId,
                    messages = listOf(systemMessage),
                    longTermSummary = "",
                    metadata = ContextMetadata()
                ),
                role = role,
                constraints = GenerationConstraints(maxTokens = 500, temperature = 0.7f),
                imageDataList = emptyList(),
                quotedImageData = null,
                tools = enabledTools,
                messageId = botMessageId,
                locationInfo = locationInfo,
                serverSessionContext = mcpManager.getServerSessionContext()
            )
            val response = responseGenerator.generateAndLog(request, botMessageId, toolExecutionCallback, saveLog = true)
            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process proactive message", e)
            Result.failure(e)
        }
    }

    override suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        // 【阶段一必须实现】直接从 DefaultChatCoordinator.processBotResponse() 完整复制
        // 包含：分句、MCP App 处理、工具执行记录、存记忆、知识图谱存储
        // 此方法与 ReAct 无关，逻辑与 DefaultChatCoordinator 完全相同
        // 不可使用 TODO()，会抛出 NotImplementedError 导致运行时崩溃
        //
        // 复制来源：DefaultChatCoordinator.kt 第 559-893 行
        // 包含的私有方法也需要一起复制：
        //   - splitIntoSentences()
        //   - handleMCPAppToolCalls()
        //   - summarizeArguments()
        //   - sanitizeAndTruncateResult()
        //   - summarizeJsonResult()
        //   - summarizeJsonObject()
        //   - determineToolType()
    }

    // === 私有方法：意图识别（与 DefaultChatCoordinator 相同）===

    private suspend fun recognizeIntent(text: String, sessionId: String): IntentResult {
        val historyMessages = if (sessionId.isNotEmpty()) {
            slidingWindowMemory.getRecentMessages(sessionId, 6)
                .filterNot { it.sender == Sender.USER && it.content == text &&
                    System.currentTimeMillis() - it.timestamp < 5000 }
        } else emptyList()

        return if (preferencesStorage.intentRecognitionEnabled) {
            intentLLMRecognizer.recognize(
                UserInput(text = text, audioData = null, imageData = null, sessionId = sessionId),
                historyMessages
            )
        } else {
            intentRecognizer.recognize(
                UserInput(text = text, audioData = null, imageData = null, sessionId = sessionId)
            )
        }
    }

    // === 私有方法：备用 prompt（与 DefaultChatCoordinator 相同）===

    private fun buildFallbackProactivePrompt(
        role: BotRole, promptKey: String, templateVariables: Map<String, Any>
    ): String {
        val activity = templateVariables["activity"] as? String ?: "任务"
        val time = templateVariables["time"] as? String ?: ""
        val location = templateVariables["location"] as? String ?: ""
        return "你是${role.name}。时间：$time，活动：$activity" +
            if (location.isNotBlank()) "，地点：$location" else ""
    }
}
```

### 4.2 AppModule.kt 修改

修改 `provideChatCoordinator` 方法，切换到 `ReActChatCoordinator`：

```kotlin
// di/AppModule.kt
// ========== 修改点: 替换 ChatCoordinator 绑定 ==========
// AgentConfig 不再作为 Singleton 注入，而是在 generateViaReAct 调用时实时构建
// 这确保 maxSteps 等配置始终读取到用户最新设置
//
// 原有代码：
// fun provideChatCoordinator(...): ChatCoordinator = DefaultChatCoordinator(...)
//
// 替换为：
@Provides
@Singleton
fun provideChatCoordinator(
    // 现有依赖（不变）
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
    toolContextManager: ToolContextManager,
    promptRuntime: PromptRuntime,
    // 新增依赖
    reActAgent: ReActAgent
): ChatCoordinator = ReActChatCoordinator(
    responseGenerator = responseGenerator,
    intentRecognizer = intentRecognizer,
    intentLLMRecognizer = intentLLMRecognizer,
    intentProcessorFactory = intentProcessorFactory,
    roleManager = roleManager,
    mcpManager = mcpManager,
    preferencesStorage = preferencesStorage,
    slidingWindowMemory = slidingWindowMemory,
    chatLogger = chatLogger,
    messageContextBuilder = messageContextBuilder,
    locationCache = locationCache,
    toolContextManager = toolContextManager,
    promptRuntime = promptRuntime,
    reActAgent = reActAgent
)
```

### 4.3 不再需要修改 LocalToolProvider

`ReActAgent` 通过 `@ApplicationContext` 注入 Android Context（与 `DefaultResponseGenerator` 一致），不需要在 `LocalToolProvider` 上添加静态方法。

### 4.4 PreferencesStorage 确认

`AgentConfig.globalMaxSteps` 在每次 `generateViaReAct` 调用时实时读取 `preferencesStorage.getMaxRecursions()`，不需要新增存储字段。`AgentConfig` 不作为 Singleton 注入，而是每次调用时构建。

### 4.5 不需要修改的文件

以下文件无需任何修改：

| 文件 | 原因 |
|------|------|
| `ChatOrchestrator.kt` | 通过 `ChatCoordinator` 接口调用，DI 自动切换到新实现 |
| `ChatCoordinator.kt` | 接口不变 |
| `ResponseGenerator.kt` / `DefaultResponseGenerator.kt` | FastPath 完整复用 |
| `ResponseStrategyFactory.kt` | FastPath 完整复用 |
| `所有 Strategy 类` | FastPath 完整复用 |
| `ToolExecutionHandler.kt` | ReAct 直接调用 |
| `MCPManager.kt` | 工具定义获取不变 |
| `LocalToolCenter.kt` | 工具执行不变 |
| `IntentLLMRecognizer.kt` | 意图识别逻辑不变 |
| `IntentProcessorFactory.kt` | 预处理逻辑不变 |
| `SlidingWindowMemory.kt` | 记忆管理不变 |
| `ToolContextManager.kt` | 工具记录不变 |
| UI 层所有文件 | 通过 ChatOrchestrator 解耦 |

---

## 5. 集成验证清单

### 5.1 DI 注入链

```
AppModule (主 DI 模块)
  ├─ ReActPromptBuilder (Hilt @Inject 自动注入)
  ├─ ReActAgent (Hilt @Inject 自动注入)
  │   ├─ @ApplicationContext Context ← Hilt 自动提供
  │   ├─ ToolExecutionHandler ← 现有
  │   ├─ MCPManager ← 现有
  │   ├─ PreferencesStorage ← 现有
  │   ├─ SecureStorage ← 现有
  │   ├─ ReActPromptBuilder ← 新增
  │   └─ Gson ← 现有
  ├─ SkillRegistry (Hilt @Inject 自动注入)
  └─ provideChatCoordinator() → ReActChatCoordinator
      ├─ 所有 DefaultChatCoordinator 的依赖 ← 现有
      └─ ReActAgent ← 新增
  （AgentConfig 不通过 DI 注入，在 generateViaReAct 调用时实时构建）
```

### 5.2 回退方案

如果 ReAct 出现问题，只需修改 `AppModule.kt` 一行代码：

```kotlin
// 回退到原有实现
): ChatCoordinator = DefaultChatCoordinator(...)
```

`DefaultChatCoordinator` 保留不删除，作为回退选项。

### 5.3 验证场景

| 场景 | 期望行为 | 验证方式 |
|------|----------|----------|
| "你好" | FastPath → ChatStrategy | 日志输出 `FastPath: CHAT` |
| "画一只猫" | FastPath → ImageGenerateStrategy | 日志输出 `FastPath: IMAGE_GENERATE` |
| "今天天气怎么样" | ReAct → 调用天气工具 → 生成回答 | 日志输出 `ReAct: MCP_INVOKE`，观察 steps |
| "帮我打开微信" | ReAct → 调用 openApp → 生成回答 | 日志输出 `ReAct: LOCAL_TOOL_CALL` |
| "查下天气然后提醒我带伞" | ReAct 多步 → 查天气 → 设提醒 | 观察 steps 数量 >= 2 |
| 行程提醒（AI 主动消息）| processProactiveMessage 不走 ReAct | 逻辑不变 |

---

## 6. 风险与缓解

| 风险 | 影响 | 缓解 |
|------|------|------|
| LLM 输出非法 JSON | ReAct 步骤失败 | `parseReActOutput` 兜底：非法 JSON 视为 Finish |
| ReAct 多步增加延迟 | 简单工具调用变慢 | 快速通道 + globalMaxSteps 限制 |
| Token 消耗增加 | 成本上升 | 每步 scratchpad 控制长度，用低温度 (0.3) |
| 意图识别 confidence 不准 | 该走快速通道的进了 ReAct | 阈值可调 (`fastPathConfidenceThreshold`)，观察日志调优 |
| ReAct 死循环 | 无限调同一个工具 | maxSteps 硬限制 + 步骤去重检测（后续优化） |

---

## 7. 后续优化方向

1. **流式输出**：ReAct 每步 Thought 实时推送到 UI（当前是等全部完成）
2. **步骤去重**：检测连续调用相同工具 + 相同参数，自动终止
3. **Skill 实现**：当出现真正需要内部状态机的场景时，实现具体 Skill
4. **日志增强**：ReAct 步骤写入 ChatLogger，支持调试回放
5. **并行工具调用**：单步内多个独立工具并行执行（可选集成 DAG 设计）

---

## 8. 实施阶段

### 阶段一：核心框架（预计工作量小）
1. 新增 `core/agent/` 目录下所有文件
2. `ReActChatCoordinator.processBotResponse()` 从 DefaultChatCoordinator **完整复制**（阻塞项）
3. `ReActChatCoordinator` 的 `summarizeArguments` 等私有方法从 DefaultChatCoordinator 复制
4. 修改 `AppModule.kt` DI 绑定
5. 基本功能验证

### 阶段二：完善与测试
1. ReAct Prompt 调优（温度、格式引导、工具描述精简）
3. 端到端场景验证
4. 快速通道阈值调优

### 阶段三：增强（按需）
1. 流式输出
2. 步骤去重
3. 日志系统集成
4. Skill 实现
