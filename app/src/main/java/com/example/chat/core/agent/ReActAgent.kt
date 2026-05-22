package com.example.chat.core.agent

import android.content.Context
import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.response.ToolExecutionHandler
import com.example.chat.core.role.BotRole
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

                    // 对 ReAct 结果进行归纳润色：注入角色行为方式和对话风格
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
     * 对 ReAct 的 rawAnswer 进行归纳润色
     *
     * 注入角色行为方式和对话风格，将 ReAct 的 finalAnswer 转化为符合角色设定的自然回复。
     * 如果润色失败，降级返回原始结果。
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
                Log.w(TAG, "Summarize LLM call failed, using raw answer")
                rawAnswer
            } else {
                val result = llmResult.content.trim()
                if (result.isEmpty()) {
                    Log.w(TAG, "Summarize result is empty, using raw answer")
                    rawAnswer
                } else {
                    result
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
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
