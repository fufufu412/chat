package com.example.chat.core.agent.artifact

import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON → Markdown 转换器(产物卡片展示用)。
 *
 * 设计目标:让 `filesDir/scripts-output/` 下的 JSON 产物在聊天界面里可读,
 * 而不是被高亮成一坨带缩进的 JSON 文本。
 *
 * 渲染约定(表格优先):
 *  - flat object / 同构 array(每个元素 keys 相同) → markdown table
 *  - nested object → 递归,每个 key 一个 heading,值为子 object/array 时下钻
 *  - 异构 array → numbered list,每个元素走相同的转换
 *  - 标量(string/number/boolean/null) → 单行文本
 *  - 深度 > [MAX_DEPTH] → 退化为 raw key-value 缩进列表,避免 heading 爆炸
 *
 * 失败容错:任何解析失败 → 返回原始文本,让上游 fallback 到 JSON 高亮路径。
 */
object JsonToMarkdownConverter {

    /** 嵌套深度上限,超过后退化为缩进列表(防止 heading 嵌套过深) */
    private const val MAX_DEPTH = 3

    /**
     * 把 JSON 字符串转成 Markdown。
     *
     * @param json 标准 JSON 文本
     * @return Markdown 字符串;解析失败时返回原文本
     */
    fun toMarkdown(json: String): String {
        if (json.isBlank()) return json
        return try {
            val trimmed = json.trim()
            val parsed: Any = when {
                trimmed.startsWith("{") -> JSONObject(trimmed)
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> return json // 不是 object/array,原样返回
            }
            val sb = StringBuilder()
            renderValue(sb, parsed, key = null, depth = 0)
            sb.toString().trimEnd()
        } catch (e: Exception) {
            // 解析失败 → 降级返回原始文本,上游会走 JSON 高亮路径
            json
        }
    }

    /**
     * 渲染任意 JSON 值:
     *  - object/array → 走对应分支
     *  - 标量 → 写入一行
     *
     * @param key 父 object 的 key(用于嵌套时的 heading);顶层为 null
     * @param depth 当前递归深度(0 = 顶层)
     */
    private fun renderValue(sb: StringBuilder, value: Any, key: String?, depth: Int) {
        when (value) {
            is JSONObject -> renderObject(sb, value, key, depth)
            is JSONArray -> renderArray(sb, value, key, depth)
            JSONObject.NULL -> appendScalar(sb, key, "null")
            else -> appendScalar(sb, key, value.toString())
        }
    }

    private fun renderObject(sb: StringBuilder, obj: JSONObject, key: String?, depth: Int) {
        // key 存在且非顶层 → 写 heading
        if (key != null) appendHeading(sb, key, depth)

        if (depth >= MAX_DEPTH) {
            // 深度上限:退化为 raw key-value 缩进列表
            renderFlatAsBullets(sb, obj, depth)
            return
        }

        val keys = obj.keys().asSequence().toList()
        // 单字段/扁平 + 全标量值 → table
        if (keys.isNotEmpty() && keys.all { isScalar(obj.get(it)) }) {
            renderFlatAsTable(sb, keys, obj)
        } else {
            // 嵌套/混合:每个 key 一段
            for (k in keys) {
                renderValue(sb, obj.get(k), k, depth + 1)
            }
        }
    }

    private fun renderArray(sb: StringBuilder, arr: JSONArray, key: String?, depth: Int) {
        if (key != null) {
            val title = if (arr.length() == 1) "$key (1 项)" else "$key (${arr.length()} 项)"
            appendHeading(sb, title, depth)
        }

        if (arr.length() == 0) {
            sb.appendLine("_(空数组)_")
            sb.appendLine()
            return
        }

        if (depth >= MAX_DEPTH) {
            // 深度上限:逐项 bullet
            for (i in 0 until arr.length()) {
                renderArrayItemAsBullet(sb, arr.get(i), i, depth)
            }
            return
        }

        // 同构 object array(每个元素是 object 且 keys 相同)→ table
        if (arr.length() > 0 && isHomogeneousObjectArray(arr)) {
            renderHomogeneousObjectArrayAsTable(sb, arr)
        } else {
            // 异构 / 标量 array → numbered list
            for (i in 0 until arr.length()) {
                renderArrayItem(sb, arr.get(i), i, depth)
            }
        }
    }

    /**
     * 数组里的每个元素:
     *  - object → 子 block(heading 或子表)
     *  - 标量 → bullet 一行
     */
    private fun renderArrayItem(sb: StringBuilder, item: Any, index: Int, depth: Int) {
        if (isScalar(item)) {
            sb.appendLine("- ${item}")
        } else {
            // numbered heading for object / nested array
            val title = "项 ${index + 1}"
            appendHeading(sb, title, depth)
            renderValue(sb, item, key = null, depth = depth)
        }
    }

    private fun renderArrayItemAsBullet(sb: StringBuilder, item: Any, index: Int, depth: Int) {
        if (isScalar(item)) {
            sb.appendLine("- ${item}")
        } else {
            sb.appendLine("- 项 ${index + 1}:")
            renderValue(sb, item, key = null, depth = depth + 1)
        }
    }

    /**
     * 扁平 object → 2 列表格(字段 | 值)
     */
    private fun renderFlatAsTable(sb: StringBuilder, keys: List<String>, obj: JSONObject) {
        if (keys.isEmpty()) {
            sb.appendLine("_(空对象)_")
            sb.appendLine()
            return
        }
        val rows = keys.map { k -> listOf(k, formatScalar(obj.get(k))) }
        appendTable(sb, listOf("字段", "值"), rows)
    }

    /**
     * 同构 object array → 表格
     */
    private fun renderHomogeneousObjectArrayAsTable(sb: StringBuilder, arr: JSONArray) {
        val first = arr.getJSONObject(0)
        val keys = first.keys().asSequence().toList()
        if (keys.isEmpty()) {
            // 全是空 object,退化为 numbered list
            for (i in 0 until arr.length()) {
                renderArrayItem(sb, arr.get(i), i, 0)
            }
            return
        }
        val rows = (0 until arr.length()).map { i ->
            val item = arr.getJSONObject(i)
            keys.map { k -> formatScalar(item.opt(k)) }
        }
        appendTable(sb, keys, rows)
    }

    /**
     * 深度上限 fallback:每个 key 一行缩进
     */
    private fun renderFlatAsBullets(sb: StringBuilder, obj: JSONObject, depth: Int) {
        val indent = "  ".repeat(depth)
        val keys = obj.keys().asSequence().toList()
        for (k in keys) {
            val v = obj.get(k)
            if (isScalar(v)) {
                sb.appendLine("$indent- **$k**: ${formatScalar(v)}")
            } else {
                // 强嵌套值,只打一句提示,不再递归
                sb.appendLine("$indent- **$k**: _(嵌套过深,已省略)_")
            }
        }
        sb.appendLine()
    }

    // ── helpers ──

    private fun appendHeading(sb: StringBuilder, text: String, depth: Int) {
        // 深度越深,heading 越少(##, ###, ####),Markdown 渲染时仍能区分层级
        val level = (depth + 2).coerceIn(2, 6)
        sb.appendLine("${"#".repeat(level)} $text")
        sb.appendLine()
    }

    private fun appendScalar(sb: StringBuilder, key: String?, value: String) {
        if (key == null) {
            sb.appendLine(value)
        } else {
            sb.appendLine("- **$key**: $value")
        }
        sb.appendLine()
    }

    private fun formatScalar(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is String -> value
        else -> value.toString()
    }

    private fun isScalar(value: Any?): Boolean {
        return value == null || value == JSONObject.NULL ||
            value is String || value is Number || value is Boolean
    }

    /**
     * 判断 array 是否为"同构 object array":
     *  - 全部元素是 JSONObject
     *  - 所有元素的 keys 集合相同(顺序不要求)
     */
    private fun isHomogeneousObjectArray(arr: JSONArray): Boolean {
        if (arr.length() == 0) return false
        val firstKeys: Set<String> = runCatching {
            arr.getJSONObject(0).keys().asSequence().toSet()
        }.getOrElse { return false }
        if (firstKeys.isEmpty()) return false
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: return false
            if (item !is JSONObject) return false
            val keys = item.keys().asSequence().toSet()
            if (keys != firstKeys) return false
        }
        return true
    }

    /**
     * 通用表格生成器。Markdown table 的列数对齐,值里含 `|` 时转义。
     */
    private fun appendTable(
        sb: StringBuilder,
        headers: List<String>,
        rows: List<List<String>>
    ) {
        if (rows.isEmpty()) return

        val allRows = listOf(headers.map { escapeTableCell(it) }) +
            rows.map { row -> row.map { escapeTableCell(it) } }
        val colCount = headers.size
        val widths = IntArray(colCount) { col ->
            allRows.maxOf { row -> row.getOrNull(col)?.length ?: 0 }
        }

        fun renderRow(values: List<String>) {
            sb.append("|")
            for (c in 0 until colCount) {
                val v = values.getOrNull(c)?.padEnd(widths[c], ' ') ?: ""
                sb.append(" $v |")
            }
            sb.appendLine()
        }

        renderRow(headers)
        // 分隔行
        sb.append("|")
        for (c in 0 until colCount) {
            sb.append(" ${"-".repeat(widths[c])} |")
        }
        sb.appendLine()
        for (row in rows) renderRow(row.map { escapeTableCell(it) })
        sb.appendLine()
    }

    /** Markdown table cell 转义:`|` 和换行 */
    private fun escapeTableCell(value: String): String =
        value.replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\n", " ")
            .replace("\r", " ")
}
