# ReAct Agent + Skill Framework Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace `DefaultChatCoordinator` with a ReAct-based coordinator that supports multi-step tool calling via a think-act-observe loop, while preserving fast-path routing for simple intents.

**Architecture:** `ReActChatCoordinator` implements `ChatCoordinator` interface. It reuses the existing intent recognizer to route: CHAT/IMAGE_GENERATE/etc go through existing strategies (fast path), while MCP_INVOKE/LOCAL_TOOL_CALL/UNKNOWN go through a `ReActAgent` that runs a JSON-based ReAct loop calling existing `ToolExecutionHandler`. Skill interface is defined as a future extension point with no current implementations.

**Tech Stack:** Kotlin, Hilt DI, Coroutines, Gson, existing LLMConnector/ToolExecutionHandler/MCPManager

---

## File Map

### New Files

| File | Responsibility |
|------|---------------|
| `core/agent/AgentModels.kt` | Data classes: `AgentInput`, `AgentOutput`, `ReActStep`, `AgentAction` |
| `core/agent/AgentConfig.kt` | Config data class (maxSteps, timeouts) |
| `core/agent/AgentCallback.kt` | Callback interface for UI progress reporting |
| `core/agent/ReActPromptBuilder.kt` | Builds system/user prompts for the ReAct loop |
| `core/agent/ReActAgent.kt` | Core ReAct loop engine |
| `core/agent/skill/Skill.kt` | Skill interface + SkillInput/SkillOutput (extension point) |
| `core/agent/skill/SkillRegistry.kt` | Skill registry (empty, extension point) |
| `core/chat/ReActChatCoordinator.kt` | Replaces DefaultChatCoordinator, adds routing + ReAct path |

### Modified Files

| File | Change |
|------|--------|
| `di/AppModule.kt:538-560` | Swap `DefaultChatCoordinator` → `ReActChatCoordinator` in `provideChatCoordinator` |

### Unchanged Files (Verify)

`ChatOrchestrator.kt`, `ChatCoordinator.kt`, `DefaultChatCoordinator.kt` (kept as fallback), `ResponseGenerator.kt`, `DefaultResponseGenerator.kt`, `ResponseStrategyFactory.kt`, all Strategy classes, `ToolExecutionHandler.kt`, `MCPManager.kt`, `LocalToolCenter.kt`, `IntentLLMRecognizer.kt`, `IntentProcessorFactory.kt`, `SlidingWindowMemory.kt`, `ToolContextManager.kt`, all UI files.

---

All file paths below are relative to `app/src/main/java/com/example/chat/`.

## Task 1: Data Models (`AgentModels.kt`, `AgentConfig.kt`, `AgentCallback.kt`)

**Files:**
- Create: `core/agent/AgentModels.kt`
- Create: `core/agent/AgentConfig.kt`
- Create: `core/agent/AgentCallback.kt`

- [ ] **Step 1: Create `AgentModels.kt`**

```kotlin
package com.example.chat.core.agent

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.role.BotRole

data class AgentInput(
    val userMessage: String,
    val conversationContext: ConversationContext,
    val role: BotRole,
    val sessionId: String,
    val imageBase64List: List<String> = emptyList(),
    val quotedImageBase64: String? = null,
    val locationInfo: LocationInfo? = null
)

data class AgentOutput(
    val finalAnswer: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val totalTokensUsed: Int = 0
)

data class ReActStep(
    val index: Int,
    val thought: String,
    val action: AgentAction?,
    val observation: String?,
    val durationMs: Long
)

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

- [ ] **Step 2: Create `AgentConfig.kt`**

```kotlin
package com.example.chat.core.agent

data class AgentConfig(
    val globalMaxSteps: Int = 5,
    val thoughtTimeoutMs: Long = 15_000,
    val actionTimeoutMs: Long = 30_000,
    val enableFastPath: Boolean = true,
    val fastPathConfidenceThreshold: Float = 0.8f
)
```

- [ ] **Step 3: Create `AgentCallback.kt`**

```kotlin
package com.example.chat.core.agent

interface AgentCallback {
    fun onThought(stepIndex: Int, thought: String)
    fun onActionStart(stepIndex: Int, action: AgentAction)
    fun onObservation(stepIndex: Int, observation: String)
    fun onFinish(output: AgentOutput)
}
```

- [ ] **Step 4: Verify project compiles**

Run: `./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL (new files have no dependencies beyond existing project types)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/AgentModels.kt \
       app/src/main/java/com/example/chat/core/agent/AgentConfig.kt \
       app/src/main/java/com/example/chat/core/agent/AgentCallback.kt
git commit -m "feat(agent): add ReAct agent data models and config"
```

---

## Task 2: Skill Extension Point (`Skill.kt`, `SkillRegistry.kt`)

**Files:**
- Create: `core/agent/skill/Skill.kt`
- Create: `core/agent/skill/SkillRegistry.kt`

- [ ] **Step 1: Create `Skill.kt`**

```kotlin
package com.example.chat.core.agent.skill

import com.example.chat.core.agent.AgentCallback
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.response.ToolExecutionHandler
import com.example.chat.core.role.BotRole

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

- [ ] **Step 2: Create `SkillRegistry.kt`**

```kotlin
package com.example.chat.core.agent.skill

import com.example.chat.core.protocol.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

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

- [ ] **Step 3: Verify project compiles**

Run: `./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/skill/Skill.kt \
       app/src/main/java/com/example/chat/core/agent/skill/SkillRegistry.kt
git commit -m "feat(agent): add Skill interface and SkillRegistry extension point"
```

---

## Task 3: ReAct Prompt Builder (`ReActPromptBuilder.kt`)

**Files:**
- Create: `core/agent/ReActPromptBuilder.kt`

- [ ] **Step 1: Create `ReActPromptBuilder.kt`**

```kotlin
package com.example.chat.core.agent

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.role.BotRole
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReActPromptBuilder @Inject constructor(
    private val gson: Gson
) {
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
                if (step.action is AgentAction.InvokeTool) {
                    sb.appendLine("Action: invoke_tool(${step.action.name})")
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(ToolContextManager.MAX_RESULT_LENGTH)}")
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
}
```

- [ ] **Step 2: Verify project compiles**

Run: `./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/ReActPromptBuilder.kt
git commit -m "feat(agent): add ReAct prompt builder with scratchpad truncation"
```

---

## Task 4: ReAct Agent Engine (`ReActAgent.kt`)

**Files:**
- Create: `core/agent/ReActAgent.kt`

- [ ] **Step 1: Create `ReActAgent.kt`**

Note: The spec referenced `ModelConfig.Companion.Defaults.getDefaultBaseUrl()` but that method does not exist. Use `ModelConfig.create(provider)` instead, which handles default base URLs internally.

```kotlin
package com.example.chat.core.agent

import android.content.Context
import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.response.ToolExecutionHandler
import com.example.chat.core.role.ModelConfig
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
    @ApplicationContext private val context: Context,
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

        val tools = buildList {
            addAll(LocalToolProvider.getLocalTools())
            addAll(mcpManager.getEnabledToolDefinitions())
        }

        val maxSteps = config.globalMaxSteps

        for (stepIndex in 1..maxSteps) {
            val stepStart = System.currentTimeMillis()
            Log.d(TAG, "=== ReAct Step $stepIndex/$maxSteps ===")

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

            val llmResult = callLLM(systemPrompt, userPrompt)
            if (llmResult == null) {
                Log.e(TAG, "LLM 调用失败")
                return@withContext AgentOutput(
                    finalAnswer = "抱歉，处理时遇到问题",
                    steps = steps,
                    totalTokensUsed = totalTokens
                )
            }
            totalTokens += llmResult.tokensUsed

            val parsed = parseReActOutput(llmResult.content)
            val thought = parsed.thought
            Log.d(TAG, "Thought: $thought")
            agentCallback?.onThought(stepIndex, thought)

            val action = parsed.action
            if (action == null) {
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
                    val output = AgentOutput(
                        finalAnswer = action.answer,
                        toolCalls = allToolCalls,
                        steps = steps,
                        totalTokensUsed = totalTokens
                    )
                    agentCallback?.onFinish(output)
                    return@withContext output
                }

                is AgentAction.InvokeTool -> {
                    val toolCall = ResponseToolCall(
                        id = UUID.randomUUID().toString(),
                        name = action.name,
                        arguments = gson.toJson(action.params)
                    )
                    val executedTools = withTimeoutOrNull(config.actionTimeoutMs) {
                        toolExecutionHandler.executeToolCalls(
                            toolCalls = listOf(toolCall),
                            context = context,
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

        Log.w(TAG, "超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        AgentOutput(
            finalAnswer = lastThought,
            toolCalls = allToolCalls,
            steps = steps,
            totalTokensUsed = totalTokens
        )
    }

    private suspend fun callLLM(
        systemPrompt: String,
        userPrompt: String
    ): LLMCallResult? {
        return try {
            val currentProvider = preferencesStorage.currentProvider
            val currentModelId = preferencesStorage.currentModelId ?: ""
            val currentBaseUrl = preferencesStorage.currentBaseUrl

            var apiKey = secureStorage.getModelApiKey(currentProvider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }
            if (apiKey.isNullOrBlank()) {
                Log.e(TAG, "No API key configured")
                return null
            }

            val modelConfig = ModelConfig.create(
                provider = currentProvider,
                modelId = currentModelId,
                apiKey = apiKey,
                baseUrl = currentBaseUrl
            )
            val connector = LLMProviderFactory.create(currentProvider, modelConfig)

            val messages = listOf(
                com.example.chat.core.protocol.APIMessage(role = "system", content = systemPrompt),
                com.example.chat.core.protocol.APIMessage(role = "user", content = userPrompt)
            )

            val request = ChatCompletionRequest(
                model = modelConfig.modelId,
                messages = messages,
                stream = false,
                temperature = 0.3f,
                maxTokens = 2000,
                tools = null,
                apiKey = modelConfig.apiKey ?: "",
                url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"
            )

            val result = connector.complete(request)
            result.getOrNull()?.let { response ->
                LLMCallResult(
                    content = response.choices.firstOrNull()?.message?.content ?: "",
                    tokensUsed = response.usage.totalTokens
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "LLM 调用失败: ${e.message}", e)
            null
        }
    }

    private fun parseReActOutput(content: String): ParsedReActOutput {
        return try {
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
                            @Suppress("UNCHECKED_CAST")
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
            val naturalText = content.substringBefore("{").trim()
            val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
            ParsedReActOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
        }
    }

    private fun extractJson(content: String): String {
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }

        val jsonRegex = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }

        return content
    }

    private data class LLMCallResult(val content: String, val tokensUsed: Int)
    private data class ParsedReActOutput(val thought: String, val action: AgentAction?)
}
```

- [ ] **Step 2: Verify project compiles**

Run: `./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/agent/ReActAgent.kt
git commit -m "feat(agent): add ReAct agent engine with JSON parsing and tool execution"
```

---

## Task 5: ReActChatCoordinator — Core Routing + FastPath + ReAct Path

**Files:**
- Create: `core/chat/ReActChatCoordinator.kt`

This is the largest task. It creates the new coordinator that replaces `DefaultChatCoordinator`. Steps 1-4 of `processUserMessage` are identical to `DefaultChatCoordinator`. The key difference is step 8: routing to FastPath or ReAct.

`processBotResponse()` and all private helper methods (`splitIntoSentences`, `handleMCPAppToolCalls`, `summarizeArguments`, `sanitizeAndTruncateResult`, `summarizeJsonResult`, `summarizeJsonObject`, `determineToolType`) must be copied verbatim from `DefaultChatCoordinator.kt` (lines 72-1019).

- [ ] **Step 1: Create `ReActChatCoordinator.kt`**

Create the file at `core/chat/ReActChatCoordinator.kt`. The full content is:

1. Copy the entire `DefaultChatCoordinator.kt` file as the starting point
2. Rename the class to `ReActChatCoordinator`
3. Add `ReActAgent` as a constructor parameter (after `promptRuntime`)
4. Remove `AgentConfig` from constructor — it is built at call-site
5. Add `FAST_PATH_CONFIDENCE_THRESHOLD = 0.8f` and `FAST_PATH_INTENTS` to companion object
6. Add `shouldUseFastPath(intentResult: IntentResult): Boolean` method
7. In `processUserMessage()`, after step 7 (get role), replace the direct `responseGenerator.generateAndLog()` call with routing logic:
   - If `shouldUseFastPath(intentResult)` → call new `generateViaFastPath()` (which contains the original responseGenerator logic from DefaultChatCoordinator lines 309-358)
   - Else → call new `generateViaReAct()` (new ReAct loop path)
8. Add `generateViaFastPath()` method — extract the existing GenerationRequest build + responseGenerator call
9. Add `generateViaReAct()` method — build AgentInput, construct AgentConfig from PreferencesStorage, call `reActAgent.run()`, record tool executions via ToolContextManager, return Response.TextResponse
10. Keep `processProactiveMessage()` exactly as-is from DefaultChatCoordinator
11. Keep `processBotResponse()` exactly as-is from DefaultChatCoordinator (lines 559-893)
12. Keep ALL private helper methods exactly as-is from DefaultChatCoordinator

The constructor signature:

```kotlin
@Singleton
class ReActChatCoordinator @Inject constructor(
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
    private val reActAgent: ReActAgent
) : ChatCoordinator {
```

The routing logic added to `processUserMessage()` (replaces the direct generateAndLog call at what was originally step 12):

```kotlin
val response = if (shouldUseFastPath(intentResult)) {
    Log.d(TAG, "FastPath: ${intentResult.intent}")
    generateViaFastPath(
        intentResult, processedContext, role, imageBase64List,
        quotedImageBase64, sessionId, skipExtraProcessing,
        processor, toolExecutionCallback, saveLog
    )
} else {
    Log.d(TAG, "ReAct: ${intentResult.intent}")
    generateViaReAct(
        text, processedContext, role, imageBase64List,
        quotedImageBase64, sessionId, toolExecutionCallback
    )
}
```

The `shouldUseFastPath` method:

```kotlin
companion object {
    private const val TAG = "ReActCoordinator"
    private const val FAST_PATH_CONFIDENCE_THRESHOLD = 0.8f
    private val FAST_PATH_INTENTS = setOf(
        IntentType.IMAGE_GENERATE,
        IntentType.ROLE_SWITCH,
        IntentType.MODEL_SWITCH,
        IntentType.SYSTEM_COMMAND,
        IntentType.VOICE_INPUT
    )
}

private fun shouldUseFastPath(intentResult: IntentResult): Boolean {
    if (intentResult.intent in FAST_PATH_INTENTS) return true
    if (intentResult.intent == IntentType.CHAT
        && intentResult.confidence > FAST_PATH_CONFIDENCE_THRESHOLD) {
        return true
    }
    return false
}
```

The `generateViaFastPath` method (extracted from original processUserMessage steps 9-12):

```kotlin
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
```

The `generateViaReAct` method:

```kotlin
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

    val config = AgentConfig(
        globalMaxSteps = preferencesStorage.getMaxRecursions(),
        enableFastPath = true
    )

    val agentOutput = reActAgent.run(
        input = agentInput,
        config = config,
        toolExecutionCallback = toolExecutionCallback
    )

    for (tc in agentOutput.toolCalls) {
        if (tc.isSuccess && tc.result != null) {
            val record = com.example.chat.core.memory.model.ToolExecutionRecord(
                toolName = tc.name,
                toolType = determineToolType(tc.name),
                argumentsSummary = summarizeArguments(tc.arguments),
                resultSummary = sanitizeAndTruncateResult(tc.result),
                sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                timestamp = System.currentTimeMillis()
            )
            toolContextManager.recordToolExecution(sessionId, record)
        }
    }

    val botMessageId = UUID.randomUUID().toString()
    return Response.TextResponse(
        text = agentOutput.finalAnswer,
        metadata = ResponseMetadata(
            intent = IntentType.CHAT,
            tokensUsed = agentOutput.totalTokensUsed,
            logMessageId = botMessageId
        ),
        toolCalls = agentOutput.toolCalls.ifEmpty { null }
    )
}
```

- [ ] **Step 2: Verify project compiles**

Run: `./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt
git commit -m "feat(agent): add ReActChatCoordinator with FastPath/ReAct routing"
```

---

## Task 6: DI Wiring — Switch to ReActChatCoordinator

**Files:**
- Modify: `di/AppModule.kt:538-560`

- [ ] **Step 1: Update `provideChatCoordinator` in `AppModule.kt`**

Change lines 538-560 from:

```kotlin
    // ChatCoordinator - 聊天协调器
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
        promptRuntime: PromptRuntime
    ): ChatCoordinator = DefaultChatCoordinator(
        responseGenerator, intentRecognizer, intentLLMRecognizer,
        intentProcessorFactory, roleManager, mcpManager,
        preferencesStorage, slidingWindowMemory, chatLogger,
        messageContextBuilder, locationCache, toolContextManager, promptRuntime
    )
```

To:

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
        reActAgent: com.example.chat.core.agent.ReActAgent
    ): ChatCoordinator = com.example.chat.core.chat.ReActChatCoordinator(
        responseGenerator, intentRecognizer, intentLLMRecognizer,
        intentProcessorFactory, roleManager, mcpManager,
        preferencesStorage, slidingWindowMemory, chatLogger,
        messageContextBuilder, locationCache, toolContextManager, promptRuntime,
        reActAgent
    )
```

Add the import at the top of the file if not auto-resolved:
```kotlin
import com.example.chat.core.agent.ReActAgent
```

- [ ] **Step 2: Verify project compiles**

Run: `./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL — this confirms the entire DI chain resolves

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/di/AppModule.kt
git commit -m "feat(agent): wire ReActChatCoordinator into DI, replacing DefaultChatCoordinator"
```

---

## Task 7: Verify Build End-to-End

- [ ] **Step 1: Full clean build**

Run: `./gradlew clean :app:assembleDebug 2>&1 | tail -10`
Expected: BUILD SUCCESSFUL

- [ ] **Step 2: Verify DefaultChatCoordinator still exists (fallback)**

Run: `ls app/src/main/java/com/example/chat/core/chat/DefaultChatCoordinator.kt`
Expected: File exists — it is NOT deleted, kept as fallback.

- [ ] **Step 3: Verify no references to DefaultChatCoordinator in DI**

Run: `grep -r "DefaultChatCoordinator" app/src/main/java/com/example/chat/di/`
Expected: No matches (only `ReActChatCoordinator` should be referenced in DI)

- [ ] **Step 4: Commit (if any fixes needed)**

Only commit if fixes were needed in previous steps. Otherwise skip.
