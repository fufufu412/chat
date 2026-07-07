package com.example.chat.core.agent.infra

/**
 * 按内容类型做差异化摘要提取。
 *
 * 设计动机：
 * - 旧方案 buildSummary() 只做 text.take(maxChars) 硬截断，摘要质量差
 * - LLM 看到截断标记 → readFile 补全 → 同一份数据在上下文中出现两次（token 浪费）
 * - 不同内容类型的关键信息分布不同，需要差异化策略
 *
 * 对齐 Claude Code 的工具结果持久化策略：
 * - 阈值提高到 50K 后，大部分工具结果不再触发持久化
 * - 仅真正超限的输出才需要摘要，此时差异化摘要比 Claude Code 的简单 raw head 预览
 *   提供更好的信息密度（JSON 结构概览、表格表头+行数、代码签名、日志 ERROR 行等）
 * - 摘要质量高 → LLM 通常不需要 readFile → 省 token
 *
 * 内容类型检测优先级：JSON > 表格 > 代码 > 日志 > 通用
 * 每种类型的摘要策略：
 * - JSON：顶层 key + 数组长度 + 前几项预览
 * - 表格：表头 + 前 N 行 + 总行数
 * - 代码：import 区 + 函数/类签名 + 尾部
 * - 日志/命令输出：头部 + ERROR/WARNING 行 + 尾部
 * - 通用：头部 + 尾部
 */
object ContentSummarizer {

    /**
     * 内容格式枚举
     */
    enum class ContentFormat {
        JSON,       // JSON 对象或数组
        TABLE,      // Markdown/TSV 表格
        CODE,       // 源代码
        LOG,        // 日志/命令输出
        GENERAL     // 通用文本
    }

    /**
     * 检测内容格式
     */
    fun detectFormat(text: String): ContentFormat {
        val trimmed = text.trimStart()
        // JSON：以 { 或 [ 开头
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return ContentFormat.JSON
        }
        // 表格：多行且含 | 分隔符（至少 3 行含 |）
        val lines = text.lines()
        if (lines.size >= 3) {
            val pipeLines = lines.count { it.contains("|") && it.count { c -> c == '|' } >= 2 }
            if (pipeLines >= 3) return ContentFormat.TABLE
        }
        // 代码：含典型代码关键字
        if (detectCode(text)) return ContentFormat.CODE
        // 日志：多行 + 含日志级别关键词
        if (lines.size >= 5 && detectLog(text)) return ContentFormat.LOG
        return ContentFormat.GENERAL
    }

    /**
     * 按内容类型生成差异化摘要
     *
     * @param text 原始文本
     * @param maxChars 摘要最大字符数
     * @return 摘要文本
     */
    fun summarize(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val format = detectFormat(text)
        return when (format) {
            ContentFormat.JSON -> summarizeJson(text, maxChars)
            ContentFormat.TABLE -> summarizeTable(text, maxChars)
            ContentFormat.CODE -> summarizeCode(text, maxChars)
            ContentFormat.LOG -> summarizeLog(text, maxChars)
            ContentFormat.GENERAL -> summarizeGeneral(text, maxChars)
        }
    }

    // ─── JSON 摘要 ───

    /**
     * JSON 摘要策略：
     * - 对象：顶层 key 列表 + 每个 key 的类型/长度
     * - 数组：长度 + 前几项预览
     * - 预算控制：总摘要不超过 maxChars
     */
    private fun summarizeJson(text: String, maxChars: Int): String {
        val trimmed = text.trimStart()
        // 尝试提取 JSON 结构概要
        val overview = buildJsonOverview(trimmed)
        if (overview.length <= maxChars) return overview

        // 概要超限：回退到头部截断 + 结构提示
        val head = trimmed.take((maxChars * 0.7).toInt())
        return "$head\n…\n[JSON 数据已截断，共 ${text.length} 字符]"
    }

    /**
     * 构建 JSON 结构概要
     */
    private fun buildJsonOverview(text: String): String {
        val trimmed = text.trimStart()
        return try {
            if (trimmed.startsWith("{")) {
                buildJsonObjectOverview(trimmed)
            } else if (trimmed.startsWith("[")) {
                buildJsonArrayOverview(trimmed)
            } else {
                text.take(500)
            }
        } catch (_: Exception) {
            // 解析失败：回退到头部
            text.take(500)
        }
    }

    /**
     * JSON 对象概要：顶层 key + 类型/长度
     */
    private fun buildJsonObjectOverview(text: String): String {
        val sb = StringBuilder()
        sb.appendLine("{")
        // 提取顶层 key（简单正则，避免完整解析开销）
        val keyPattern = Regex("""\"([^"\\]+)\"\s*:\s*""")
        val matches = keyPattern.findAll(text.take(5000))
        val keys = matches.map { it.groupValues[1] }.distinct().toList()

        if (keys.isEmpty()) {
            // 没有提取到 key，回退到原始文本头部
            return text.take(500)
        }

        // 尝试提取每个 key 对应值的类型
        for ((index, key) in keys.withIndex()) {
            if (index > 0) sb.appendLine(",")
            val valueSnippet = extractJsonValueSnippet(text, key)
            sb.append("  \"$key\": $valueSnippet")
        }
        if (keys.size > 20) {
            sb.appendLine(",")
            sb.append("  … 共 ${keys.size} 个字段")
        }
        sb.appendLine()
        sb.append("}")
        sb.appendLine()
        sb.append("[JSON 对象，共 ${text.length} 字符，${keys.size} 个顶层字段]")
        return sb.toString()
    }

    /**
     * 提取 JSON 对象中某 key 对应值的简短描述
     */
    private fun extractJsonValueSnippet(text: String, key: String): String {
        val keyIndex = text.indexOf("\"$key\"")
        if (keyIndex < 0) return "…"
        val colonIndex = text.indexOf(':', keyIndex + key.length + 2)
        if (colonIndex < 0) return "…"
        val afterColon = text.substring(colonIndex + 1).trimStart()
        return when {
            afterColon.startsWith("\"") -> {
                // 字符串值：取前 30 字符
                val end = minOf(afterColon.indexOf('"', 1), 50)
                if (end > 1) "\"${afterColon.substring(1, end)}…\"" else "\"…\""
            }
            afterColon.startsWith("{") -> "{…}"  // 嵌套对象
            afterColon.startsWith("[") -> {
                // 数组：计算长度
                val arrayLen = estimateArrayLength(afterColon)
                "[…$arrayLen 项]"
            }
            afterColon.startsWith("true") || afterColon.startsWith("false") -> afterColon.take(5)
            afterColon.startsWith("null") -> "null"
            else -> {
                // 数字等
                val end = minOf(afterColon.indexOfFirst { it == ',' || it == '}' || it == '\n' }, 20)
                if (end > 0) afterColon.take(end) else afterColon.take(20)
            }
        }
    }

    /**
     * 估算 JSON 数组长度（不完整解析，只数顶层逗号）
     */
    private fun estimateArrayLength(text: String): Int {
        if (!text.startsWith("[")) return 0
        var depth = 0
        var count = 1  // 至少 1 个元素（如果数组非空）
        var i = 1
        while (i < text.length && text[i] != ']') {
            when (text[i]) {
                '[', '{' -> depth++
                ']', '}' -> depth--
                ',' -> if (depth == 0) count++
            }
            i++
        }
        // 检查是否为空数组
        val inner = text.substring(1, minOf(i, text.length)).trim()
        return if (inner.isEmpty()) 0 else count
    }

    /**
     * JSON 数组概要：长度 + 前几项
     */
    private fun buildJsonArrayOverview(text: String): String {
        val len = estimateArrayLength(text)
        val sb = StringBuilder()
        sb.appendLine("[共 $len 项]")
        // 提取前 2 项的预览
        val firstItemEnd = findArrayItemEnd(text, 0)
        if (firstItemEnd > 0) {
            val firstItem = text.substring(text.indexOf('[') + 1, firstItemEnd).trimStart()
            if (firstItem.isNotEmpty()) {
                sb.appendLine("首项: ${firstItem.take(200)}")
            }
        }
        sb.append("[JSON 数组，共 ${text.length} 字符，$len 项]")
        return sb.toString()
    }

    /**
     * 找到 JSON 数组中第 index 个元素的结束位置
     */
    private fun findArrayItemEnd(text: String, index: Int): Int {
        val start = text.indexOf('[')
        if (start < 0) return -1
        var depth = 0
        var itemIndex = 0
        var i = start + 1
        // 跳过前导空白
        while (i < text.length && text[i].isWhitespace()) i++
        val itemStart = i
        while (i < text.length) {
            when (text[i]) {
                '[', '{' -> depth++
                ']', '}' -> {
                    depth--
                    if (text[i] == ']' && depth < 0) return i
                }
                ',' -> {
                    if (depth == 0) {
                        if (itemIndex == index) return i
                        itemIndex++
                    }
                }
            }
            i++
        }
        return if (itemIndex == index) minOf(i, text.length) else -1
    }

    // ─── 表格摘要 ───

    /**
     * 表格摘要策略：
     * - 保留表头
     * - 保留前 5 行数据
     * - 显示总行数
     */
    private fun summarizeTable(text: String, maxChars: Int): String {
        val lines = text.lines()
        if (lines.size <= 10) {
            // 小表格直接保留
            return if (text.length <= maxChars) text else text.take(maxChars) + "\n…"
        }
        val sb = StringBuilder()
        // 表头（前 2 行：标题行 + 分隔行）
        val headerEnd = minOf(2, lines.size)
        for (i in 0 until headerEnd) {
            sb.appendLine(lines[i])
        }
        // 前 5 行数据
        val dataLines = minOf(5, lines.size - headerEnd)
        for (i in headerEnd until headerEnd + dataLines) {
            sb.appendLine(lines[i])
        }
        sb.appendLine("… (省略 ${lines.size - headerEnd - dataLines} 行)")
        sb.append("[表格数据，共 ${lines.size} 行，${text.length} 字符]")
        return if (sb.length <= maxChars) sb.toString() else sb.toString().take(maxChars) + "…"
    }

    // ─── 代码摘要 ───

    /**
     * 代码摘要策略：
     * - 保留头部（import/package/using 等 + 前 20 行）
     * - 保留函数/类签名行
     * - 保留尾部（闭合括号、返回值）
     */
    private fun summarizeCode(text: String, maxChars: Int): String {
        val lines = text.lines()
        if (lines.size <= 30) {
            return if (text.length <= maxChars) text else text.take(maxChars) + "\n…"
        }
        val sb = StringBuilder()
        // 头部：前 15 行（通常包含 import/package/注释/函数签名）
        val headLines = minOf(15, lines.size)
        for (i in 0 until headLines) {
            sb.appendLine(lines[i])
        }
        // 函数/类签名行（中间部分）
        val signaturePattern = Regex("""^\s*(fun |def |class |struct |impl |public |private |protected |static |async |export |func |type |interface |enum )""")
        val signatureLines = lines.drop(headLines).dropLast(10)
            .filter { signaturePattern.containsMatchIn(it) }
            .take(10)
        if (signatureLines.isNotEmpty()) {
            sb.appendLine("…")
            for (sig in signatureLines) {
                sb.appendLine(sig.trimEnd().take(120))
            }
        }
        // 尾部：最后 5 行
        sb.appendLine("…")
        val tailLines = minOf(5, lines.size)
        for (i in lines.size - tailLines until lines.size) {
            sb.appendLine(lines[i])
        }
        sb.append("[源代码，共 ${lines.size} 行，${text.length} 字符]")
        return if (sb.length <= maxChars) sb.toString() else sb.toString().take(maxChars) + "…"
    }

    // ─── 日志摘要 ───

    /**
     * 日志/命令输出摘要策略：
     * - 保留头部（命令回显、环境信息）
     * - 保留 ERROR/WARNING 行
     * - 保留尾部（最终状态、退出信息）
     */
    private fun summarizeLog(text: String, maxChars: Int): String {
        val lines = text.lines()
        if (lines.size <= 20) {
            return if (text.length <= maxChars) text else text.take(maxChars) + "\n…"
        }
        val sb = StringBuilder()
        // 头部：前 5 行
        val headCount = minOf(5, lines.size)
        for (i in 0 until headCount) {
            sb.appendLine(lines[i])
        }
        // ERROR/WARNING 行（最多 10 行）
        val errorPattern = Regex("""(?i)\b(ERROR|FAIL|WARN|WARNING|CRITICAL|FATAL|Exception|Traceback|Error:)""")
        val errorLines = lines.drop(headCount).dropLast(5)
            .filter { errorPattern.containsMatchIn(it) }
            .take(10)
        if (errorLines.isNotEmpty()) {
            sb.appendLine("…")
            for (line in errorLines) {
                sb.appendLine(line.take(200))
            }
        }
        // 尾部：最后 5 行
        sb.appendLine("…")
        val tailCount = minOf(5, lines.size)
        for (i in lines.size - tailCount until lines.size) {
            sb.appendLine(lines[i])
        }
        sb.append("[日志输出，共 ${lines.size} 行，${text.length} 字符]")
        return if (sb.length <= maxChars) sb.toString() else sb.toString().take(maxChars) + "…"
    }

    // ─── 通用摘要 ───

    /**
     * 通用摘要策略：头部 + 尾部
     * 头部占 60%（关键信息通常在前面），尾部占 40%（状态/错误信息在末尾）
     */
    private fun summarizeGeneral(text: String, maxChars: Int): String {
        val separatorBudget = 60  // 留给分隔标记
        val contentBudget = maxChars - separatorBudget
        val headBudget = (contentBudget * 0.6).toInt()
        val tailBudget = contentBudget - headBudget
        val head = text.take(headBudget)
        val tail = text.takeLast(tailBudget)
        return "$head\n…\n$tail\n[通用文本，共 ${text.length} 字符]"
    }

    // ─── 检测辅助 ───

    private fun detectCode(text: String): Boolean {
        val codeKeywords = listOf(
            "import ", "package ", "from .* import",
            "fun ", "def ", "class ", "func ", "fn ",
            "public ", "private ", "protected ",
            "return ", "void ", "const ", "let ", "var ",
            "#include", "using namespace"
        )
        val head = text.take(500)
        return codeKeywords.any { kw ->
            if (kw.contains(".*")) {
                Regex(kw).containsMatchIn(head)
            } else {
                head.contains(kw)
            }
        }
    }

    private fun detectLog(text: String): Boolean {
        val logKeywords = listOf("ERROR", "WARNING", "WARN", "INFO", "DEBUG", "FAIL", "Exception", "Traceback")
        val head = text.take(2000)
        return logKeywords.any { head.contains(it) }
    }
}
