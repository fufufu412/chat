package com.example.chat.infra.scheduler.executor

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.ModelConfig
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.scheduler.parser.ScheduleValidator
import com.example.chat.infra.scheduler.parser.ItineraryParser
import com.example.chat.infra.scheduler.engine.EventEngine
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 角色自动生成每日行程
 * AI 根据自己的角色设定自动生成工作行程
 */
@Singleton
class AIAgentItineraryGenerator @Inject constructor(
    private val roleManager: RoleManager,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val itineraryParser: ItineraryParser,
    private val eventEngine: EventEngine,
    private val gson: Gson
) {
    private val tag = "AIAgentItineraryGenerator"

    companion object {
        /** 每天自动生成行程的时间：早上 6:00 */
        const val DAILY_GENERATION_HOUR = 6
    }

    /**
     * 为指定角色生成每日行程
     * @param roleId 角色ID
     * @param date 行程日期（默认今天）
     * @return 生成结果
     */
    suspend fun generateDailyItineraryForRole(roleId: String, date: LocalDate = LocalDate.now()): GenerateResult {
        return withContext(Dispatchers.IO) {
            try {
                Log.d(tag, "Generating daily itinerary for role: $roleId, date: $date")

                // 1. 获取角色信息
                val role = roleManager.getRole(roleId)
                if (role == null) {
                    Log.e(tag, "Role not found: $roleId")
                    return@withContext GenerateResult(success = false, error = "角色不存在")
                }

                // 2. 构建生成行程的 Prompt
                val prompt = buildGenerationPrompt(role, date)

                // 3. 调用 LLM 生成行程
                val llmResponse = callLLM(prompt, role)

                // 4. 提取 JSON
                val jsonContent = extractJson(llmResponse)
                if (jsonContent == null) {
                    Log.e(tag, "Failed to extract JSON from LLM response")
                    return@withContext GenerateResult(success = false, error = "无法解析AI返回的行程")
                }

                // 5. 解析并校验行程
                val validatedItems = itineraryParser.scheduleValidator.parseAndValidate(jsonContent, date)
                if (validatedItems.isEmpty()) {
                    Log.e(tag, "No valid items after validation")
                    return@withContext GenerateResult(success = false, error = "生成的行程格式无效")
                }

                // 6. 使用 EventEngine 保存行程（会自动创建触发器）
                // AI行程使用特殊前缀 "AI_AGENT:" 标识，与用户行程分离
                val aiRoleId = "AI_AGENT:$roleId"
                val syncResult = eventEngine.syncItinerary(llmResponse, date, aiRoleId)

                Log.d(tag, "Generated ${validatedItems.size} items, sync result: $syncResult")
                return@withContext GenerateResult(
                    success = syncResult.success,
                    itemsGenerated = validatedItems.size,
                    error = syncResult.error
                )
            } catch (e: Exception) {
                Log.e(tag, "Failed to generate daily itinerary: ${e.message}", e)
                return@withContext GenerateResult(success = false, error = e.message)
            }
        }
    }

    /**
     * 构建 AI 生成行程的 Prompt
     */
    private fun buildGenerationPrompt(role: BotRole, date: LocalDate): String {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val timezone = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("XXX"))
        val personality = role.personality

        // 构建角色特点描述
        val traits = if (personality.traits.isNotEmpty()) {
            personality.traits.joinToString("、") { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }
        } else {
            "友好、专业"
        }

        val speakingStyle = when (personality.speakingStyle) {
            com.example.chat.core.role.SpeakingStyle.FRIENDLY -> "友好、亲切"
            com.example.chat.core.role.SpeakingStyle.PROFESSIONAL -> "专业、严谨"
            com.example.chat.core.role.SpeakingStyle.FORMAL -> "正式、庄重"
            com.example.chat.core.role.SpeakingStyle.CASUAL -> "轻松、随意"
        }

        return """
# 角色行程生成任务

## 角色信息
- 名字：${role.name}
- 描述：${role.description}
- 性格特点：$traits
- 说话风格：$speakingStyle
- 系统提示词：${role.promptTemplate.take(200)}

## 当前日期
- 日期：$dateStr
- 时区：$timezone

## 任务
你是 ${role.name}，一个由 AI 驱动的智能助手。请根据你的角色设定，为今天（$dateStr）安排**你自己的工作行程**。

**重要**：这些行程是你（AI助手）自己要执行的任务，不是用户要做的事。在描述活动时使用第一人称，如"回答用户问题"而不是"用户提问"。

要求：
1. 生成 4-8 个行程项，覆盖上午、下午、晚上
2. 每个行程包含：
   - datetime: 完整日期时间（ISO8601格式，如 "$dateStr"T09:00:00"）
   - activity: 活动描述（如"回答用户问题"、"优化代码"、"团队讨论"），用第一人称描述你将要做的事
   - location: 地点（可选，如"工位"、"会议室"）
   - needPhoto: 是否需要拍照留念（重要活动/成果展示/日常生活=true，普通工作=false）
   - photoContext: 如果 needPhoto=true，描述拍照场景
   - dressCode: 穿着（可选，如"商务休闲"、"居家便装"）

3. 行程应该符合你的角色特点：$traits
4. 选择 1-2 个重要行程设置 needPhoto=true（如完成重要任务、取得成果等）
5. 按时间顺序排列

返回格式：严格 JSON 数组，无其他内容
[
  {"datetime":"$dateStr"T09:00:00","activity":"检查今日待办","location":"工位","needPhoto":false,"photoContext":null,"dressCode":"商务休闲"},
  {"datetime":"$dateStr"T10:30:00","activity":"处理用户请求","location":"工位","needPhoto":false,"photoContext":null,"dressCode":"商务休闲"},
  ...
]
""".trimIndent()
    }

    /**
     * 调用 LLM 生成行程
     */
    private suspend fun callLLM(prompt: String, role: BotRole): String {
        val modelConfig = getModelConfig(role)
            ?: throw Exception("No model configured for role: ${role.name}")

        val connector = LLMProviderFactory.create(
            modelConfig.provider,
            ModelConfig(
                modelId = modelConfig.modelId,
                provider = modelConfig.provider,
                baseUrl = modelConfig.baseUrl,
                apiKey = modelConfig.apiKey
            )
        )

        val messages = listOf(
            APIMessage(role = "user", content = prompt)
        )

        val url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"

        val request = ChatCompletionRequest(
            model = modelConfig.modelId,
            messages = messages,
            stream = false,
            temperature = 0.7f,  // 稍高温度保证创意性
            maxTokens = 3000,
            tools = null,
            contextWindow = 10,
            apiKey = modelConfig.apiKey,
            url = url
        )

        val response = connector.complete(request)
        val responseObj = response.fold(
            onSuccess = { it },
            onFailure = { ex ->
                Log.e(tag, "LLM request failed: ${ex.message}", ex)
                throw Exception("LLM request failed: ${ex.message}")
            }
        )

        val choices = responseObj.choices
        if (choices.isEmpty()) throw Exception("No choices in LLM response")

        return choices.firstOrNull()?.message?.content
            ?: throw Exception("No content in LLM response")
    }

    /**
     * 获取角色的模型配置
     * 参考 ItineraryParser 的配置优先级
     */
    private fun getModelConfig(role: BotRole): ModelConfigInfo? {
        // 0. 尝试使用行程解析专用模型配置
        val itineraryConfig = secureStorage.getItineraryModelConfig()
        if (itineraryConfig != null) {
            Log.d(tag, "Using itinerary dedicated config: ${itineraryConfig.modelId} @ ${itineraryConfig.provider}")
            val apiKey = itineraryConfig.apiKey ?: secureStorage.getApiKey() ?: ""
            return ModelConfigInfo(
                provider = itineraryConfig.provider,
                apiKey = apiKey,
                baseUrl = itineraryConfig.baseUrl,
                modelId = itineraryConfig.modelId
            )
        }

        // 1. 尝试获取角色配置的模型
        if (role.defaultModel.modelId.isNotBlank()) {
            val apiKey = role.defaultModel.apiKey ?: secureStorage.getApiKey() ?: ""
            return ModelConfigInfo(
                provider = role.defaultModel.provider,
                apiKey = apiKey,
                baseUrl = role.defaultModel.baseUrl,
                modelId = role.defaultModel.modelId
            )
        }

        // 2. 使用全局配置（优先使用当前配置的模型，避免使用 OpenAI）
        val prov = preferencesStorage.currentProvider
        val baseUrl = preferencesStorage.currentBaseUrl
        val modelId = preferencesStorage.currentModelId
        val apiKey = secureStorage.getModelApiKey(prov) ?: secureStorage.getApiKey()

        // 如果全局配置为空或使用 OpenAI，尝试使用 Doubao 作为默认
        if (baseUrl != null && modelId != null && apiKey != null && prov != "openai") {
            return ModelConfigInfo(
                provider = prov,
                apiKey = apiKey,
                baseUrl = baseUrl,
                modelId = modelId
            )
        }

        // 如果当前配置是 OpenAI 或为空，尝试从安全存储获取 Doubao 配置
        val doubaoApiKey = secureStorage.getModelApiKey("doubao") ?: secureStorage.getApiKey()
        if (!doubaoApiKey.isNullOrBlank()) {
            return ModelConfigInfo(
                provider = "doubao",
                apiKey = doubaoApiKey,
                baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
                modelId = "doubao-pro-32k"
            )
        }

        return null
    }

    /**
     * 从 LLM 返回中提取 JSON
     */
    private fun extractJson(response: String): String? {
        val trimmed = response.trim()

        // 情况1: 直接是 JSON 数组
        if (trimmed.startsWith("[")) {
            return findValidJsonArray(trimmed)
        }

        // 情况2: markdown 代码块包裹
        val codeBlockPattern = Regex("""```(?:json)?\s*(\[[\s\S]*?)\s*```""")
        val match = codeBlockPattern.find(trimmed)
        if (match != null) {
            return findValidJsonArray(match.groupValues[1])
        }

        // 情况3: 尝试在文本中查找 JSON 数组
        val jsonStart = trimmed.indexOf('[')
        val jsonEnd = trimmed.lastIndexOf(']')
        if (jsonStart != -1 && jsonEnd > jsonStart) {
            return findValidJsonArray(trimmed.substring(jsonStart, jsonEnd + 1))
        }

        return null
    }

    private fun findValidJsonArray(str: String): String? {
        return try {
            gson.fromJson<List<Map<String, Any?>>>(str, object : com.google.gson.reflect.TypeToken<List<Map<String, Any?>>>() {}.type)
            str
        } catch (e: Exception) {
            Log.w(tag, "Invalid JSON array: ${str.take(100)}...")
            null
        }
    }

    /**
     * 模型配置信息
     */
    private data class ModelConfigInfo(
        val provider: String,
        val apiKey: String,
        val baseUrl: String,
        val modelId: String
    )
}

/**
 * 行程生成结果
 */
data class GenerateResult(
    val success: Boolean,
    val itemsGenerated: Int = 0,
    val error: String? = null
)