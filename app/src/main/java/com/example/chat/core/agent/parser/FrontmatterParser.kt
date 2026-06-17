package com.example.chat.core.agent.parser

/**
 * YAML Frontmatter 解析器
 *
 * 从 markdown 文件中提取 `---` 分隔的 frontmatter 块，解析为结构化数据。
 * 支持：
 * - 顶层 key: value（字符串/整数/布尔）
 * - key: [a, b, c]（字符串列表）
 * - 嵌套块（缩进两格的 key: value，如 metadata: 块）
 *
 * 解析结果中嵌套块的键以 "parent.child" 形式展开，
 * 例如 `metadata.domain` 对应 frontmatter 中的：
 * ```yaml
 * metadata:
 *   domain: local
 * ```
 */
object FrontmatterParser {

    private const val FRONTMATTER_DELIMITER = "---"

    /**
     * 解析结果
     *
     * @property fields 所有解析出的字段（嵌套块以 "parent.child" 为键）
     * @property content frontmatter 之后的正文内容
     */
    data class Result(
        val fields: Map<String, Any>,
        val content: String
    )

    /**
     * 解析包含 frontmatter 的文本
     *
     * @param raw 原始文本（可含 BOM）
     * @return 解析结果；无 frontmatter 时 fields 为空 map，content 为原文（已去除 BOM）
     */
    fun parse(raw: String): Result {
        // 移除所有 BOM 字符（\uFEFF），防止出现在文件中间导致解析警告
        val clean = raw.replace("\uFEFF", "")
        if (!clean.trimStart().startsWith(FRONTMATTER_DELIMITER)) {
            return Result(fields = emptyMap(), content = clean)
        }

        val afterFirst = clean.substring(3).trimStart('\n', '\r')
        val endIndex = afterFirst.indexOf("\n$FRONTMATTER_DELIMITER")
        if (endIndex < 0) {
            return Result(fields = emptyMap(), content = clean)
        }

        val yamlBlock = afterFirst.substring(0, endIndex)
        val content = afterFirst.substring(endIndex + 4).trimStart('\n', '\r')
        val fields = parseYamlBlock(yamlBlock)

        return Result(fields = fields, content = content)
    }

    /**
     * 解析 YAML 块为扁平化的键值对
     *
     * 顶层键直接使用原名，嵌套块内的键以 "parent.child" 形式展开。
     *
     * 修复历史：之前重复 key 静默覆盖（后写者赢），SKILL.md 编辑冲突会
     * 静默丢字段。改为：检测到重复 key 时保留先出现的值并 Log.w 告警。
     */
    private fun parseYamlBlock(yaml: String): Map<String, Any> {
        val result = mutableMapOf<String, Any>()
        var currentPrefix = ""

        for (line in yaml.lines()) {
            // 注意：BOM 已在 parse 阶段全局清洗，此处无需额外处理
            val trimLine = line.trim()
            if (trimLine.isEmpty() || trimLine.startsWith("#")) continue

            val isIndented = line.startsWith("  ") || line.startsWith("\t")

            if (isIndented && currentPrefix.isNotEmpty()) {
                // 嵌套块内的行
                val colonIndex = trimLine.indexOf(':')
                if (colonIndex < 0) continue
                val key = trimLine.substring(0, colonIndex).trim()
                val value = trimLine.substring(colonIndex + 1).trim()
                putUnique(result, "$currentPrefix.$key", parseValue(value))
            } else {
                // 顶层行
                val colonIndex = trimLine.indexOf(':')
                if (colonIndex < 0) continue
                val key = trimLine.substring(0, colonIndex).trim()
                val value = trimLine.substring(colonIndex + 1).trim()

                if (value.isEmpty()) {
                    // 值为空 → 可能是嵌套块的开始
                    currentPrefix = key
                } else {
                    currentPrefix = ""
                    putUnique(result, key, parseValue(value))
                }
            }
        }

        return result
    }

    /**
     * 写入 map 时检测重复 key，保留先出现的值并 Log.w 告警。
     * 这是最小修改方案：避免破坏现有调用方（fieldsToMetadata 取首个值），
     * 同时给编辑者一个可见的告警以便排查。
     */
    private fun putUnique(map: MutableMap<String, Any>, key: String, value: Any) {
        if (map.containsKey(key)) {
            android.util.Log.w("FrontmatterParser", "YAML 重复 key「$key」已忽略新值（原值=${map[key]}, 新值=$value）")
            return
        }
        map[key] = value
    }

    /**
     * 解析单个值：字符串、整数、布尔、列表
     */
    private fun parseValue(value: String): Any {
        // 列表 [a, b, c]
        if (value.startsWith("[") && value.endsWith("]")) {
            return parseList(value)
        }
        // 布尔
        value.toBooleanStrictOrNull()?.let { return it }
        // 整数
        value.toIntOrNull()?.let { return it }
        // 字符串
        return value
    }

    /**
     * 解析 [a, b, c] 格式的列表
     */
    fun parseList(value: String): List<String> {
        val inner = value.trim().removeSurrounding("[", "]")
        if (inner.isBlank()) return emptyList()
        return inner.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }
}