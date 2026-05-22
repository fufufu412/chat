package com.example.chat.core.agent.react

import android.content.Context
import com.example.chat.core.agent.BaseAgent
import com.example.chat.core.agent.executor.AgentRegistry
import com.example.chat.core.agent.executor.ToolExecutorAgent
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.ModelConfig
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

/**
 * ReAct 推理Agent
 *
 * 实现 Thought-Action-Observation 循环，通过 AgentRegistry 派发工具调用给子Agent。
 * 与 ToolExecutorAgent 不同，ReActAgent 具有独立的推理循环能力。
 */
@Singleton
class ReActAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val agentRegistry: AgentRegistry,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val promptBuilder: ReActPromptBuilder,
    private val gson: Gson
) : BaseAgent() {

    override val id: String = "react_agent"
    override val name: String = "ReAct推理Agent"
    override val description: String = "具有独立推理循环的Agent，通过Thought-Action-Observation模式完成复杂任务"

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

        // 从 AgentRegistry 获取所有 Agent 的工具定义
        val agents = agentRegistry.getAllAgents()
        val tools = agents.flatMap { it.getToolDefinitions() }

        val maxSteps = config.globalMaxSteps

        for (stepIndex in 1..maxSteps) {
            val stepStart = System.currentTimeMillis()
            logD("=== ReAct Step $stepIndex/$maxSteps ===")

            val systemPrompt = promptBuilder.buildSystemPrompt(
                role = input.role,
                agents = agents,
                maxSteps = maxSteps,
                locationInfo = input.locationInfo
            )
            val userPrompt = promptBuilder.buildUserPrompt(
                userMessage = input.userMessage,
                conversationHistory = input.conversationContext,
                scratchpad = scratchpad,
                stepIndex = stepIndex
            )

            val llmResult = callLLM(systemPrompt, userPrompt)
            if (llmResult == null) {
                logE("LLM 调用失败")
                return@withContext AgentOutput(
                    finalAnswer = "抱歉，处理时遇到问题",
                    steps = steps,
                    totalTokensUsed = totalTokens
                )
            }
            totalTokens += llmResult.tokensUsed

            val parsed = parseReActOutput(llmResult.content)
            val thought = parsed.thought
            logD("Thought: $thought")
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

                    val summarizedAnswer = summarizeResult(
                        rawAnswer = action.answer,
                        role = input.role,
                        locationInfo = input.locationInfo
                    )

                    val output = AgentOutput(
                        finalAnswer = summarizedAnswer,
                        toolCalls = allToolCalls,
                        steps = steps,
                        totalTokensUsed = totalTokens
                    )
                    agentCallback?.onFinish(output)
                    return@withContext output
                }

                is AgentAction.Delegate -> {
                    val timeoutMs = agentRegistry.getAgent(action.agent)
                        ?.getTimeoutMs(action.tool)
                        ?: ToolExecutorAgent.DEFAULT_TIMEOUT_MS
                    val observation = withTimeoutOrNull(timeoutMs) {
                        executeDelegate(action, allToolCalls, toolExecutionCallback)
                    } ?: "错误: 工具执行超时"

                    logD("Observation: ${observation.take(200)}")
                    agentCallback?.onObservation(stepIndex, observation)

                    val step = ReActStep(stepIndex, thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
            }
        }

        logW("超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        val summarizedAnswer = summarizeResult(
            rawAnswer = lastThought,
            role = input.role,
            locationInfo = input.locationInfo
        )
        AgentOutput(
            finalAnswer = summarizedAnswer,
            toolCalls = allToolCalls,
            steps = steps,
            totalTokensUsed = totalTokens
        )
    }

    /**
     * 执行 delegate 动作：通过 AgentRegistry 派发给子Agent
     */
    private suspend fun executeDelegate(
        action: AgentAction.Delegate,
        allToolCalls: MutableList<ResponseToolCall>,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): String {
        val agent = agentRegistry.getAgent(action.agent)
        if (agent == null) {
            val availableAgents = agentRegistry.getAllAgents().map { "${it.id}(${it.name})" }
            return "错误: 未找到Agent '${action.agent}'，可用Agent: $availableAgents"
        }

        // 通知 UI 工具开始执行
        toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args))

        return try {
            val executeResult = agent.execute(action.tool, action.args)
            val result = executeResult.text

            // 记录到 allToolCalls
            val toolCall = ResponseToolCall(
                id = UUID.randomUUID().toString(),
                name = action.tool,
                arguments = gson.toJson(action.args),
                result = result,
                isSuccess = !result.startsWith("错误:")
            )
            allToolCalls.add(toolCall)

            val isError = result.startsWith("错误:")
            toolExecutionCallback?.onToolResult(
                action.tool, result, isError,
                executeResult.serverId, executeResult.invokeResult
            )

            result
        } catch (e: Exception) {
            val errorText = "错误: 执行失败 - ${e.message}"
            val toolCall = ResponseToolCall(
                id = UUID.randomUUID().toString(),
                name = action.tool,
                arguments = gson.toJson(action.args),
                result = errorText,
                isSuccess = false
            )
            allToolCalls.add(toolCall)
            toolExecutionCallback?.onToolResult(action.tool, errorText, true)
            errorText
        }
    }

    /**
     * 对 ReAct 的 rawAnswer 进行归纳润色
     */
    private suspend fun summarizeResult(
        rawAnswer: String,
        role: BotRole,
        locationInfo: com.example.chat.core.response.LocationInfo? = null
    ): String {
        return try {
            val summarizePrompt = promptBuilder.buildSummarizePrompt(
                role = role,
                reactResult = rawAnswer,
                locationInfo = locationInfo
            )
            val llmResult = callLLM(summarizePrompt, "请根据以上信息，以你的角色风格回复用户。")
            if (llmResult == null) {
                logW("Summarize LLM call failed, using raw answer")
                rawAnswer
            } else {
                val result = llmResult.content.trim()
                if (result.isEmpty()) {
                    logW("Summarize result is empty, using raw answer")
                    rawAnswer
                } else {
                    result
                }
            }
        } catch (e: Exception) {
            logW("Summarize failed, using raw answer: ${e.message}")
            rawAnswer
        }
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
                logE("No API key configured")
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
            logE("LLM 调用失败: ${e.message}", e)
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
                    "delegate" -> {
                        val agent = actionObj.get("agent")?.asString ?: ""
                        val tool = actionObj.get("tool")?.asString ?: ""
                        val args = if (actionObj.has("args")) {
                            @Suppress("UNCHECKED_CAST")
                            gson.fromJson(actionObj.get("args"), Map::class.java) as? Map<String, Any?>
                                ?: emptyMap()
                        } else emptyMap()
                        AgentAction.Delegate(agent, tool, args)
                    }
                    "finish" -> {
                        val answer = actionObj.get("answer")?.asString
                            ?: actionObj.get("args")?.asJsonObject?.get("answer")?.asString
                            ?: thought
                        AgentAction.Finish(answer)
                    }
                    else -> null
                }
            } else null

            ParsedReActOutput(thought, action)
        } catch (e: Exception) {
            logW("JSON 解析失败: ${e.message}")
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
