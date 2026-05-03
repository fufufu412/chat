package com.example.chat.core.intent

import com.example.chat.core.memory.Sender
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM-based intent recognizer that uses a language model to classify user intent
 */
@Singleton
class IntentLLMRecognizer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val mcpManager: MCPManager
) {
    private val intentTypes = IntentType.entries.filter { it != IntentType.UNKNOWN }

    /**
     * Build system prompt with available MCP tools information
     */
    private fun buildSystemPrompt(): String {
        val toolsInfo = buildToolsInfo()
        return """
你是一个意图识别助手。用户会输入一段文字，你需要判断用户的意图。

可选的意图类型：
${intentTypes.joinToString("\n") { "- ${it.name}: ${getIntentDescription(it)}" }}
${if (toolsInfo.isNotEmpty()) "\n\n可用工具名称：\n$toolsInfo" else ""}

重要说明：
- "你好"只有在作为独立问候语使用时才识别为GREETING，例如用户只发送"你好"、"你好啊"、"你好呀"
- 如果"你好"是嵌入在其他句子中（如"今天晚上有你好受的"、"你别得意"、"你不好"、"你好无聊"），应识别为CHAT
- "晚上好"、"早上好"等时间问候语只有单独使用时才是GREETING
- 发送或回复表情包（如"委屈伤心到哭的表情"、各种表情包名称）都是CHAT，不要识别为IMAGE_GENERATE
- 只有明确请求"生成一张图片"、"画一张图"，用户想看你的穿搭或是现在在干嘛时才是IMAGE_GENERATE
- 表情包是预设好的图片，不是AI生成的
- "打开微信"、"打开设置"、"打开QQ"等打开应用类请求，识别为DEVICE_CONTROL，不是MCP_INVOKE
- DEVICE_CONTROL是操作本机的意图，会使用Android本地工具（如launchApp）来执行

请以JSON格式返回结果，格式如下：
{
    "intent": "意图类型",
    "confidence": 0.0-1.0之间的置信度,
    "reasoning": "简短的理由说明为什么选择这个意图"
}

只返回JSON，不要有其他内容。
        """.trimIndent()
    }

    /**
     * Build available tools list from MCP servers (name only for intent recognition)
     */
    private fun buildToolsInfo(): String {
        val servers = mcpManager.servers.value
        if (servers.isEmpty()) return ""

        val toolsInfo = StringBuilder()
        servers.filter { it.enabled && it.tools.isNotEmpty() }.forEach { server ->
            toolsInfo.appendLine("【${server.name}】")
            server.tools.forEach { tool ->
                toolsInfo.appendLine("  - ${tool.name}")
            }
            toolsInfo.appendLine()
        }
        return toolsInfo.toString().trim()
    }

    /**
     * Recognize intent using LLM
     */
    suspend fun recognize(input: UserInput): IntentResult = withContext(Dispatchers.Default) {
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

            val messages = listOf(
                APIMessage(role = "system", content = buildSystemPrompt()),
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

    private fun getIntentDescription(intent: IntentType): String {
        return when (intent) {
            IntentType.CHAT -> "一般对话、问答、翻译、计算等文字处理，不调用外部工具。特别注意：发送表情包（如“委屈伤心到哭的表情”）或回复表情包都归类为CHAT"
            IntentType.IMAGE_GENERATE -> "请求生成图片或想要看图片。触发场景包括：1) 明确请求生成图片（如「生成一张图片」、「画一张图」、「帮我画」）；2) 想看对方的样子/状态/穿搭/环境等（如「看看你」、「你长什么样」、「你在干嘛」、「给我看看你的新衣服」）；3) 情感表达需要配图（如「想你了，给我看看你」）；4) 请求生成任何类型的图片（人物、风景、物品、动物、抽象图等）；5) 分享或展示相关请求（如「给你看我的XX」）。注意：发送或回复表情包不是IMAGE_GENERATE，表情包归类为CHAT"
            IntentType.VOICE_INPUT -> "语音相关输入"
            IntentType.SYSTEM_COMMAND -> "系统命令或设置请求"
            IntentType.MCP_INVOKE -> "调用MCP工具，如搜索、查天气、路径规划，打开网页等，具体参考提供给你的tool列表"
            IntentType.ROLE_SWITCH -> "切换角色"
            IntentType.MODEL_SWITCH -> "切换模型"
            IntentType.DEVICE_CONTROL -> "操作本机，如打开应用（\"打开微信\"、\"打开设置\"）、打开应用设置、查看已安装应用等"
            IntentType.UNKNOWN -> "未知"
        }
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
