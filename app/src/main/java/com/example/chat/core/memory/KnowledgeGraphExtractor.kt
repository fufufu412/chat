package com.example.chat.core.memory

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.*
import com.example.chat.core.role.ModelConfig
import kotlinx.coroutines.CancellationException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 知识图谱抽取结果
 */
data class ExtractionResult(
    val entities: List<ExtractedEntity>,
    val relations: List<ExtractedRelation>,
    val facts: List<ExtractedFact>,
    val events: List<ExtractedEvent>
)

data class ExtractedEntity(
    val name: String,
    val type: EntityType,
    val summary: String
)

data class ExtractedRelation(
    val sourceName: String,
    val targetName: String,
    val relationType: RelationType,
    val description: String
)

data class ExtractedFact(
    val content: String,
    val category: FactCategory,
    val subjectName: String?
)

data class ExtractedEvent(
    val eventType: String,
    val description: String,
    val participantNames: List<String>,
    val happenedAt: Long?
)

/**
 * 知识图谱提取器
 * 使用LLM从对话历史中提取实体、关系、事实和事件
 */
@Singleton
class KnowledgeGraphExtractor @Inject constructor(
    private val entityDao: KnowledgeEntityDao,
    private val relationDao: KnowledgeRelationDao,
    private val factDao: KnowledgeFactDao,
    private val eventDao: KnowledgeEventDao,
    private val metaDao: KgSessionMetaDao,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "KnowledgeGraphExtractor"
        private const val EXTRACTION_MODEL = "doubao-seed-2-0-pro-260215"
    }

    /**
     * LLM connector - created on demand
     */
    private fun createLLMConnector(): com.example.chat.infra.llm.LLMConnector {
        val currentProvider = preferencesStorage.currentProvider
        val currentBaseUrl = preferencesStorage.currentBaseUrl
            ?: getDefaultBaseUrl(currentProvider)
        val apiKey = secureStorage.getModelApiKey(currentProvider) ?: ""
        val modelId = if (!preferencesStorage.currentModelId.isNullOrEmpty()) preferencesStorage.currentModelId!! else EXTRACTION_MODEL

        val modelConfig = ModelConfig(
            provider = currentProvider,
            baseUrl = currentBaseUrl,
            apiKey = apiKey,
            modelId = modelId
        )
        return LLMProviderFactory.create(currentProvider, modelConfig)
    }

    /**
     * 从对话历史中提取知识图谱
     * 增量抽取逻辑：
     * 1. 如果找到 lastMessageId，只处理该位置之后的新消息
     * 2. 如果找不到 lastMessageId（首次抽取或消息列表已重置），只处理最新的3条消息避免重复
     * @param sessionId 会话ID
     * @param messages 消息列表
     * @param userName 用户昵称（用于替换提示中的"用户"）
     * @param botName 机器人名称（用于替换提示中的"助手"）
     */
    suspend fun extractFromMessages(
        sessionId: String,
        messages: List<Message>,
        userName: String = "用户",
        botName: String = "助手"
    ): ExtractionResult {
        if (messages.isEmpty()) {
            Log.d(TAG, "extractFromMessages: messages is empty")
            return ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }

        // 限制消息数量，避免token超限（最多20条）
        val limitedMessages = if (messages.size > 20) {
            Log.d(TAG, "extractFromMessages: limiting messages from ${messages.size} to 20")
            messages.takeLast(20)
        } else {
            messages
        }

        // 检查是否需要抽取 - 增量逻辑
        val meta = metaDao.getMeta(sessionId)
        val lastExtractedIndex = limitedMessages.indexOfFirst { it.id == meta?.lastMessageId }

        val messagesToProcess = if (lastExtractedIndex >= 0) {
            // 找到了上次处理的位置，只处理新消息
            limitedMessages.drop(lastExtractedIndex + 1)
        } else {
            // 没有找到 lastMessageId（首次抽取，或消息列表已变化）
            // 只处理最新的3条消息，避免重复处理整个历史
            Log.d(TAG, "extractFromMessages: lastMessageId not found, processing only latest messages")
            limitedMessages.takeLast(3)
        }

        Log.d(TAG, "extractFromMessages: totalMessages=${messages.size}, limited=${limitedMessages.size}, toProcess=${messagesToProcess.size}, lastExtractedIndex=$lastExtractedIndex")

        if (messagesToProcess.size < 3) {
            Log.d(TAG, "extractFromMessages: not enough messages to process (need >= 3)")
            return ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }

        // 构建提示
        val prompt = buildExtractionPrompt(messagesToProcess, userName, botName)

        // 调用LLM提取
        return try {
            val result = callLLMForExtraction(prompt)
            Log.d(TAG, "extractFromMessages: LLM returned entities=${result.entities.size}, relations=${result.relations.size}")
            // 保存到数据库
            if (result.entities.isNotEmpty() || result.relations.isNotEmpty()) {
                Log.d(TAG, "extractFromMessages: saving to database")
                saveExtractedData(sessionId, messagesToProcess.last().id, result)
            } else {
                Log.d(TAG, "extractFromMessages: no entities or relations to save")
            }
            result
        } catch (e: CancellationException) {
            Log.w(TAG, "Extraction cancelled")
            throw e  // 重新抛出取消异常，让调用方处理
        } catch (e: Exception) {
            Log.e(TAG, "Extraction failed: ${e.message}")
            ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * 构建抽取提示
     * @param userName 用户昵称
     * @param botName 机器人名称
     */
    private fun buildExtractionPrompt(messages: List<Message>, userName: String, botName: String): String {
        val conversation = messages.joinToString("\n") { msg ->
            val role = if (msg.sender == Sender.USER) userName else botName
            "$role: ${msg.content}"
        }

        val promptTemplate = """
你是一个专业的知识图谱抽取助手。你的任务是从对话中提取**值得长期记忆**的结构化知识，忽略一次性闲聊、临时情绪、无实体的泛化陈述。

**重要：只输出JSON格式，不要输出任何其他文本，不要有思考过程，直接输出JSON。**

对话内容：
$conversation

请提取以下信息并以JSON格式返回。如果某项没有可提取的内容，返回空数组。
{
  “entities”: [
    {“name”: “实体名称”, “type”: “PERSON|LOCATION|OBJECT|EVENT”, “summary”: “简要描述”, “importance”: 0.0-1.0}
  ],
  “relations”: [
    {“source”: “源实体”, “target”: “目标实体”, “type”: “LIKES|DISLIKES|HAS|WORKS_AT|LIVED_IN|IS_A”, “description”: “关系描述”, “importance”: 0.0-1.0}
  ],
  “facts”: [
    {“content”: “事实内容”, “category”: “PERSONAL_INFO|PREFERENCE|GOAL|BEHAVIOR”, “subject”: “相关实体名称(可选)”, “importance”: 0.0-1.0}
  ],
  “events”: [
    {“type”: “事件类型”, “description”: “事件描述”, “participants”: [“参与者1”, “参与者2”], “when”: “具体时间(如'昨天'或ISO日期)”, “importance”: 0.0-1.0}
  ]
}

1. **价值优先**：只提取满足以下任一条件的信息，否则忽略：
   - 用户的个人身份信息（姓名、年龄、职业、常住地等固定属性）
   - 用户的长期偏好、习惯、口味、风格
   - 用户反复提及的主题、实体、活动
   - 对未来对话有明确帮助的客观事实（如”我咖啡因过敏”）
   - 有明确时间点且具有长期影响的事件（如”下个月搬家到上海”）

   必须忽略：
   - 一次性闲聊、打招呼、道谢、告别
   - 临时情绪或感受（如”今天有点累”）
   - 无实体的泛化评论（如”天气真好”）
   - 常识性内容（如”水是湿的”、”太阳从东边升起”）
   - 临时的询问或搜索意图（如”帮我查一下”、”我想找...”）
   - 仅适用于当天的提议或计划（如”今晚去看电影”）

2. **否定与排除**：
   - 对于否定句（”我不喜欢...”、”我不是...”），仍可提取为偏好，但关系类型使用 DISLIKES，事实类别仍为 PREFERENCE。
   - 示例：”我不吃辣” → 事实 content = “{{userName}}不吃辣”，category = PREFERENCE
   - 注意：不要因为否定就完全丢弃信息，相反，禁忌类信息很有价值。

3. **指代消解**：
   - 将代词（”他”、”她”、”它”、”这个”、”那里”）替换为实际实体名称，使用对话上下文中最近出现的明确指代。
   - 示例：用户说”我喜欢它”，如果上一句 bot 提到了”蓝莓冻”，则抽取为 {{userName}} - LIKES - 蓝莓冻。
   - 如果无法确定指代对象，则不抽取。

4. **重复与合并**：
   - 如果同一信息已在之前的对话中出现过，不要重复抽取为新项，而是标记为”重复提及”。
   - 同一实体的不同表述（如”咖啡”和”coffee”）应视为同一实体，统一使用首次出现的名称或最常见的名称。

5. **隐含信息**：
   - 不主动推测隐含信息。例如用户说”我昨天跑了10公里”，不要自动抽取”{{userName}}喜欢跑步”，除非用户明确说过。
   - 但可以抽取明确的事实：”{{userName}}昨天跑了10公里” → 事件（如果认为有长期价值）或事实。

6. **重要性评分**（0-1）：
   - 0.9-1.0：核心个人信息、强烈偏好/禁忌、长期目标、重复出现≥2次的内容
   - 0.7-0.8：单次但有价值的信息（如”我下个月搬家”）、一般偏好
   - 0.6以下：忽略，不要输出
   - 评分标准要严格：多数抽取项应在0.7以上才输出。

7. **类型限制**：
   - 实体类型仅限：PERSON, LOCATION, OBJECT, EVENT。禁止使用 CONCEPT, TOPIC, EMOTION, PREFERENCE。
   - 关系类型仅限：LIKES, DISLIKES, HAS, WORKS_AT, LIVED_IN, IS_A。如果需要表达其他关系，使用 RELATED_TO 作为兜底，但尽量不抽取。
   - 事实类别仅限：PERSONAL_INFO, PREFERENCE, GOAL, BEHAVIOR。

8. **时效性过滤**：
   - 不提取：临时意图（”我想找...”）、一次性动作（”我询问了...”）、仅适用于今天的提议/计划。
   - 只提取：反复出现的偏好、固定的个人信息、长期目标、稳定的关系。
   - 对于带有明确时间词（”今天”、”昨天”、”明天”）且没有长期意义的内容，一律忽略。

9. **事件提取条件**：
   - 只有同时满足以下条件才提取事件：
     - 有明确的时间点（具体日期或相对时间但可转换为长期意义，如”去年”）
     - 对用户状态有长期影响（如搬家、入职、毕业、结婚）
   - 日常活动（”昨天吃饭”、”今天跑步”）不提取为事件。

10. **位置信息**：
    - 只提取”家乡”、”常住城市”、”工作地点”、”学校”等长期位置。
    - 实时位置（”我现在在XX路”）不存储为长期事实，可存入短期缓存。
    - 如果用户明确说”我住在XX”，则存储为 PERSONAL_INFO。

11. **隐私与安全**：
    - 不要提取敏感信息：身份证号、银行卡号、密码、具体门牌号（仅保留到街道或小区级别即可）。
    - 如果用户透露了上述信息，在存储前进行脱敏处理（例如”门牌号12-304” → “该小区内”）。

12. **置信度标注**（可选）：
    - 如果信息来自用户明确陈述，置信度为 1.0。
    - 如果信息来自上下文间接推断（如用户行为暗示），置信度设为 0.5 以下，建议不存储。
    - 默认所有存储的信息置信度为 1.0（只存确定的）。

13. **输出格式**：
    - 严格输出 JSON，不要有任何额外解释或 markdown 标记。
    - 如果没有任何值得提取的内容，返回 {“entities”:[],”relations”:[],”facts”:[],”events”:[]}。
    - importance 字段为浮点数，保留一位小数。

14. **实体名称规范**：
    - 使用对话中的称呼，用户角色用”{{userName}}”，机器人角色用”{{botName}}”。
    - 不要创造新名称，不要添加多余形容词（如”美丽的北京” → “北京”）。
    - 对于同名歧义，可在 summary 中说明（如”张三（{{userName}}的朋友）”）。

15. **数组可以为空**：允许所有数组为空。
""".trimIndent()

        // 替换 prompt 中的占位符为实际昵称
        return promptTemplate
            .replace("{{userName}}", userName)
            .replace("{{botName}}", botName)
    }

    /**
     * 调用LLM进行抽取
     */
    private suspend fun callLLMForExtraction(prompt: String): ExtractionResult {
        return try {
            val connector = createLLMConnector()
            val currentProvider = preferencesStorage.currentProvider
            val currentBaseUrl = preferencesStorage.currentBaseUrl
                ?: getDefaultBaseUrl(currentProvider)
            val apiKey = secureStorage.getModelApiKey(currentProvider) ?: ""
            val modelId = if (!preferencesStorage.currentModelId.isNullOrEmpty()) preferencesStorage.currentModelId!! else EXTRACTION_MODEL

            if (apiKey.isEmpty()) {
                Log.w(TAG, "No API key available for extraction")
                return ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
            }

            val request = ChatCompletionRequest(
                model = modelId,
                messages = listOf(APIMessage(role = "user", content = prompt)),
                stream = false,
                temperature = 0.3f,
                maxTokens = 4000,
                apiKey = apiKey,
                url = currentBaseUrl
            )

            val result = connector.complete(request)

            result.fold(
                onSuccess = { response ->
                    val textContent = response.choices.firstOrNull()?.message?.content
                    if (!textContent.isNullOrEmpty()) {
                        Log.d(TAG, "Extraction LLM response: ${textContent.take(500)}...")
                        // 提取JSON部分（可能有markdown代码块或思考过程）
                        val jsonStr = extractJsonFromResponse(textContent)
                        Log.d(TAG, "Extracted JSON: ${jsonStr.take(200)}...")
                        parseExtractionResult(jsonStr)
                    } else {
                        Log.w(TAG, "Empty response from LLM")
                        ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
                    }
                },
                onFailure = { error ->
                    Log.e(TAG, "LLM call failed: ${error.message}")
                    ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Extraction failed: ${e.message}")
            ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * 从LLM响应中提取JSON字符串
     * 处理markdown代码块、思考过程文本等
     */
    private fun extractJsonFromResponse(text: String): String {
        // 1. 尝试提取markdown代码块 ```json ... ```
        val markdownPattern = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
        val markdownMatch = markdownPattern.find(text)
        if (markdownMatch != null) {
            val jsonContent = markdownMatch.groupValues[1].trim()
            if (jsonContent.startsWith("{")) {
                Log.d(TAG, "Found JSON in markdown code block")
                return jsonContent
            }
        }

        // 2. 尝试直接找 {"entities" 或 {"relations"
        val jsonStart = text.indexOf("{\"entities\"")
        if (jsonStart >= 0) {
            // 从这里开始找匹配的结尾
            val jsonEnd = findMatchingBraceEnd(text, jsonStart)
            if (jsonEnd > jsonStart) {
                Log.d(TAG, "Found JSON starting at index $jsonStart")
                return text.substring(jsonStart, jsonEnd + 1)
            }
        }

        // 3. 尝试 {"开头
        val braceStart = text.indexOf("{")
        if (braceStart >= 0) {
            val jsonEnd = findMatchingBraceEnd(text, braceStart)
            if (jsonEnd > braceStart) {
                Log.d(TAG, "Found JSON starting at index $braceStart")
                return text.substring(braceStart, jsonEnd + 1)
            }
        }

        // 4. 返回原始文本，让解析器处理
        Log.w(TAG, "Could not extract JSON, returning raw text")
        return text
    }

    /**
     * 找到与起始括号匹配的结束括号位置
     */
    private fun findMatchingBraceEnd(text: String, startIndex: Int): Int {
        var depth = 0
        var inString = false
        var escapeNext = false

        for (i in startIndex until text.length) {
            val c = text[i]

            if (escapeNext) {
                escapeNext = false
                continue
            }

            when (c) {
                '\\' -> escapeNext = true
                '"' -> inString = !inString
                '{', '[' -> if (!inString) depth++
                '}', ']' -> if (!inString) {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    /**
     * 解析LLM返回的JSON结果
     */
    fun parseExtractionResult(json: String): ExtractionResult {
        return try {
            val gson = com.google.gson.Gson()
            val parsed = gson.fromJson(json, LLMExtractionResponse::class.java)

            ExtractionResult(
                entities = parsed.entities?.map {
                    ExtractedEntity(it.name ?: "", parseEntityType(it.type), it.summary ?: "")
                } ?: emptyList(),
                relations = parsed.relations?.map {
                    ExtractedRelation(
                        it.source ?: "",
                        it.target ?: "",
                        parseRelationType(it.type),
                        it.description ?: ""
                    )
                } ?: emptyList(),
                facts = parsed.facts?.map {
                    ExtractedFact(
                        it.content ?: "",
                        parseFactCategory(it.category),
                        it.subject
                    )
                } ?: emptyList(),
                events = parsed.events?.map {
                    ExtractedEvent(
                        it.type ?: "",
                        it.description ?: "",
                        it.participants ?: emptyList(),
                        parseTimestamp(it.when_)
                    )
                } ?: emptyList()
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse extraction result: ${e.message}")
            ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    private fun parseEntityType(type: String?): EntityType {
        return when (type?.uppercase()) {
            "PERSON" -> EntityType.PERSON
            "OBJECT" -> EntityType.OBJECT
            "LOCATION" -> EntityType.LOCATION
            "EVENT" -> EntityType.EVENT
            "CONCEPT" -> EntityType.CONCEPT
            "TOPIC" -> EntityType.TOPIC
            "EMOTION" -> EntityType.EMOTION
            "PREFERENCE" -> EntityType.PREFERENCE
            "FACT" -> EntityType.FACT
            else -> EntityType.CONCEPT
        }
    }

    private fun parseRelationType(type: String?): RelationType {
        return when (type?.uppercase()) {
            "KNOWS" -> RelationType.KNOWS
            "LIKES" -> RelationType.LIKES
            "DISLIKES" -> RelationType.DISLIKES
            "HAS" -> RelationType.HAS
            "PART_OF" -> RelationType.PART_OF
            "RELATED_TO" -> RelationType.RELATED_TO
            "CAUSED_BY" -> RelationType.CAUSED_BY
            "FEELS" -> RelationType.FEELS
            "WANTS" -> RelationType.WANTS
            "WORKS_AT" -> RelationType.WORKS_AT
            "LIVED_IN" -> RelationType.LIVED_IN
            "IS_A" -> RelationType.IS_A
            "CALLED" -> RelationType.CALLED
            "AT" -> RelationType.AT
            else -> RelationType.RELATED_TO
        }
    }

    private fun parseFactCategory(category: String?): FactCategory {
        return when (category?.uppercase()) {
            "PERSONAL_INFO" -> FactCategory.PERSONAL_INFO
            "PREFERENCE" -> FactCategory.PREFERENCE
            "BEHAVIOR" -> FactCategory.BEHAVIOR
            "RELATIONSHIP" -> FactCategory.RELATIONSHIP
            "FACTUAL" -> FactCategory.FACTUAL
            "OPINION" -> FactCategory.OPINION
            "GOAL" -> FactCategory.GOAL
            else -> FactCategory.FACTUAL
        }
    }

    private fun parseTimestamp(timeStr: String?): Long? {
        return null
    }

    /**
     * 计算两个字符串的相似度（使用 Jaro-Winkler 算法）
     * @return 0.0 到 1.0 之间的相似度分数，1.0 表示完全相同
     */
    private fun calculateStringSimilarity(s1: String, s2: String): Float {
        if (s1 == s2) return 1.0f
        if (s1.isEmpty() || s2.isEmpty()) return 0.0f

        val str1 = s1.lowercase().trim()
        val str2 = s2.lowercase().trim()

        if (str1 == str2) return 1.0f
        if (str1.length == 1 && str2.length == 1) return 0.0f

        // Jaro-Winkler 算法
        val matchWindow = (maxOf(str1.length, str2.length) / 2) - 1
        val str1Matches = BooleanArray(str1.length)
        val str2Matches = BooleanArray(str2.length)
        var matches = 0
        var transpositions = 0

        // 找匹配
        for (i in str1.indices) {
            val start = maxOf(0, i - matchWindow)
            val end = minOf(i + matchWindow + 1, str2.length)
            for (j in start until end) {
                if (str2Matches[j] || str1[i] != str2[j]) continue
                str1Matches[i] = true
                str2Matches[j] = true
                matches++
                break
            }
        }

        if (matches == 0) return 0.0f

        // 统计转置
        var k = 0
        for (i in str1.indices) {
            if (!str1Matches[i]) continue
            while (!str2Matches[k]) k++
            if (str1[i] != str2[k]) transpositions++
            k++
        }

        val jaro = (matches.toFloat() / str1.length +
                    matches.toFloat() / str2.length +
                    (matches - transpositions / 2).toFloat() / matches) / 3

        // Winkler 修正：计算公共前缀长度
        var prefix = 0
        val maxPrefixLen = minOf(4, minOf(str1.length, str2.length))
        for (i in 0 until maxPrefixLen) {
            if (str1[i] == str2[i]) prefix++ else break
        }

        return (jaro + prefix * 0.1f * (1 - jaro))
    }

    /**
     * 查找与给定名称相似的已有实体（用于同义词/别名检测）
     * @param name 要查找的名称
     * @param existingEntities 已有的实体列表
     * @param threshold 相似度阈值，默认 0.85
     * @return 相似度最高的实体，如果没有相似的则返回 null
     */
    private fun findSimilarEntity(
        name: String,
        existingEntities: List<KnowledgeEntity>,
        threshold: Float = 0.85f
    ): KnowledgeEntity? {
        var bestMatch: KnowledgeEntity? = null
        var bestSimilarity = 0f

        for (existing in existingEntities) {
            // 完全名称匹配优先
            if (existing.name == name) {
                return existing
            }

            val similarity = calculateStringSimilarity(name, existing.name)
            if (similarity > threshold && similarity > bestSimilarity) {
                bestSimilarity = similarity
                bestMatch = existing
            }
        }

        if (bestMatch != null) {
            Log.d(TAG, "findSimilarEntity: found similar entity '${bestMatch.name}' for '$name' (similarity=$bestSimilarity)")
        }
        return bestMatch
    }

    /**
     * 从文本中提取关键词特征（使用 3-gram 分词，支持中英文和数字）
     * 用于倒排索引预筛选
     */
    private fun extractKeywords(text: String): Set<String> {
        if (text.isBlank()) return emptySet()

        // 停用词列表（中英文）
        val stopWords = setOf(
            // 中文停用词
            "的", "了", "是", "在", "我", "有", "和", "就", "不", "人", "都", "一", "一个",
            "上", "也", "很", "到", "说", "要", "去", "你", "会", "着", "没有", "看", "好",
            "自己", "这", "那", "什么", "他", "她", "它", "们", "吗", "呢", "吧", "啊",
            "喜欢", "不喜欢", "吃", "喝", "玩", "做", "想", "觉得", "知道", "可以", "这个", "那个",
            // 英文停用词
            "the", "a", "an", "is", "are", "was", "were", "be", "been", "being",
            "have", "has", "had", "do", "does", "did", "will", "would", "could", "should",
            "may", "might", "must", "shall", "can", "need", "dare", "ought", "used",
            "to", "of", "in", "for", "on", "with", "at", "by", "from", "as",
            "into", "through", "during", "before", "after", "above", "below", "between",
            "and", "but", "or", "nor", "so", "yet", "both", "either", "neither",
            "i", "me", "my", "myself", "we", "our", "ours", "ourselves",
            "you", "your", "yours", "yourself", "yourselves",
            "he", "him", "his", "himself", "she", "her", "hers", "herself",
            "it", "its", "itself", "they", "them", "their", "theirs", "themselves",
            "what", "which", "who", "whom", "this", "that", "these", "those",
            "am", "been", "being", "have", "has", "had", "having", "very", "just"
        )

        val keywords = mutableSetOf<String>()

        // 1. 提取连续中文字符（长度>=2）
        Regex("[\u4e00-\u9fa5]{2,}").findAll(text).forEach { match ->
            val word = match.value.lowercase()
            if (word !in stopWords) {
                keywords.add(word)
            }
        }

        // 2. 提取英文单词（长度>=2）
        Regex("[a-zA-Z]{2,}").findAll(text).forEach { match ->
            val word = match.value.lowercase()
            if (word !in stopWords) {
                keywords.add(word)
            }
        }

        // 3. 提取数字（保留数字本身作为关键词）
        Regex("\\d+").findAll(text).forEach { match ->
            keywords.add(match.value) // 数字直接添加
        }

        // 4. 生成 3-gram 特征（字符级n-gram，对中英文都有效）
        val cleanText = text.lowercase().replace("\\s+", "")
        if (cleanText.length >= 3) {
            for (i in 0..cleanText.length - 3) {
                val trigram = cleanText.substring(i, i + 3)
                // 过滤纯数字的 n-gram
                if (!trigram.all { it.isDigit() }) {
                    keywords.add(trigram)
                }
            }
        }

        return keywords
    }

    /**
     * 检查是否为重复事实（优化版：使用哈希精确匹配 + 关键词/n-gram预筛选 + 批量缓存）
     * @param newFact 新抽取的事实
     * @param existingFacts 数据库中已存在的事实列表（已预计算好关键词）
     * @param existingKeywordsMap 已存在事实的关键词缓存 Map<factId, Set<keyword>>
     * @param threshold 相似度阈值，默认 0.85
     * @return 如果存在高度相似的事实则返回 true
     */
    private fun isDuplicateFact(
        newFact: ExtractedFact,
        existingFacts: List<KnowledgeFact>,
        existingKeywordsMap: Map<String, Set<String>>,
        threshold: Float = 0.85f
    ): Boolean {
        // 提取新事实的关键词
        val newKeywords = extractKeywords(newFact.content)
        if (newKeywords.isEmpty()) {
            // 如果无法提取关键词，只做精确哈希匹配
            val newHash = newFact.content.hashCode().toString()
            return existingFacts.any { it.contentHash == newHash && it.content == newFact.content }
        }

        // 第一步：精确哈希匹配（O(1)）
        val newHash = newFact.content.hashCode().toString()
        val exactMatch = existingFacts.any { it.contentHash == newHash && it.content == newFact.content }
        if (exactMatch) return true

        // 第二步：关键词/n-gram预筛选，只与包含共同关键词的事实比较
        val candidates = existingFacts.filter { existing ->
            val existingKeywords = existingKeywordsMap[existing.id] ?: extractKeywords(existing.content)
            // 至少有一个共同关键词才进入候选集
            newKeywords.any { it in existingKeywords }
        }

        // 第三步：对候选集计算完整相似度
        return candidates.any { existing ->
            val similarity = calculateStringSimilarity(newFact.content, existing.content)
            similarity > threshold
        }
    }

    /**
     * 保存抽取的数据到数据库
     * 使用 upsert 逻辑：实体已存在则更新，避免重复
     * 修复问题：
     * 1. 预加载所有已存在实体（包括本次未抽取的），用于关系关联
     * 2. 关系去重时考虑类型
     * 3. 事实去重基于文本相似度（优化：关键词预筛选减少计算量）
     * 4. 实体同义词/别名合并：当抽取的实体名称与已有实体相似度>0.85时，合并到已有实体
     */
    private suspend fun saveExtractedData(
        sessionId: String,
        lastMessageId: String,
        result: ExtractionResult
    ) {
        val timestamp = System.currentTimeMillis()
        Log.d(TAG, "saveExtractedData: saving ${result.entities.size} entities, ${result.relations.size} relations, ${result.facts.size} facts")

        // 第一步：预加载该会话所有已存在的实体，建立 name -> id 映射
        // 这样关系关联时，即使实体是之前抽取的，也能找到
        val entityIdMap = mutableMapOf<String, String>()
        val existingEntities = entityDao.getEntitiesBySessionOnce(sessionId)
        existingEntities.forEach { entity ->
            entityIdMap[entity.name] = entity.id
        }
        Log.d(TAG, "saveExtractedData: preloaded ${existingEntities.size} existing entities")

        // 第二步：处理本次抽取的实体（upsert逻辑 + 同义词合并）
        var newEntityCount = 0
        var mergedEntityCount = 0
        result.entities.distinctBy { it.name }.forEach { extracted ->
            // 首先尝试精确名称匹配
            var existing = entityDao.findBySessionAndName(sessionId, extracted.name)

            // 如果精确匹配失败，尝试相似名称搜索（同义词/别名检测）
            if (existing == null) {
                existing = findSimilarEntity(extracted.name, existingEntities, 0.85f)
                if (existing != null) {
                    Log.d(TAG, "saveExtractedData: merging '${extracted.name}' into similar entity '${existing.name}'")
                    mergedEntityCount++
                }
            }

            if (existing != null) {
                // 更新已存在的实体（增加提及次数，更新摘要）
                val updated = existing.copy(
                    summary = extracted.summary,
                    mentionCount = existing.mentionCount + 1,
                    lastMentionedAt = timestamp,
                    importance = maxOf(existing.importance, calculateInitialImportance(extracted.type))
                )
                entityDao.updateEntity(updated)
                // entityIdMap 映射到已有实体，确保关系关联正确
                entityIdMap[extracted.name] = existing.id
                Log.d(TAG, "saveExtractedData: updated entity ${extracted.name} (merged=${existing.name != extracted.name})")
            } else {
                // 插入新实体
                val id = UUID.randomUUID().toString()
                entityIdMap[extracted.name] = id
                val entity = KnowledgeEntity(
                    id = id,
                    sessionId = sessionId,
                    name = extracted.name,
                    type = extracted.type,
                    summary = extracted.summary,
                    importance = calculateInitialImportance(extracted.type),
                    mentionCount = 1,
                    firstMentionedAt = timestamp,
                    lastMentionedAt = timestamp
                )
                entityDao.insertEntity(entity)
                newEntityCount++
                Log.d(TAG, "saveExtractedData: inserted new entity ${extracted.name}")
            }
        }
        Log.d(TAG, "saveExtractedData: new entities=$newEntityCount, merged=${mergedEntityCount}, total mapped=${entityIdMap.size}")

        // 第三步：保存关系（使用类型感知的去重）
        // 只有当同一对实体之间不存在相同类型的关系时，才插入
        var newRelationCount = 0
        var skippedRelationCount = 0
        result.relations.forEach { extracted ->
            val sourceId = entityIdMap[extracted.sourceName]
            val targetId = entityIdMap[extracted.targetName]
            if (sourceId != null && targetId != null) {
                // 检查关系是否已存在（考虑类型）
                val exists = relationDao.relationExistsWithType(sourceId, targetId, extracted.relationType)
                if (!exists) {
                    val relation = KnowledgeRelation(
                        id = UUID.randomUUID().toString(),
                        sessionId = sessionId,
                        sourceEntityId = sourceId,
                        targetEntityId = targetId,
                        relationType = extracted.relationType,
                        description = extracted.description,
                        confidence = 0.7f,
                        evidenceMessageId = null,
                        createdAt = timestamp
                    )
                    relationDao.insertRelation(relation)
                    newRelationCount++
                    Log.d(TAG, "saveExtractedData: inserted relation ${extracted.sourceName} --[${extracted.relationType}]--> ${extracted.targetName}")
                } else {
                    skippedRelationCount++
                    Log.d(TAG, "saveExtractedData: skipped duplicate relation ${extracted.sourceName} --[${extracted.relationType}]--> ${extracted.targetName}")
                }
            } else {
                Log.w(TAG, "saveExtractedData: could not find entity ids for relation ${extracted.sourceName} -> ${extracted.targetName}")
            }
        }
        Log.d(TAG, "saveExtractedData: new relations=$newRelationCount, skipped=$skippedRelationCount")

        // 第四步：预加载已存在的事实，并批量计算关键词（避免循环内重复计算）
        val existingFacts = factDao.getFactsBySessionOnce(sessionId)
        Log.d(TAG, "saveExtractedData: preloaded ${existingFacts.size} existing facts")

        // 预计算所有已存在事实的关键词（只计算一次）
        val existingKeywordsMap = mutableMapOf<String, Set<String>>()
        for (fact in existingFacts) {
            existingKeywordsMap[fact.id] = extractKeywords(fact.content)
        }

        // 保存事实（基于相似度去重）
        var newFactCount = 0
        var skippedFactCount = 0
        val factsToInsert = mutableListOf<KnowledgeFact>()
        val newFactsKeywordsMap = mutableMapOf<String, Set<String>>() // 缓存本次待插入事实的关键词

        for (extracted in result.facts) {
            // 组合所有已有事实（包含已在数据库的和本次待插入的）
            val allExistingFacts: List<KnowledgeFact> = existingFacts + factsToInsert
            // 合并关键词缓存（已有 + 本次新增）
            val allKeywordsMap = existingKeywordsMap.toMutableMap().apply {
                putAll(newFactsKeywordsMap)
            }
            // 检查是否为重复事实
            if (isDuplicateFact(extracted, allExistingFacts, allKeywordsMap, 0.85f)) {
                skippedFactCount++
                Log.d(TAG, "saveExtractedData: skipped duplicate fact: ${extracted.content.take(30)}...")
                continue
            }

            val fact = KnowledgeFact(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                content = extracted.content,
                contentHash = extracted.content.hashCode().toString(),  // 精确去重用哈希
                subjectEntityId = extracted.subjectName?.let { entityIdMap[it] },
                sourceMessageId = null,
                category = extracted.category,
                verified = false,
                createdAt = timestamp
            )
            factsToInsert.add(fact)
            // 缓存新事实的关键词，避免后续重复计算
            newFactsKeywordsMap[fact.id] = extractKeywords(extracted.content)
            newFactCount++
            Log.d(TAG, "saveExtractedData: queued new fact: ${extracted.content.take(30)}...")
        }

        if (factsToInsert.isNotEmpty()) {
            factDao.insertFacts(factsToInsert)
            Log.d(TAG, "saveExtractedData: inserted $newFactCount new facts, skipped $skippedFactCount duplicates")
        } else {
            Log.d(TAG, "saveExtractedData: no new facts to insert (all duplicates or empty)")
        }

        // 保存事件
        val events = result.events.map { extracted ->
            KnowledgeEvent(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                eventType = extracted.eventType,
                description = extracted.description,
                participantIds = extracted.participantNames.mapNotNull { entityIdMap[it] }.joinToString(","),
                happenedAt = extracted.happenedAt,
                mentionedAt = timestamp,
                importance = 0.5f
            )
        }
        if (events.isNotEmpty()) {
            eventDao.insertEvents(events)
        }

        // 更新元数据
        val currentMeta = metaDao.getMeta(sessionId)
        val newMeta = KgSessionMeta(
            sessionId = sessionId,
            lastExtractedAt = timestamp,
            entityCount = (currentMeta?.entityCount ?: 0) + newEntityCount,
            relationCount = (currentMeta?.relationCount ?: 0) + newRelationCount,
            lastMessageId = lastMessageId,
            isEnabled = currentMeta?.isEnabled ?: true
        )
        metaDao.insertMeta(newMeta)
    }

    private fun calculateInitialImportance(type: EntityType): Float {
        return when (type) {
            EntityType.PERSON -> 0.8f
            EntityType.EMOTION -> 0.7f
            EntityType.PREFERENCE -> 0.7f
            EntityType.EVENT -> 0.6f
            else -> 0.5f
        }
    }

    /**
     * 启用会话的知识图谱功能
     */
    suspend fun enableForSession(sessionId: String) {
        val meta = metaDao.getMeta(sessionId)
        if (meta == null) {
            metaDao.insertMeta(KgSessionMeta(sessionId = sessionId))
        } else {
            metaDao.setEnabled(sessionId, true)
        }
    }

    /**
     * 禁用会话的知识图谱功能
     */
    suspend fun disableForSession(sessionId: String) {
        metaDao.setEnabled(sessionId, false)
    }

    /**
     * 清除会话的知识图谱数据
     */
    suspend fun clearSession(sessionId: String) {
        entityDao.deleteEntitiesBySession(sessionId)
        relationDao.deleteRelationsBySession(sessionId)
        factDao.deleteFactsBySession(sessionId)
        eventDao.deleteEventsBySession(sessionId)
        metaDao.deleteMetaBySession(sessionId)
    }

    /**
     * 获取会话知识图谱统计
     */
    suspend fun getSessionStats(sessionId: String): KgStats {
        return KgStats(
            entityCount = entityDao.getEntityCount(sessionId),
            relationCount = relationDao.getRelationCount(sessionId),
            factCount = factDao.getFactCount(sessionId),
            eventCount = eventDao.getEventCount(sessionId)
        )
    }

    data class KgStats(
        val entityCount: Int,
        val relationCount: Int,
        val factCount: Int,
        val eventCount: Int
    )

    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider.lowercase()) {
            "doubao", "volcano", "ark" -> "https://ark.cn-beijing.volces.com/api/v3"
            "openai" -> "https://api.openai.com/v1"
            "qwen", "aliyun" -> "https://dashscope.aliyuncs.com/compatible-mode/v1"
            "deepseek" -> "https://api.deepseek.com/v1"
            "anthropic" -> "https://api.anthropic.com/v1"
            else -> "https://ark.cn-beijing.volces.com/api/v3"
        }
    }
}

/**
 * LLM抽取响应数据结构
 */
private data class LLMExtractionResponse(
    val entities: List<LLMEntity>?,
    val relations: List<LLMRelation>?,
    val facts: List<LLMFact>?,
    val events: List<LLMEvent>?
)

private data class LLMEntity(
    val name: String?,
    val type: String?,
    val summary: String?
)

private data class LLMRelation(
    val source: String?,
    val target: String?,
    val type: String?,
    val description: String?
)

private data class LLMFact(
    val content: String?,
    val category: String?,
    val subject: String?
)

private data class LLMEvent(
    val type: String?,
    val description: String?,
    val participants: List<String>?,
    val when_: String?
)
