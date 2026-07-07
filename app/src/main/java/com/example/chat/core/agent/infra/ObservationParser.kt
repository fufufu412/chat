package com.example.chat.core.agent.infra

/**
 * 工具结果协议解析器。
 *
 * 协议:`<output attr1="val1" attr2="val2">summary</output>`
 *
 * 设计原则:
 *  1. `parse(text)` 对任何输入都返回非 null(失败时降级为 freeform)
 *  2. 严格匹配:`matchEntire` 要求整个字符串以标签包裹,避免半截标签被误判
 *  3. 属性解析宽松:任何未声明属性都走默认值;非法值(如 truncate=abc)按 false 处理
 *  4. 纯函数,无副作用,可缓存
 */
object ObservationParser {

    /**
     * 严格匹配整段 `<output ...>...</output>` 标签(支持属性内含空格,内容可换行)
     *  - 起始标签后无换行
     *  - 内容非贪婪匹配至首个 `</output>`
     *  - 末尾允许尾随空白
     */
    private val STRUCTURED_OUTPUT_REGEX = Regex(
        """^<output\s+([^>]+)>([\s\S]*?)</output>\s*$""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** 属性提取:key="value"(value 不含双引号) */
    private val ATTR_REGEX = Regex("""(\w+)="([^"]*)"""")

    /**
     * 解析一段工具 observation。
     *
     * @return [ParsedObservation];非协议化文本返回 [ParsedObservation.freeform] 形式
     */
    fun parse(text: String): ParsedObservation {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return ParsedObservation.freeform(text)
        }
        val match = STRUCTURED_OUTPUT_REGEX.matchEntire(trimmed) ?: return ParsedObservation.freeform(text)
        val attrString = match.groupValues[1]
        val body = match.groupValues[2].trim()

        val attrs = parseAttrs(attrString)
        val status = attrs["status"]?.takeIf { it.isNotBlank() }
            ?: ParsedObservation.STATUS_OK
        val truncate = attrs["truncate"]?.toBoolean() ?: false
        val totalBytes = attrs["total"]?.removeSuffix("B")?.toLongOrNull() ?: 0L
        val path = attrs["path"]?.takeIf { it.isNotBlank() }
        val format = attrs["format"]?.takeIf { it.isNotBlank() }
        val error = attrs["error"]?.takeIf { it.isNotBlank() }

        return ParsedObservation(
            isStructured = true,
            raw = text,
            renderedForLlm = text,
            status = status,
            truncate = truncate,
            totalBytes = totalBytes,
            summary = body,
            artifactPath = path,
            artifactFormat = format,
            structured = emptyMap(),
            errorMessage = error,
        )
    }

    /**
     * 解析 `key1="v1" key2="v2"` 格式的属性串。
     *  - 同名属性后者覆盖前者
     *  - 空 Map 表示无属性
     */
    private fun parseAttrs(attrString: String): Map<String, String> {
        if (attrString.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        ATTR_REGEX.findAll(attrString).forEach { m ->
            val key = m.groupValues[1]
            val value = m.groupValues[2]
            result[key] = value
        }
        return result
    }

    /**
     * 快速判断:文本是否被协议化标签完整包裹(不做完整解析,O(n) 一次扫描)。
     * 用于 [ObservationUtils.isStructuredObservation] 等热路径。
     */
    fun looksStructured(text: String): Boolean {
        val t = text.trim()
        return t.startsWith("<output ") && t.endsWith("</output>")
    }
}
