package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.google.gson.JsonArray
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
 * 核心策略（不硬编码工具名或字段名）：
 * 1. 结构感知：解析 JSON 结构，自动识别并压缩大体积部分
 * 2. 数组裁剪：JSON 中任意数组超过 3 项时保留前 3 项
 * 3. 大字段截断：字符串值超过预算时截断，尝试在句子边界截断
 * 4. 嵌套压缩：MCP 协议格式 {"content":[{"type":"text","text":"{...}"}]}
 *    递归处理内层 JSON
 * 5. 图片省略：type=image 的内容替换 base64 为占位符
 * 6. 非 JSON 兜底：无法解析的纯文本按字符数截断
 *
 * 阈值动态计算（跟模型上下文窗口挂钩）：
 * - 总预算 = contextBudget（由 SubAgentTask.resolveContextBudget() 决定）
 * - 单次工具结果上限 = 总预算 × 5%（子代理通常 5~10 次调用，每次不超过 5%）
 * - 单条内容上限 = 单次结果上限 ÷ 3（预留顶层结构和元数据空间）
 * - 数组保留条数 = 固定 3（经验值，足够 LLM 理解搜索结果全貌）
 *
 * 设计原则：
 * - 只影响 messageHistory（LLM 可见的上下文）
 * - reActSteps / allToolCalls / partialOutputs 仍保留完整结果
 * - 不硬编码工具名或字段名，所有压缩基于 JSON 结构自动决策
 */
class McpToolResultCompressor(
    /** 子代理的上下文 token 预算（由 SubAgentTask.resolveContextBudget() 提供） */
    private val contextBudget: Int
) {
    companion object {
        private const val TAG = "McpResultCompressor"

        /**
         * 单次工具结果占上下文预算的比例
         *
         * 子代理通常执行 5~10 次工具调用，每次不超过 5%，
         * 10 次共 50%，剩余空间给 system prompt + assistant 消息 + 输出
         */
        private const val RESULT_BUDGET_RATIO = 0.05f

        /**
         * 单条内容占单次结果预算的比例
         *
         * 预留空间给顶层元数据（query、answer 等）和 JSON 结构开销
         */
        private const val CONTENT_BUDGET_RATIO = 0.33f

        /**
         * JSON 数组默认保留条数
         *
         * 3 条结果足够 LLM 理解搜索全貌，更多条仅增加 token 消耗
         */
        private const val DEFAULT_ARRAY_KEEP_COUNT = 3

        /**
         * token → 字符的换算系数（中文约 1 token ≈ 2 字符，混合内容取 2.5）
         */
        private const val CHARS_PER_TOKEN = 2.5f

        /** 兜底最小结果字符数（防止模型窗口极小时压缩过度） */
        private const val MIN_RESULT_CHARS = 2000

        /** 兜底最大结果字符数（防止模型窗口极大时单条结果过长） */
        private const val MAX_RESULT_CHARS_CAP = 50_000

        /** 兜底最小内容字符数 */
        private const val MIN_CONTENT_CHARS = 500

        /** 兜底最大内容字符数 */
        private const val MAX_CONTENT_CHARS_CAP = 10_000
    }

    /**
     * 单次工具结果的最大字符数（动态计算）
     *
     * = contextBudget(tokens) × RESULT_BUDGET_RATIO × CHARS_PER_TOKEN
     * 例如：100K 预算 → 100000 × 0.05 × 2.5 = 12500 字符
     *      8K 预算  → 8192 × 0.05 × 2.5 = 1024 → 兜底到 2000
     */
    val maxResultChars: Int = (contextBudget * RESULT_BUDGET_RATIO * CHARS_PER_TOKEN)
        .toInt()
        .coerceIn(MIN_RESULT_CHARS, MAX_RESULT_CHARS_CAP)

    /**
     * 单条内容字段的最大字符数（动态计算）
     *
     * = maxResultChars × CONTENT_BUDGET_RATIO
     */
    val maxContentChars: Int = (maxResultChars * CONTENT_BUDGET_RATIO)
        .toInt()
        .coerceIn(MIN_CONTENT_CHARS, MAX_CONTENT_CHARS_CAP)

    /**
     * JSON 数组保留条数
     */
    private val arrayKeepCount: Int = DEFAULT_ARRAY_KEEP_COUNT

    /**
     * 需要移除的字段模式（通用规则，不硬编码具体工具名）
     *
     * 规则：
     * - 以 "raw_" 开头的字段：原始数据（如 raw_content、raw_html），通常冗余且极长
     * - "images" / "image_urls"：图片 URL 列表，LLM 无法使用
     * - "follow_up_questions"：后续问题建议，不影响当前决策
     * - "score" / "relevance_score"：数值评分，LLM 不需要数值来判断相关性
     */
    private fun shouldRemoveField(key: String, value: com.google.gson.JsonElement): Boolean {
        // raw_ 前缀：原始数据，冗余
        if (key.startsWith("raw_")) return true
        // 图片字段：LLM 无法使用
        if (key == "images" || key == "image_urls") return true
        // 后续建议：不影响当前决策
        if (key == "follow_up_questions") return true
        // 数值评分：LLM 不需要
        if (key == "score" || key == "relevance_score") return true
        // 空值：省略
        if (value.isJsonNull) return true
        // 空数组/空对象：无信息量
        if (value.isJsonArray && value.asJsonArray.size() == 0) return true
        if (value.isJsonObject && value.asJsonObject.size() == 0) return true
        return false
    }

    /**
     * 压缩工具结果文本
     *
     * @param text 原始工具结果文本
     * @param toolName 工具名（仅用于日志，不影响压缩策略）
     * @return 压缩后的文本
     */
    fun compress(text: String, toolName: String): String {
        if (text.length <= maxResultChars) return text

        // 尝试 JSON 解析压缩
        val compressed = tryCompressJson(text, toolName)
        if (compressed != null) return compressed

        // 非 JSON 文本兜底：按字符数截断
        return truncatePlainText(text)
    }

    /**
     * 尝试将文本解析为 JSON 并智能压缩
     */
    private fun tryCompressJson(text: String, toolName: String): String? {
        return try {
            val json = JsonParser.parseString(text)
            when {
                json.isJsonObject -> compressJsonObject(json.asJsonObject, toolName)
                json.isJsonArray -> compressJsonArray(json.asJsonArray, toolName)
                else -> null
            }
        } catch (e: Exception) {
            Log.d(TAG, "JSON 解析失败，使用纯文本截断: ${e.message?.take(50)}")
            null
        }
    }

    /**
     * 压缩 JSON 对象
     *
     * 自动识别三种结构模式（不硬编码工具名）：
     * 1. MCP 协议格式：{"content": [...]} → 递归处理内层
     * 2. 带数组的结果集：存在含对象的数组 → 裁剪数组 + 过滤字段
     * 3. 通用对象：递归过滤 + 截断
     */
    private fun compressJsonObject(obj: JsonObject, toolName: String): String? {
        // 策略 1：MCP 协议格式 {"content": [{"type": "text", "text": "{...}"}]}
        val contentArray = obj.getAsJsonArray("content")
        if (contentArray != null) {
            return compressMcpContent(contentArray, toolName)
        }

        // 策略 2：自动检测包含对象数组的结果集
        // 不硬编码字段名，只要顶层有含对象的数组就触发裁剪
        val arrayField = findLargestObjectArray(obj)
        if (arrayField != null) {
            return compressResultsStyle(obj, arrayField.first, arrayField.second)
        }

        // 策略 3：通用 JSON 对象压缩
        return compressGenericObject(obj)
    }

    /**
     * 找到 JSON 对象中最大的"含对象的数组"字段
     *
     * 通用启发式：不硬编码字段名，自动检测哪个数组字段最占空间
     */
    private fun findLargestObjectArray(obj: JsonObject): Pair<String, JsonArray>? {
        var best: Pair<String, JsonArray>? = null
        var bestSize = 0

        for ((key, value) in obj.entrySet()) {
            if (!value.isJsonArray) continue
            val arr = value.asJsonArray
            // 至少包含 1 个对象元素（排除纯原语数组如 images: []）
            if (arr.size() > arrayKeepCount && arr.any { it.isJsonObject }) {
                val size = arr.toString().length
                if (size > bestSize) {
                    bestSize = size
                    best = key to arr
                }
            }
        }
        return best
    }

    /**
     * 压缩 MCP 协议格式的内容数组
     */
    private fun compressMcpContent(contentArray: JsonArray, toolName: String): String? {
        val compressedItems = JsonArray()

        for (item in contentArray) {
            if (!item.isJsonObject) continue
            val itemObj = item.asJsonObject
            val type = itemObj.get("type")?.asString

            when (type) {
                "text" -> {
                    val innerText = itemObj.get("text")?.asString ?: continue
                    // 内层文本可能是嵌套 JSON，递归处理
                    val compressedText = tryCompressJson(innerText, toolName) ?: truncatePlainText(innerText)

                    val compressedItem = JsonObject()
                    compressedItem.addProperty("type", "text")
                    compressedItem.addProperty("text", compressedText)
                    compressedItems.add(compressedItem)
                }
                "image" -> {
                    // 图片类型：保留 type 和 mimeType，移除 base64 data
                    val compressedItem = JsonObject()
                    compressedItem.addProperty("type", "image")
                    itemObj.get("mimeType")?.let { compressedItem.add("mimeType", it) }
                    compressedItem.addProperty("data", "[图片数据已省略]")
                    compressedItems.add(compressedItem)
                }
                else -> compressedItems.add(item)
            }
        }

        val result = JsonObject()
        result.add("content", compressedItems)

        val resultStr = result.toString()
        return if (resultStr.length <= maxResultChars * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 压缩带数组的结果集（通用，不硬编码字段名）
     *
     * 自动处理任何包含大型对象数组的 JSON 结果
     */
    private fun compressResultsStyle(
        parent: JsonObject,
        arrayFieldName: String,
        resultsArray: JsonArray
    ): String? {
        val result = JsonObject()

        // 处理顶层字段
        for ((key, value) in parent.entrySet()) {
            if (key == arrayFieldName) continue  // 数组字段单独处理
            if (shouldRemoveField(key, value)) continue

            when {
                // answer 类摘要字段：高价值，截断后保留
                key == "answer" && value.isJsonPrimitive -> {
                    val text = value.asString
                    if (text.isNotBlank() && text != "null") {
                        result.addProperty("answer", truncateContent(text))
                    }
                }
                // 短原语值直接保留
                value.isJsonPrimitive && value.asString.length <= maxContentChars -> {
                    result.add(key, value)
                }
                // 数字/布尔值保留
                value.isJsonPrimitive && (value.asJsonPrimitive.isBoolean || value.asJsonPrimitive.isNumber) -> {
                    result.add(key, value)
                }
                // 其他类型（长字符串、对象、小数组）按大小决定
                value.toString().length <= maxContentChars -> result.add(key, value)
            }
        }

        // 裁剪数组：保留前 N 项
        val compressedResults = JsonArray()
        for (i in 0 until minOf(resultsArray.size(), arrayKeepCount)) {
            val item = resultsArray[i]
            if (item.isJsonObject) {
                compressedResults.add(compressObjectItem(item.asJsonObject))
            } else {
                compressedResults.add(item)
            }
        }

        if (resultsArray.size() > arrayKeepCount) {
            val ellipsis = JsonObject()
            ellipsis.addProperty("_note", "还有 ${resultsArray.size() - arrayKeepCount} 条结果已省略")
            compressedResults.add(ellipsis)
        }

        result.add(arrayFieldName, compressedResults)

        val resultStr = result.toString()
        return if (resultStr.length <= maxResultChars * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 压缩数组中的单个对象项
     *
     * 通用策略：过滤无用字段 + 截断长字符串
     */
    private fun compressObjectItem(item: JsonObject): JsonObject {
        val result = JsonObject()

        for ((key, value) in item.entrySet()) {
            if (shouldRemoveField(key, value)) continue

            when {
                // 短原语值（title、url 等）直接保留
                value.isJsonPrimitive && value.asString.length <= 200 -> result.add(key, value)

                // 数字/布尔值保留
                value.isJsonPrimitive && (value.asJsonPrimitive.isBoolean || value.asJsonPrimitive.isNumber) -> {
                    result.add(key, value)
                }

                // 长字符串（content 等）截断
                value.isJsonPrimitive -> {
                    result.addProperty(key, truncateContent(value.asString))
                }

                // 小对象/小数组保留（如 metadata）
                value.toString().length <= 200 -> result.add(key, value)

                // 大对象/大数组省略（太占空间且通常不关键）
                // 但记录字段名，让 LLM 知道有哪些数据可用
                else -> result.addProperty(key, "[${value.javaClass.simpleName}，${value.toString().length}字符]")
            }
        }

        return result
    }

    /**
     * 通用 JSON 对象压缩
     */
    private fun compressGenericObject(obj: JsonObject): String? {
        val compressed = compressObjectRecursive(obj, depth = 0)
        val resultStr = compressed.toString()
        return if (resultStr.length <= maxResultChars * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 通用 JSON 数组压缩
     */
    private fun compressJsonArray(array: JsonArray, toolName: String): String? {
        val compressed = JsonArray()
        for (i in 0 until minOf(array.size(), arrayKeepCount)) {
            val item = array[i]
            when {
                item.isJsonObject -> compressed.add(compressObjectRecursive(item.asJsonObject, depth = 0))
                item.isJsonPrimitive && item.asString.length > maxContentChars ->
                    compressed.add(JsonPrimitive(item.asString.take(maxContentChars) + "..."))
                else -> compressed.add(item)
            }
        }

        if (array.size() > arrayKeepCount) {
            compressed.add(JsonPrimitive("...还有 ${array.size() - arrayKeepCount} 项已省略"))
        }

        val resultStr = compressed.toString()
        return if (resultStr.length <= maxResultChars * 2) resultStr else truncatePlainText(resultStr)
    }

    /**
     * 递归压缩 JSON 对象
     */
    private fun compressObjectRecursive(obj: JsonObject, depth: Int): JsonObject {
        val result = JsonObject()
        if (depth > 3) {
            result.addProperty("_summary", obj.keySet().joinToString(", "))
            return result
        }

        for ((key, value) in obj.entrySet()) {
            if (shouldRemoveField(key, value)) continue

            when {
                value.isJsonObject -> result.add(key, compressObjectRecursive(value.asJsonObject, depth + 1))
                value.isJsonArray -> {
                    val arr = value.asJsonArray
                    if (arr.size() > arrayKeepCount) {
                        val trimmed = JsonArray()
                        for (i in 0 until arrayKeepCount) {
                            val arrItem = arr[i]
                            if (arrItem.isJsonObject) {
                                trimmed.add(compressObjectRecursive(arrItem.asJsonObject, depth + 1))
                            } else {
                                trimmed.add(arrItem)
                            }
                        }
                        trimmed.add(JsonPrimitive("...还有 ${arr.size() - arrayKeepCount} 项"))
                        result.add(key, trimmed)
                    } else {
                        result.add(key, value)
                    }
                }
                value.isJsonPrimitive && value.asString.length > maxContentChars -> {
                    result.addProperty(key, value.asString.take(maxContentChars) + "...")
                }
                else -> result.add(key, value)
            }
        }

        return result
    }

    /**
     * 截断内容文本，尝试在句子边界截断
     */
    private fun truncateContent(content: String): String {
        if (content.length <= maxContentChars) return content

        val truncated = content.take(maxContentChars)
        val lastSentenceEnd = truncated.lastIndexOfAny(charArrayOf('。', '！', '？', '.', '!', '?', '\n'))
        return if (lastSentenceEnd > maxContentChars * 2 / 3) {
            truncated.take(lastSentenceEnd + 1) + "..."
        } else {
            "$truncated..."
        }
    }

    /**
     * 非 JSON 文本兜底截断
     */
    private fun truncatePlainText(text: String): String {
        if (text.length <= maxResultChars) return text
        return text.take(maxResultChars) + "\n...（结果已截断，原始长度=${text.length}字符）"
    }
}
