package com.example.chat.core.chat.split

import com.example.chat.core.chat.SentenceSplitter
import com.example.chat.ui.chat.adapter.MarkdownPreprocessor

/**
 * 默认分句策略：保护 markdown 原子块完整性，再对剩余纯文本按标点 + 配对符号分句。
 *
 * 处理流程：
 * 1. **占位阶段**：用 sentinel 把所有 md 原子块（fenced code / 块级 LaTeX /
 *    列表项 / 标题 / 引用 / 表格 / 水平线）整段抽出，其余部分送入标点切句。
 * 2. **标点切句阶段**：仅对占位剥离后的纯文本调用 [SentenceSplitter]，
 *    与重构前的标点切句行为 1:1 保持一致。
 * 3. **重组阶段**：按出现顺序把占位回填到 [SentenceUnit] 列表。
 * 4. **超长保护**：单个 [SentenceUnit.MarkdownBlock] 超过 [maxAtomicChars]
 *    时按行/段二次拆为多个同 kind 块。
 */
class MarkdownAwareSplitStrategy(
    private val maxAtomicChars: Int = DEFAULT_MAX_ATOMIC_CHARS,
) : SentenceSplitStrategy {

    companion object {
        const val DEFAULT_MAX_ATOMIC_CHARS = 2000

        // 占位符格式：\u0000MDSB{index}\u0000，避免与任何标点/字符冲突
        private const val PLACEHOLDER_PREFIX = "\u0000MDSB"
        private const val PLACEHOLDER_SUFFIX = "\u0000"
        private val PLACEHOLDER_REGEX = Regex("""\u0000MDSB(\d+)\u0000""")

        // 标题行：1~6 个 # 开头 + 至少一个空白 + 非空内容
        private val HEADING_LINE = Regex("""^#{1,6}\s+\S.*$""")

        // 列表项：可选前导空白 + (- / * / + / 数字.) + 至少一个空白
        private val LIST_ITEM_LINE = Regex("""^(\s*)([-*+]|\d+\.)\s+""")

        // 引用块：以 > 开头（可有前导空白）
        private val BLOCKQUOTE_LINE = Regex("""^\s*>\s?.*$""")
    }

    override fun split(text: String): List<SentenceUnit> {
        if (text.isBlank()) return emptyList()

        // 1. 提取 md 原子块
        val blocks = extractBlocks(text)

        // 2. 占位剥离
        val masked = StringBuilder(text)
        for (i in blocks.indices.reversed()) {
            val block = blocks[i]
            masked.replace(block.start, block.end, "$PLACEHOLDER_PREFIX$i$PLACEHOLDER_SUFFIX")
        }

        // 3. 对占位后的纯文本做标点切句（行为与 SentenceSplitter 一致）
        val segments = SentenceSplitter.split(masked.toString())

        // 4. 重组：把占位回填为 SentenceUnit
        val result = mutableListOf<SentenceUnit>()
        for (segment in segments) {
            expandSegment(segment, blocks, result)
        }
        return result
    }

    /**
     * 把单个切句片段展开为 SentenceUnit 序列。
     * 片段中可能含有 0..N 个占位符，占位符之间是普通文本。
     */
    private fun expandSegment(
        segment: String,
        blocks: List<ExtractedBlock>,
        result: MutableList<SentenceUnit>,
    ) {
        var current = StringBuilder()
        var cursor = 0

        while (cursor < segment.length) {
            val match = PLACEHOLDER_REGEX.find(segment, cursor) ?: break
            // 占位符前的文本
            if (match.range.first > cursor) {
                current.append(segment, cursor, match.range.first)
            }
            // 把累积文本 flush 为 Text unit
            if (current.isNotEmpty()) {
                result.add(SentenceUnit.Text(current.toString()))
                current = StringBuilder()
            }
            // 占位符回填为 MarkdownBlock（必要时按行拆）
            val idx = match.groupValues[1].toInt()
            val block = blocks[idx]
            result.addAll(splitIfTooLong(block.content, block.kind))
            cursor = match.range.last + 1
        }
        // 收尾的文本
        if (cursor < segment.length) {
            current.append(segment, cursor, segment.length)
        }
        if (current.isNotEmpty()) {
            result.add(SentenceUnit.Text(current.toString()))
        }
    }

    /** 单个原子块超长时，按行/段二次拆为多个同 kind 块 */
    private fun splitIfTooLong(content: String, kind: SentenceUnit.BlockKind): List<SentenceUnit> {
        if (content.length <= maxAtomicChars) {
            return listOf(SentenceUnit.MarkdownBlock(content, kind))
        }
        val lines = content.split('\n')
        val result = mutableListOf<SentenceUnit>()
        val buffer = StringBuilder()
        for (line in lines) {
            val projected = buffer.length + (if (buffer.isNotEmpty()) 1 else 0) + line.length
            if (projected > maxAtomicChars && buffer.isNotEmpty()) {
                result.add(SentenceUnit.MarkdownBlock(buffer.toString(), kind))
                buffer.clear()
            }
            if (buffer.isNotEmpty()) buffer.append('\n')
            buffer.append(line)
        }
        if (buffer.isNotEmpty()) {
            result.add(SentenceUnit.MarkdownBlock(buffer.toString(), kind))
        }
        return result
    }

    // ============================================================
    // 原子块提取
    // ============================================================

    private data class ExtractedBlock(
        val start: Int,
        val end: Int,           // exclusive
        val content: String,
        val kind: SentenceUnit.BlockKind,
    )

    private fun extractBlocks(text: String): List<ExtractedBlock> {
        // 先提取 fenced code + block LaTeX（基于 MarkdownPreprocessor 共享正则）
        val inlineMatches = mutableListOf<ExtractedBlock>()
        val occupied = mutableListOf<IntRange>()

        fun add(start: Int, endExclusive: Int, content: String, kind: SentenceUnit.BlockKind) {
            val end = endExclusive - 1
            if (start > end) return
            if (occupied.any { start <= it.last && end >= it.first }) return
            inlineMatches.add(ExtractedBlock(start, endExclusive, content, kind))
            occupied.add(start..end)
        }

        MarkdownPreprocessor.FENCED_CODE.findAll(text).forEach { m ->
            add(m.range.first, m.range.last + 1, m.value, SentenceUnit.BlockKind.FENCED_CODE)
        }
        MarkdownPreprocessor.BLOCK_LATEX.findAll(text).forEach { m ->
            add(m.range.first, m.range.last + 1, m.value, SentenceUnit.BlockKind.BLOCK_LATEX)
        }

        // 再提取行级原子块（heading / list / blockquote / table / hr）
        val lineMatches = extractLineBlocks(text, occupied)

        return (inlineMatches + lineMatches).sortedBy { it.start }
    }

    private fun extractLineBlocks(
        text: String,
        occupied: List<IntRange>,
    ): List<ExtractedBlock> {
        val matches = mutableListOf<ExtractedBlock>()
        val lines = text.split('\n')
        val occupiedSet = buildOccupiedSet(text, occupied)

        var pos = 0
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val lineStart = pos
            val lineEndExclusive = pos + line.length
            val isOccupied = (lineStart until lineEndExclusive).any { j ->
                j < occupiedSet.size && occupiedSet[j]
            }

            if (!isOccupied && line.isNotEmpty()) {
                // 标题：单行即成块
                if (HEADING_LINE.matches(line)) {
                    matches.add(
                        ExtractedBlock(
                            lineStart,
                            lineEndExclusive,
                            line,
                            SentenceUnit.BlockKind.HEADING,
                        )
                    )
                }
                // 列表项：连续多行（同列表项或缩进延续）作为一个块
                else if (LIST_ITEM_LINE.containsMatchIn(line)) {
                    val endIdx = extendListBlock(lines, i)
                    val blockEnd = blockEndExclusive(lines, i, endIdx, pos)
                    val content = lines.subList(i, endIdx + 1).joinToString("\n")
                    matches.add(
                        ExtractedBlock(
                            lineStart,
                            blockEnd,
                            content,
                            SentenceUnit.BlockKind.LIST_ITEM,
                        )
                    )
                    pos = blockEnd
                    i = endIdx + 1
                    continue
                }
                // 引用块：连续的 > 行
                else if (BLOCKQUOTE_LINE.matches(line)) {
                    val endIdx = extendBlockquoteBlock(lines, i)
                    val blockEnd = blockEndExclusive(lines, i, endIdx, pos)
                    val content = lines.subList(i, endIdx + 1).joinToString("\n")
                    matches.add(
                        ExtractedBlock(
                            lineStart,
                            blockEnd,
                            content,
                            SentenceUnit.BlockKind.BLOCKQUOTE,
                        )
                    )
                    pos = blockEnd
                    i = endIdx + 1
                    continue
                }
                // 表格：header 行 + separator 行 + 后续数据行
                else if (isTableStart(lines, i)) {
                    val endIdx = extendTableBlock(lines, i)
                    val blockEnd = blockEndExclusive(lines, i, endIdx, pos)
                    val content = lines.subList(i, endIdx + 1).joinToString("\n")
                    matches.add(
                        ExtractedBlock(
                            lineStart,
                            blockEnd,
                            content,
                            SentenceUnit.BlockKind.TABLE,
                        )
                    )
                    pos = blockEnd
                    i = endIdx + 1
                    continue
                }
                // 水平分割线：---、***、___ 等
                else if (MarkdownPreprocessor.HORIZONTAL_RULE.matches(line)) {
                    matches.add(
                        ExtractedBlock(
                            lineStart,
                            lineEndExclusive,
                            line,
                            SentenceUnit.BlockKind.HORIZONTAL_RULE,
                        )
                    )
                }
            }

            // 推进到下一行（+1 计入换行符）
            pos = lineEndExclusive + 1
            i++
        }
        return matches
    }

    private fun buildOccupiedSet(text: String, occupied: List<IntRange>): BooleanArray {
        val arr = BooleanArray(text.length)
        for (r in occupied) {
            val from = r.first.coerceAtLeast(0)
            val to = r.last.coerceAtMost(text.length - 1)
            for (j in from..to) arr[j] = true
        }
        return arr
    }

    /** 列表项延伸：遇到空行 / 非列表 / 非缩进行即停 */
    private fun extendListBlock(lines: List<String>, startIdx: Int): Int {
        var end = startIdx
        while (end + 1 < lines.size) {
            val next = lines[end + 1]
            if (next.isBlank()) break
            if (LIST_ITEM_LINE.containsMatchIn(next)) {
                end++
                continue
            }
            // 缩进延续行也属于当前列表项
            if (next.startsWith(" ") || next.startsWith("\t")) {
                end++
                continue
            }
            break
        }
        return end
    }

    /** 引用块延伸：连续的 > 行 */
    private fun extendBlockquoteBlock(lines: List<String>, startIdx: Int): Int {
        var end = startIdx
        while (end + 1 < lines.size) {
            val next = lines[end + 1]
            if (next.isBlank() || !BLOCKQUOTE_LINE.matches(next)) break
            end++
        }
        return end
    }

    /** 判断是否为表格起始：当前行含 | 且下一行是分隔行 */
    private fun isTableStart(lines: List<String>, idx: Int): Boolean {
        if (idx + 1 >= lines.size) return false
        val header = lines[idx].trim()
        val separator = lines[idx + 1].trim()
        return header.contains('|')
            && MarkdownPreprocessor.TABLE_SEPARATOR.matches(separator)
    }

    /** 表格延伸：从 header+separator 之后，连续的含 | 的非空行 */
    private fun extendTableBlock(lines: List<String>, startIdx: Int): Int {
        // 至少包含 header(idx) + separator(idx+1)
        var end = startIdx + 1
        while (end + 1 < lines.size) {
            val next = lines[end + 1].trim()
            if (next.isEmpty() || !next.contains('|')) break
            end++
        }
        return end
    }

    /**
     * 计算从 [startLine] 起到 [endLine] 止的字符区间终点（exclusive）。
     */
    private fun blockEndExclusive(
        lines: List<String>,
        startLine: Int,
        endLine: Int,
        pos: Int,
    ): Int {
        var p = pos
        for (k in startLine..endLine) {
            p += lines[k].length
            if (k < endLine) p += 1   // '\n'
        }
        return p
    }
}
