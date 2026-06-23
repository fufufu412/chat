package com.example.chat.core.response

/**
 * Markdown 格式净化器（确定性保障层）
 *
 * 在 [StructuredContentExtractor.restore] 之后、[com.example.chat.ui.chat.adapter.MarkdownPreprocessor.preprocess] 之前
 * 插入的一层确定性格式规范化。不依赖 LLM 行为，纯函数实现。
 *
 * 职责：
 * a) 删除结构化块前后的 `---` 分隔线（Markwon 隐藏分隔线但它的存在会破坏段落结构）
 * b) 确保结构化块（表格/代码块/公式）前后各有且仅有 1 个空行
 * c) 删除残留的 PUA 哨兵占位符（兜底；详见 StructuredContentExtractor 的哨兵设计）
 * d) 删除残留的摘要行（`[摘要: ...]` 泄漏兜底）
 * e) 合并相邻的多余空行段
 */
object MarkdownSanitizer {

    /** 水平分隔线：3 个及以上短横线（也兼容 *** 和 ___） */
    private val THEMATIC_BREAK = Regex("""(?m)^[ ]{0,3}[-*_][ ]{0,2}[-*_][ ]{0,2}[-*_][ \t]*$""")

    /**
     * 残留 PUA 哨兵清理正则：匹配哨兵包裹的数字（含 LLM 偶尔在数字两侧加空格的变体）。
     *
     * 必须与 StructuredContentExtractor.PLACEHOLDER_REGEX 保持兼容——这里独立维护
     * 一份是为了避免包间循环依赖。
     */
    private val LEAKED_PLACEHOLDER = Regex("""\s*\d{1,2}\s*""")

    /** 3 个及以上连续换行 → 折叠为 2 个（1 个空行） */
    private val EXCESS_NEWLINES = Regex("""\n{3,}""")

    /**
     * 对润色 + 回填后的 Markdown 文本做确定性格式净化。
     *
     * 执行顺序：
     * 1. 删除残留摘要行（优先级最高，避免方括号内容干扰后续正则）
     * 2. 删除残留占位符（避免后续正则误匹配占位符中的特殊字符）
     * 3. 删除结构化块前后的分隔线
     * 4. 确保结构化块前后有空行
     * 5. 折叠多余空行
     */
    fun sanitize(text: String): String {
        if (text.isBlank()) return text

        var working = text

        // 1. 删除残留摘要行
        working = removeLeakedSummaries(working)

        // 2. 删除残留占位符
        working = removeLeakedPlaceholders(working)

        // 3. 删除结构化块前后的分隔线
        working = removeThematicBreaksNearBlocks(working)

        // 4. 确保结构化块前后有空行
        working = ensureBlankLinesAroundBlocks(working)

        // 5. 折叠多余空行
        working = working.replace(EXCESS_NEWLINES, "\n\n").trim()

        return working
    }

    /**
     * 删除残留的摘要行字面量。
     *
     * restore() 会清理摘要行，但作为防御性兜底：
     * 如果 restore() 的正则未命中（如 LLM 改写了摘要行格式），
     * `[摘要: ...]` 可能泄漏给用户。
     */
    private fun removeLeakedSummaries(text: String): String {
        return StructuredContentExtractor.SUMMARY_LINE_REGEX.replace(text, "")
    }

    /**
     * 删除残留的 PUA 哨兵占位符。
     *
     * restore() 正常工作时不应有残留，但作为防御性兜底：
     * 如果 LLM 丢失占位符 + restore() 追加失败，PUA 哨兵可能泄漏。
     * 注意：哨兵是不可见字符，用户看不见，但保留在文本里会污染 Markdown 结构。
     */
    private fun removeLeakedPlaceholders(text: String): String {
        return LEAKED_PLACEHOLDER.replace(text, "")
    }

    /**
     * 删除结构化块（表格/代码块/公式）前后的水平分隔线。
     *
     * Markwon 配置了 thematicBreakHeight(0) 隐藏分隔线，但 `---` 的 `\n---\n`
     * 会破坏段落结构：表格前的 `---` 使 Markwon 把分隔线后的表格识别为同段落续接，
     * 导致表格塌成一行或代码块无法被识别。
     */
    private fun removeThematicBreaksNearBlocks(text: String): String {
        val lines = text.lines()
        val result = mutableListOf<String>()

        for (i in lines.indices) {
            val line = lines[i]
            val isThematicBreak = THEMATIC_BREAK.matches(line)

            if (isThematicBreak) {
                // 检查前一行或后一行是否是结构化块的开头
                val prevLine = result.lastOrNull()?.trim() ?: ""
                val nextLine = lines.getOrNull(i + 1)?.trim() ?: ""

                val nearBlock = isBlockStart(nextLine) || isBlockEnd(prevLine)
                if (nearBlock) {
                    // 跳过（删除）结构化块附近的分隔线
                    continue
                }
            }

            result.add(line)
        }

        return result.joinToString("\n")
    }

    /**
     * 确保结构化块前后各有且仅有 1 个空行。
     *
     * restore() 已经补了空行，但与 MarkdownPreprocessor 的空行折叠可能冲突。
     * 这里统一做一次最终保障：
     * - 结构化块前如果没有空行，补一个
     * - 结构化块后如果没有空行，补一个
     * - 不做多余操作（已有空行的不再追加）
     */
    private fun ensureBlankLinesAroundBlocks(text: String): String {
        val lines = text.lines()
        val result = mutableListOf<String>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]

            // 检测结构化块开头（仅识别块的起始行，不识别块内行）
            if (isBlockStartLine(lines, i)) {
                // 前面如果不是空行，补一个
                if (result.isNotEmpty() && result.last().isNotBlank()) {
                    result.add("")
                }
                result.add(line)

                // 找到这个结构化块的结尾
                val blockEnd = findBlockEnd(lines, i)
                for (j in (i + 1)..blockEnd) {
                    result.add(lines[j])
                }

                // 结构化块后面如果没有空行，补一个
                if (blockEnd < lines.size - 1 && lines[blockEnd + 1].isNotBlank()) {
                    result.add("")
                }

                i = blockEnd + 1
            } else {
                result.add(line)
                i++
            }
        }

        return result.joinToString("\n")
    }

    /**
     * 判断第 i 行是否是一个结构化块的起始行。
     *
     * 与 [isBlockStart] 的区别：
     * - 表格：只有前一行不是表格行时，当前行才是表格起始行
     * - 代码块/公式：直接用 [isBlockStart] 判断
     */
    private fun isBlockStartLine(lines: List<String>, i: Int): Boolean {
        val trimmed = lines[i].trim()
        // 围栏代码块：以 ``` 开头
        if (trimmed.startsWith("```")) return true
        // 块级公式：以 $$ 开头
        if (trimmed.startsWith("$$")) return true
        // 表格：以 | 开头，且前一行不是表格行（即这是表格的第一行）
        if (trimmed.startsWith("|")) {
            val prevTrimmed = if (i > 0) lines[i - 1].trim() else ""
            return !prevTrimmed.startsWith("|")
        }
        return false
    }

    /**
     * 判断一行是否是结构化块的开头。
     */
    private fun isBlockStart(trimmedLine: String): Boolean {
        // 表格行：以 | 开头
        if (trimmedLine.startsWith("|")) return true
        // 围栏代码块：以 ``` 开头
        if (trimmedLine.startsWith("```")) return true
        // 块级公式：以 $$ 开头
        if (trimmedLine.startsWith("$$")) return true
        return false
    }

    /**
     * 判断一行是否是结构化块的结尾（用于分隔线删除的上下文判断）。
     */
    private fun isBlockEnd(trimmedLine: String): Boolean {
        // 围栏代码块的结尾：以 ``` 结束（不含语言标识）
        if (trimmedLine == "```") return true
        // 块级公式结尾：以 $$ 结束
        if (trimmedLine == "$$") return true
        // 表格行的结尾：以 | 结尾
        if (trimmedLine.endsWith("|") && trimmedLine.startsWith("|")) return true
        return false
    }

    /**
     * 从 startIndex 开始，找到当前结构化块的结尾行索引。
     */
    private fun findBlockEnd(lines: List<String>, startIndex: Int): Int {
        val firstLine = lines[startIndex].trim()

        // 围栏代码块：找匹配的 ```
        if (firstLine.startsWith("```")) {
            for (i in (startIndex + 1) until lines.size) {
                if (lines[i].trim() == "```") return i
            }
            // 未闭合：到文件末尾
            return lines.size - 1
        }

        // 块级公式：找匹配的 $$
        if (firstLine.startsWith("$$")) {
            // 单行公式：$$ x = 1 $$ 在同一行闭合
            if (firstLine.endsWith("$$") && firstLine.length > 4) return startIndex
            // 多行公式
            for (i in (startIndex + 1) until lines.size) {
                if (lines[i].trim().endsWith("$$")) return i
            }
            return lines.size - 1
        }

        // 表格：连续以 | 开头的行
        var end = startIndex
        for (i in (startIndex + 1) until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("|") || trimmed.isEmpty()) {
                if (trimmed.startsWith("|")) end = i
                else break
            } else {
                break
            }
        }
        return end
    }
}
