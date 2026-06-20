package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * MCP 工具结果智能压缩器
 *
 * 问题：MCP 工具（如 tavily_search）返回的 JSON 结果体积庞大，
 * 直接 toString() 全量注入 LLM 上下文会导致 token 膨胀，
 * 最终触发 ContextLengthExceeded 使子代理被误判为失败。
 *
 * 策略：
 * 1. JSON 结构感知：解析 MCP 返回的嵌套 JSON，仅保留有价值的字段
 * 2. 字段过滤：移除对 LLM 决策无帮助的字段（raw_content、images 等）
 * 3. 结果数量裁剪：搜索类工具通常返回 5~10 条结果，保留 Top-N 即可
 * 4. 内容截断：单条结果的 content 超长时截断，保留关键段落
 * 5. 非 JSON 文本兜底：无法解析为 JSON 的纯文本，按字符数截断
 *
 * 设计原则：
 * - 只影响 messageHistory（LLM 可见的上下文）
 * - reActSteps / allToolCalls / partialOutputs 仍保留完整结果
 * - 压缩后的结果仍需包含足够信息让 LLM 做出正确决策
 */
object McpToolResultCompressor {
    private const val TAG = "McpResultCompressor"

    /**
     * 注入上下文的工具结果最大字符数（约 1000~1500 tokens）
     *
     * 取值依据：
     * - 一次 LLM 调用的上下文预算约 100K tokens
     * - 子代理通常执行 5~10 次工具调用
     * - 每次工具结果占用 1.5K tokens → 10 次共 15K tokens → 占比 15%，合理
     * - 低于 1K tokens：搜索结果可能丢失关键信息
     * - 高于 3K tokens：多次调用后累积过大
     *
     * 由 SubAgentStatefulExecutor 引用，统一阈值避免不一致
     */
    const val MAX_RESULT_CHARS = 15000

    /**
     * 搜索类工具保留的最大结果条数
     *
     * tavily_search 默认返回 5~10 条，保留 Top-3 已足够让 LLM 理解搜索结果
     */
    private const val MAX_SEARCH_RESULTS = 3

    /**
     * 单条搜索结果的 content 最大字符数
     */
    private const val MAX_CONTENT_CHARS = 5000

    /**
     * 需要移除的字段（对 LLM 决策无帮助，仅增加 token 消耗）
     *
     * - raw_content: 原始网页内容，冗余且极长
     * - images: 图片 URL 列表，LLM 无法使用
     * - follow_up_questions: 后续问题建议，不影响当前决策
     * - score: 相关性分数，LLM 不需要数值评分来判断信息相关性
     */
    private val FIELDS_TO_REMOVE = setOf(
        "raw_content", "images", "follow_up_questions", "score"
    )

    /**
     * 搜索类工具名（结果包含 results 数组，需要裁剪条数）
     */
    private val SEARCH_TOOLS = setOf(
        "tavily_search", "tavily_extract", "tavily_crawl",
        "web_search", "search", "searchWeb", "search_web"
    )

    /**
     * 压缩工具结果文本
     *
     * @param text 原始工具结果文本
     * @param toolName 工具名（用于判断压缩策略）
     * @return 压缩后的文本
     */
    fun compress(text: String, toolName: String): String {
        if (text.length <= MAX_RESULT_CHARS) return text

        // 尝试 JSON 解析压缩
        val compressed = tryCompressJson(text, toolName)
        if (compressed != null) return compressed

        // 非 JSON 文本兜底：按字符数截断
        return truncatePlainText(text)
    }

    /**
     * 尝试将文本解析为 JSON 并智能压缩
     *
     * 处理两种常见的 MCP 结果格式：
     * 1. MCP 协议格式：{"content": [{"type": "text", "text": "{...}"}]}
     * 2. 直接 JSON 格式：{"query": "...", "results": [...]}
     */
    private fun tryCompressJson(text: String, toolName: String): String? {
        return try {
            val json = JsonParser.parseString(text)
            if (json.isJsonObject) {
                compressJsonObject(json.asJsonObject, toolName)
            } else if (json.isJsonArray) {
                compressJsonArray(json.asJsonArray, toolName)
            } else {
                null
            }
        } catch (e: Exception) {
            Log.d(TAG, "JSON 解析失败，使用纯文本截断: ${e.message?.take(50)}")
            null
        }
    }

    /**
     * 压缩 JSON 对象
     */
    private fun compressJsonObject(obj: JsonObject, toolName: String): String? {
        // 策略 1：检测 MCP 协议格式 {"content": [{"type": "text", "text": "{...}"}]}
        val contentArray = obj.getAsJsonArray("content")
        if (contentArray != null) {
            return compressMcpContent(contentArray, toolName)
        }

        // 策略 2：检测搜索结果格式 {"query": "...", "results": [...]}
        val resultsArray = obj.getAsJsonArray("results")
        if (resultsArray != null) {
            return compressSearchResults(obj, resultsArray, toolName)
        }

        // 策略 3：通用 JSON 对象压缩 — 移除无用字段 + 截断长字段
        return compressGenericObject(obj)
    }

    /**
     * 压缩 MCP 协议格式的内容数组
     *
     * MCP 标准返回格式：{"content": [{"type": "text", "text": "..."}, ...]}
     * 其中 text 字段可能嵌套 JSON
     */
    private fun compressMcpContent(contentArray: JsonArray, toolName: String): String? {
        val compressedItems = JsonArray()

        for (item in contentArray) {
            if (!item.isJsonObject) continue
            val itemObj = item.asJsonObject
            val type = itemObj.get("type")?.asString

            if (type == "text") {
                val innerText = itemObj.get("text")?.asString ?: continue
                // 内层文本可能是嵌套 JSON，递归处理
                val compressedText = tryCompressJson(innerText, toolName) ?: truncatePlainText(innerText)

                val compressedItem = JsonObject()
                compressedItem.addProperty("type", "text")
                compressedItem.addProperty("text", compressedText)
                compressedItems.add(compressedItem)
            } else if (type == "image") {
                // 图片类型：保留 type 和 mimeType，移除 base64 data（极大）
                val compressedItem = JsonObject()
                compressedItem.addProperty("type", "image")
                itemObj.get("mimeType")?.let { compressedItem.add("mimeType", it) }
                compressedItem.addProperty("data", "[图片数据已省略]")
                compressedItems.add(compressedItem)
            } else {
                // 其他类型保留
                compressedItems.add(item)
            }
        }

        val result = JsonObject()
        result.add("content", compressedItems)

        val resultStr = result.toString()
        return if (resultStr.length <= MAX_RESULT_CHARS * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 压缩搜索结果格式
     *
     * 典型结构：{"query": "...", "answer": "...", "results": [{...}, ...]}
     */
    private fun compressSearchResults(
        parent: JsonObject,
        resultsArray: JsonArray,
        toolName: String
    ): String? {
        val result = JsonObject()

        // 保留顶层关键字段
        for ((key, value) in parent.entrySet()) {
            if (key == "results") continue  // results 单独处理
            if (key in FIELDS_TO_REMOVE) continue

            // answer 字段是搜索摘要，高价值，保留
            if (key == "answer" && value.isJsonPrimitive) {
                val answerText = value.asString
                if (answerText.isNotBlank() && answerText != "null") {
                    result.addProperty("answer", answerText.take(MAX_CONTENT_CHARS))
                }
                continue
            }

            // query 字段保留（帮助 LLM 理解搜索上下文）
            if (key == "query") {
                result.add(key, value)
                continue
            }

            // 其他顶层字段：非空且简短的保留
            if (value.isJsonPrimitive && value.asString.length <= MAX_CONTENT_CHARS) {
                result.add(key, value)
            }
        }

        // 裁剪 results 数组：保留 Top-N
        val maxResults = MAX_SEARCH_RESULTS
        val compressedResults = JsonArray()

        for (i in 0 until minOf(resultsArray.size(), maxResults)) {
            val item = resultsArray[i]
            if (!item.isJsonObject) {
                compressedResults.add(item)
                continue
            }
            compressedResults.add(compressSearchResultItem(item.asJsonObject))
        }

        if (resultsArray.size() > maxResults) {
            // 添加省略提示，让 LLM 知道结果被裁剪
            val ellipsis = JsonObject()
            ellipsis.addProperty("_note", "还有 ${resultsArray.size() - maxResults} 条结果已省略，如需更多请缩小搜索范围")
            compressedResults.add(ellipsis)
        }

        result.add("results", compressedResults)

        val resultStr = result.toString()
        return if (resultStr.length <= MAX_RESULT_CHARS * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 压缩单条搜索结果
     *
     * 保留字段：title、url、content（截断）
     * 移除字段：raw_content、score、images 等
     */
    private fun compressSearchResultItem(item: JsonObject): JsonObject {
        val result = JsonObject()

        for ((key, value) in item.entrySet()) {
            // 移除无用字段
            if (key in FIELDS_TO_REMOVE) continue

            when {
                // title 和 url 保留原样
                key == "title" || key == "url" -> result.add(key, value)

                // content 截断
                key == "content" && value.isJsonPrimitive -> {
                    val content = value.asString
                    result.addProperty("content", truncateContent(content))
                }

                // 其他字段：简短原语保留，复杂类型省略
                value.isJsonPrimitive && value.asString.length <= 200 -> {
                    result.add(key, value)
                }

                // 数组和对象不保留（太大且通常不关键）
                value.isJsonArray || value.isJsonObject -> { /* 省略 */ }
            }
        }

        return result
    }

    /**
     * 通用 JSON 对象压缩
     *
     * 策略：递归移除 FIELDS_TO_REMOVE 中的字段，截断超长的字符串值
     */
    private fun compressGenericObject(obj: JsonObject): String? {
        val compressed = compressObjectRecursive(obj, depth = 0)
        val resultStr = compressed.toString()
        return if (resultStr.length <= MAX_RESULT_CHARS * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 通用 JSON 数组压缩
     */
    private fun compressJsonArray(array: JsonArray, toolName: String): String? {
        // 数组结果：保留前 MAX_SEARCH_RESULTS 项
        val compressed = JsonArray()
        for (i in 0 until minOf(array.size(), MAX_SEARCH_RESULTS)) {
            val item = array[i]
            if (item.isJsonObject) {
                compressed.add(compressObjectRecursive(item.asJsonObject, depth = 0))
            } else if (item.isJsonPrimitive && item.asString.length > MAX_CONTENT_CHARS) {
                compressed.add(JsonPrimitive(item.asString.take(MAX_CONTENT_CHARS) + "..."))
            } else {
                compressed.add(item)
            }
        }

        if (array.size() > MAX_SEARCH_RESULTS) {
            compressed.add(JsonPrimitive("...还有 ${array.size() - MAX_SEARCH_RESULTS} 项已省略"))
        }

        val resultStr = compressed.toString()
        return if (resultStr.length <= MAX_RESULT_CHARS * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 递归压缩 JSON 对象
     */
    private fun compressObjectRecursive(obj: JsonObject, depth: Int): JsonObject {
        val result = JsonObject()
        // 防止递归过深
        if (depth > 3) {
            result.addProperty("_summary", obj.keySet().joinToString(", "))
            return result
        }

        for ((key, value) in obj.entrySet()) {
            if (key in FIELDS_TO_REMOVE) continue

            when {
                value.isJsonObject -> result.add(key, compressObjectRecursive(value.asJsonObject, depth + 1))
                value.isJsonArray -> {
                    val arr = value.asJsonArray
                    if (arr.size() > MAX_SEARCH_RESULTS) {
                        val trimmed = JsonArray()
                        for (i in 0 until MAX_SEARCH_RESULTS) {
                            val item = arr[i]
                            if (item.isJsonObject) {
                                trimmed.add(compressObjectRecursive(item.asJsonObject, depth + 1))
                            } else {
                                trimmed.add(item)
                            }
                        }
                        trimmed.add(JsonPrimitive("...还有 ${arr.size() - MAX_SEARCH_RESULTS} 项"))
                        result.add(key, trimmed)
                    } else {
                        result.add(key, value)
                    }
                }
                value.isJsonPrimitive && value.asString.length > MAX_CONTENT_CHARS -> {
                    result.addProperty(key, value.asString.take(MAX_CONTENT_CHARS) + "...")
                }
                else -> result.add(key, value)
            }
        }

        return result
    }

    /**
     * 截断内容文本
     *
     * 尝试在句子边界截断，避免截断到句子中间
     */
    private fun truncateContent(content: String): String {
        if (content.length <= MAX_CONTENT_CHARS) return content

        val truncated = content.take(MAX_CONTENT_CHARS)
        // 尝试在最后一个句号/换行处截断
        val lastSentenceEnd = truncated.lastIndexOfAny(charArrayOf('。', '！', '？', '.', '!', '?', '\n'))
        return if (lastSentenceEnd > MAX_CONTENT_CHARS * 2 / 3) {
            truncated.take(lastSentenceEnd + 1) + "..."
        } else {
            "$truncated..."
        }
    }

    /**
     * 非 JSON 文本兜底截断
     */
    private fun truncatePlainText(text: String): String {
        if (text.length <= MAX_RESULT_CHARS) return text
        return text.take(MAX_RESULT_CHARS) + "\n...（结果已截断，原始长度=${text.length}字符）"
    }
}
