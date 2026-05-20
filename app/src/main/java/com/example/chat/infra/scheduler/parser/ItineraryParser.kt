package com.example.chat.infra.scheduler.parser

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.scheduler.model.ScheduleItem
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
 * 行程解析器
 * 调用 LLM 将用户输入的行程解析为结构化的 ScheduleItem 列表
 */
@Singleton
class ItineraryParser @Inject constructor(
    private val secureStorage: SecureStorage,
    internal val scheduleValidator: ScheduleValidator,
    private val roleManager: RoleManager,
    private val preferencesStorage: PreferencesStorage,
    private val gson: Gson
) {
    private val tag = "ItineraryParser"

    /**
     * 解析行程文本
     * @param rawText 用户输入的行程描述（自然语言/表单数据/ICS等）
     * @param date 行程日期
     * @param roleId AI角色ID（可选，为空则使用全局配置）
     * @return 解析并校验后的 ScheduleItem 列表
     */
    suspend fun parse(rawText: String, date: LocalDate, roleId: String? = null): List<ScheduleItem> = withContext(Dispatchers.IO) {
        Log.d(tag, "Parsing itinerary for date: $date, text length: ${rawText.length}, roleId: $roleId")

        // 1. 构建解析Prompt
        val prompt = buildParsePrompt(rawText, date)

        // 2. 调用 LLM 解析（使用角色绑定的模型配置）
        val llmResponse = try {
            callLLM(prompt, roleId)
        } catch (e: Exception) {
            Log.e(tag, "LLM call failed: ${e.message}", e)
            return@withContext emptyList()
        }

        // 3. 提取并校验 JSON
        val jsonContent = extractJson(llmResponse)
        if (jsonContent == null) {
            Log.e(tag, "Failed to extract JSON from LLM response")
            return@withContext emptyList()
        }

        // 4. 校验层处理
        val validatedItems = scheduleValidator.parseAndValidate(jsonContent, date)

        Log.d(tag, "Parsed ${validatedItems.size} valid schedule items")
        return@withContext validatedItems
    }

    /**
     * 构建解析Prompt
     */
    private fun buildParsePrompt(rawText: String, date: LocalDate): String {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val timezone = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("XXX")) // +08:00

        return """
# 日程解析任务

今天日期是：$dateStr
用户时区：$timezone

请将以下行程解析为JSON数组。每个行程项包含：
- datetime: 完整日期时间（ISO8601格式，如 "2026-04-24T14:00:00"）
  **重要**：必须包含完整日期和时间，不要只写时间！
- activity: 活动描述（如"开会"、"拜访客户"）
- location: 地点（可选，如果行程中有提到）
- needPhoto: 是否需要拍照（根据活动重要性判断，拜访客户/重要会议/特殊场合=true，普通事项=false）
- photoContext: 如果needPhoto=true，描述拍照时的场景（如"在会议室与客户合影"）
- dressCode: 穿着打扮（可选，根据活动判断，如"商务正装"、"休闲装"）

判断标准：
- needPhoto=true：拜访客户、面试、重要会议、演讲、签约、拍照留念等
- needPhoto=false：普通工作、例行会议、内部沟通等

用户行程输入：
---
$rawText
---

要求：
1. 输出必须严格JSON数组格式，无其他内容
2. 所有datetime必须是完整的时间（不是纯时间）
3. 如果用户只提供时间（如"下午2点"），默认日期为上述今天日期
4. 按时间顺序排列

返回示例：
[
  {"datetime":"$dateStr"T09:00:00","activity":"公司晨会","location":"公司会议室","needPhoto":false,"photoContext":null,"dressCode":"商务休闲"},
  {"datetime":"$dateStr"T14:30:00","activity":"拜访客户张总","location":"客户办公室","needPhoto":true,"photoContext":"在客户办公室与张总会面","dressCode":"商务正装"}
]
""".trimIndent()
    }

    /**
     * 调用 LLM 获取解析结果
     * @param prompt 提示词
     * @param roleId AI角色ID（可选），为空则使用全局配置
     */
    private suspend fun callLLM(prompt: String, roleId: String?): String {
        // 获取模型配置：优先使用角色配置，否则使用全局配置
        val modelConfig = getModelConfig(roleId)
            ?: throw Exception("No model configured")

        // 使用 LLMProviderFactory 创建对应 Provider 的 Connector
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
            temperature = 0.3f,  // 低温度保证JSON格式稳定
            maxTokens = 2000,
            tools = null,
            contextWindow = 10,
            apiKey = modelConfig.apiKey,
            url = url
        )

        val response = connector.complete(request)

        // 解析响应
        val responseObj = response.fold(
            onSuccess = { it },
            onFailure = { ex ->
                Log.e(tag, "LLM request failed: ${ex.message}", ex)
                throw Exception("LLM request failed: ${ex.message}")
            }
        )
        val choices = responseObj.choices
        if (choices.isEmpty()) throw Exception("No choices in response")

        // 获取 content
        val content = choices.firstOrNull()?.message?.content
            ?: throw Exception("No content in response")

        return content
    }

    /**
     * 获取模型配置：优先行程解析专用配置，其次角色配置，最后全局配置
     */
    private fun getModelConfig(roleId: String?): ModelConfigStorage? {
        // 0. 尝试使用行程解析专用模型配置
        val itineraryConfig = secureStorage.getItineraryModelConfig()
        if (itineraryConfig != null) {
            Log.d(tag, "Using itinerary dedicated config: ${itineraryConfig.modelId} @ ${itineraryConfig.provider}")
            val apiKey: String = itineraryConfig.apiKey ?: secureStorage.getApiKey() ?: ""
            return ModelConfigStorage(
                provider = itineraryConfig.provider,
                apiKey = apiKey,
                baseUrl = itineraryConfig.baseUrl,
                modelId = itineraryConfig.modelId
            )
        }

        // 1. 尝试获取角色配置
        if (roleId != null) {
            val role = roleManager.getRole(roleId)
            if (role != null) {
                Log.d(tag, "Using role config: ${role.name} / ${role.defaultModel.modelId}")
                val apiKey: String = role.defaultModel.apiKey ?: secureStorage.getApiKey() ?: ""
                return ModelConfigStorage(
                    provider = role.defaultModel.provider,
                    apiKey = apiKey,
                    baseUrl = role.defaultModel.baseUrl,
                    modelId = role.defaultModel.modelId
                )
            }
        }

        // 2. 使用全局配置（当前选中的模型）
        val prov: String = preferencesStorage.currentProvider
        val baseUrl: String? = preferencesStorage.currentBaseUrl
        val modelId: String? = preferencesStorage.currentModelId
        val apiKey: String? = secureStorage.getModelApiKey(prov) ?: secureStorage.getApiKey()

        if (baseUrl != null && modelId != null && apiKey != null) {
            Log.d(tag, "Using global config: $modelId @ $prov")
            return ModelConfigStorage(
                provider = prov,
                apiKey = apiKey,
                baseUrl = baseUrl,
                modelId = modelId
            )
        }

        return null
    }

    /**
     * 模型配置存储
     */
    private data class ModelConfigStorage(
        val provider: String,
        val apiKey: String,
        val baseUrl: String,
        val modelId: String
    )

    /**
     * 从 LLM 返回中提取 JSON
     * LLM 可能返回带 markdown 代码块或其他文本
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

    /**
     * 验证提取的字符串是否为有效的 JSON 数组
     */
    private fun findValidJsonArray(str: String): String? {
        return try {
            // 尝试解析
            val type = object : com.google.gson.reflect.TypeToken<List<Map<String, Any?>>>() {}.type
            gson.fromJson<List<Map<String, Any?>>>(str, type)
            str
        } catch (e: Exception) {
            Log.w(tag, "Invalid JSON array: ${str.take(100)}...")
            null
        }
    }
}