package com.example.chat.core.intent

import android.util.Log
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.Sender
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.prompt.PromptVariableResolver
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.localtool.core.LocalToolProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM-based intent recognizer that uses a language model to classify user intent
 *
 * 已迁移到 Prompt Runtime 架构，系统提示从 assets/prompts/intent_recognition.json 加载
 * 支持历史对话上下文，帮助理解代词指代和连续对话意图
 */
@Singleton
class IntentLLMRecognizer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val mcpManager: MCPManager,
    private val promptRuntime: PromptRuntime,
    private val promptVariableResolver: PromptVariableResolver
) {
    companion object {
        private const val TAG = "IntentLLMRecognizer"
        private const val MAX_HISTORY_MESSAGES = 6  // 最近3轮对话（用户+助手各3条）
    }

    private val intentTypes = IntentType.entries.filter { it != IntentType.UNKNOWN }

    /**
     * Build system prompt using PromptRuntime
     * 从 assets/prompts/intent_recognition.json 加载模板并渲染
     *
     * @param historyMessages 历史对话消息（短期记忆）
     */
    private suspend fun buildSystemPrompt(historyMessages: List<Message> = emptyList()): String {
        // 确保 PromptRuntime 已初始化
        promptRuntime.ensureInitialized()

        val toolsInfo = buildToolsInfo()
        val hasTools = toolsInfo.isNotEmpty()

        // 构建意图类型列表（包含工具信息）
        val localToolsInfo = buildLocalToolsInfo()
        val intentTypesList = intentTypes.joinToString("\n") { "- ${it.name}: ${getIntentDescription(it, toolsInfo, localToolsInfo)}" }

        // 使用 PromptVariableResolver 构建上下文（包含历史对话）
        val context = promptVariableResolver.resolveIntentContext(
            inputText = "",
            availableTools = emptyList(),
            historyMessages = historyMessages
        )

        // 添加意图类型和工具信息
        val fullContext = context + mapOf(
            "intentTypesList" to intentTypesList,
            "toolsInfo" to toolsInfo,
            "hasTools" to hasTools
        )

        val result = promptRuntime.render(PromptRuntime.INTENT_RECOGNITION, fullContext)

        return if (result.success) {
            result.result
        } else {
            Log.w(TAG, "Failed to render intent template: ${result.errors}")
            // 降级：返回简化版本
            buildFallbackSystemPrompt(intentTypesList, toolsInfo, historyMessages)
        }
    }

    /**
     * 降级方案：当模板加载失败时使用
     */
    private fun buildFallbackSystemPrompt(
        intentTypesList: String,
        toolsInfo: String,
        historyMessages: List<Message> = emptyList()
    ): String {
        return buildString {
            appendLine("你是一个意图识别助手。用户会输入一段文字，你需要判断用户的意图。")
            appendLine()
            appendLine("可选的意图类型：")
            appendLine(intentTypesList)
            if (toolsInfo.isNotEmpty()) {
                appendLine()
                appendLine("可用工具名称：")
                appendLine(toolsInfo)
            }
            if (historyMessages.isNotEmpty()) {
                appendLine()
                appendLine("【历史对话】")
                historyMessages.forEach { msg ->
                    val role = when (msg.sender) {
                        Sender.USER -> "用户"
                        Sender.BOT -> "助手"
                        Sender.TYPING -> "助手"
                    }
                    appendLine("$role: ${msg.content}")
                }
            }
            appendLine()
            appendLine("请以JSON格式返回结果：{\"intent\": \"意图类型\", \"confidence\": 0.0-1.0, \"reasoning\": \"理由\"}")
        }
    }

    /**
     * Build available tools list from MCP servers (name only for intent recognition)
     * 包含工具描述，帮助 LLM 区分 MCP 工具和本地工具的用途
     */
    private fun buildToolsInfo(): String {
        val servers = mcpManager.servers.value
        if (servers.isEmpty()) return ""

        val toolsInfo = StringBuilder()
        servers.filter { it.enabled && it.tools.isNotEmpty() }.forEach { server ->
            toolsInfo.appendLine("【${server.name}】")
            server.tools.forEach { tool ->
                // 包含工具名称和描述，帮助 LLM 理解工具用途
                val description = tool.description?.take(100) ?: "无描述"
                toolsInfo.appendLine("  - ${tool.name}: $description")
            }
            toolsInfo.appendLine()
        }
        return toolsInfo.toString().trim()
    }

    /**
     * Recognize intent using LLM
     *
     * @param input 用户输入
     * @param historyMessages 历史对话消息（短期记忆），用于理解上下文
     */
    suspend fun recognize(
        input: UserInput,
        historyMessages: List<Message> = emptyList()
    ): IntentResult = withContext(Dispatchers.Default) {
        val startTime = System.currentTimeMillis()
        val text = input.text ?: return@withContext createDefaultResult(input, startTime)

        try {
            val config = getIntentModelConfig() ?: return@withContext createDefaultResult(input, startTime)

            val connector = LLMProviderFactory.create(config.provider, com.example.chat.core.role.ModelConfig(
                modelId = config.modelId,
                provider = config.provider,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey ?: ""
            ))

            // 取最近的历史消息（限制数量）
            val recentHistory = historyMessages.takeLast(MAX_HISTORY_MESSAGES)

            val messages = listOf(
                APIMessage(role = "system", content = buildSystemPrompt(recentHistory)),
                APIMessage(role = "user", content = "用户输入：$text")
            )

            val request = ChatCompletionRequest(
                model = config.modelId,
                messages = messages,
                stream = false,
                temperature = 0.1f, // Low temperature for classification
                maxTokens = 200,
                apiKey = config.apiKey ?: "",
                url = config.baseUrl
            )

            val response = connector.complete(request)

            response.getOrNull()?.choices?.firstOrNull()?.message?.content?.let { content ->
                parseLLMResponse(content, text, startTime)
            } ?: createDefaultResult(input, startTime)
        } catch (e: Exception) {
            Log.e(TAG, "Intent recognition failed", e)
            createDefaultResult(input, startTime)
        }
    }

    private fun parseLLMResponse(content: String, originalText: String, startTime: Long): IntentResult {
        return try {
            // Try to parse JSON from the response
            val jsonStr = extractJson(content)
            val json = Json.decodeFromString<IntentClassification>(jsonStr)

            val intent = try {
                IntentType.valueOf(json.intent.uppercase())
            } catch (e: Exception) {
                IntentType.CHAT
            }

            val confidence = json.confidence.coerceIn(0f, 1f)

            IntentResult(
                intent = intent,
                entities = emptyList(),
                sentiment = Sentiment.NEUTRAL,
                confidence = confidence,
                rawEntities = mapOf(
                    "reasoning" to (json.reasoning ?: ""),
                    "image_prompt" to originalText
                ),
                originalText = originalText,
                processingTimeMs = System.currentTimeMillis() - startTime
            )
        } catch (e: Exception) {
            IntentResult(
                intent = IntentType.CHAT,
                entities = emptyList(),
                sentiment = Sentiment.NEUTRAL,
                confidence = 0.5f,
                rawEntities = mapOf("parse_error" to content),
                originalText = originalText,
                processingTimeMs = System.currentTimeMillis() - startTime
            )
        }
    }

    private fun extractJson(content: String): String {
        // Try to find JSON in the content
        val startIdx = content.indexOf('{')
        val endIdx = content.lastIndexOf('}')
        return if (startIdx in 0..<endIdx) {
            content.substring(startIdx, endIdx + 1)
        } else {
            content
        }
    }

    private fun getIntentModelConfig(): IntentModelConfig? {
        val config = secureStorage.getIntentModelConfig() ?: return null
        return IntentModelConfig(
            provider = config.provider,
            apiKey = config.apiKey,
            baseUrl = config.baseUrl,
            modelId = config.modelId
        )
    }

    private fun createDefaultResult(input: UserInput, startTime: Long): IntentResult {
        return IntentResult(
            intent = IntentType.CHAT,
            entities = emptyList(),
            sentiment = Sentiment.NEUTRAL,
            confidence = 0.5f,
            rawEntities = emptyMap(),
            originalText = input.text ?: "",
            processingTimeMs = System.currentTimeMillis() - startTime
        )
    }

    private fun getIntentDescription(intent: IntentType, mcpToolsInfo: String = "", localToolsInfo: String = ""): String {
        return when (intent) {
            IntentType.CHAT -> "一般对话、问答、翻译、计算等文字处理，不调用外部工具。特别注意：发送表情包（如\"委屈伤心到哭的表情\"）或回复表情包都归类为CHAT"

            IntentType.IMAGE_GENERATE -> "请求生成图片或想要看图片。触发场景包括：1) 明确请求生成图片（如\"生成一张图片\"、\"画一张图\"、\"帮我画\"）；2) 想看对方的样子/状态/穿搭/环境等（如\"看看你\"、\"你长什么样\"、\"你在干嘛\"、\"给我看看你的新衣服\"）；3) 情感表达需要配图（如\"想你了，给我看看你\"）；4) 请求生成任何类型的图片（人物、风景、物品、动物、抽象图等）；5) 分享或展示相关请求（如\"给你看我的XX\"）。注意：发送或回复表情包不是IMAGE_GENERATE，表情包归类为CHAT"

            IntentType.VOICE_INPUT -> "语音相关输入"

            IntentType.SYSTEM_COMMAND -> "系统命令或设置请求"

            IntentType.MCP_INVOKE -> buildString {
                append("以下是MCP工具列表：")
                if (mcpToolsInfo.isNotEmpty()) {
                    appendLine()
                    appendLine("当前可用的 MCP 工具：")
                    append(mcpToolsInfo)
                }
            }

            IntentType.ROLE_SWITCH -> "切换角色"

            IntentType.MODEL_SWITCH -> "切换模型"

            IntentType.LOCAL_TOOL_CALL -> buildString {
                append("以下是本地工具列表：")
                if (localToolsInfo.isNotEmpty()) {
                    appendLine()
                    appendLine("当前可用的本地工具：")
                    append(localToolsInfo)
                }
            }

            IntentType.UNKNOWN -> "未知"
        }
    }

    /**
     * 构建本地工具信息（名称+描述）
     */
    private fun buildLocalToolsInfo(): String {
        val tools = LocalToolProvider.getLocalTools()
        if (tools.isEmpty()) return ""

        return buildString {
            tools.forEach { tool ->
                val name = tool.function.name
                val desc = tool.function.description?.take(100) ?: "无描述"
                appendLine("  - $name: $desc")
            }
        }.trim()
    }

    @Serializable
    data class IntentClassification(
        val intent: String,
        val confidence: Float,
        val reasoning: String?
    )

    data class IntentModelConfig(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )
}
