package com.example.chat.core.chat

/**
 * Bot 回复分段工具：把一段 Markdown 文本拆成「Markdown 块」+「按标点切的纯文本句子」两类段。
 *
 * 规则：
 * 1. 结构优先：先识别 Markdown 块（围栏代码、表格、长列表、引用、标题），整块视为一段，
 *    不对其内部做标点拆分（防止表格 / 代码被切碎）。
 * 2. 块外纯文本：按句末标点 `。！？.!?` 与双换行拆句；分号 `；`、省略号 `…`、逗号顿号
 *    `，、：` 不拆。
 *
 * 设计为纯函数，便于单元测试，不持有状态。
 */
object SentenceSplitter {

    /** 句末标点：拆点。注意分号 `；` 和省略号 `…` 不在内（按需求要求）。 */
    private val SENTENCE_TERMINATORS = setOf('。', '！', '？', '.', '!', '?')

    /** 围栏式代码块：```lang\n...\n``` */
    private val CODE_FENCE_REGEX = Regex("""(?ms)^```[a-zA-Z0-9_+\-]*\n.*?\n```\s*$""")

    /** 表格：连续 ≥2 行 `|...|` */
    private val TABLE_BLOCK_REGEX = Regex("""(?m)(^\s*\|.*\|\s*$\n?){2,}""")

    /** 长列表：连续 ≥3 行 `- ` / `* ` / `数字.` */
    private val LIST_BLOCK_REGEX = Regex("""(?m)(^\s{0,3}([-*]|\d+\.)\s.+$\n?){3,}""")

    /** 引用块：连续 ≥1 行 `> ` */
    private val QUOTE_BLOCK_REGEX = Regex("""(?m)(^\s*>.*$\n?)+""")

    /** 标题行：单行 `#`/`##`/`###` 等 */
    private val HEADING_REGEX = Regex("""(?m)^\s{0,3}#{1,6}\s+.+$""")

    /**
     * 拆分文本为有序段落列表。
     *
     * - 输入为空 / 全空白 → 返回空列表
     * - 不含 Markdown 块 / 终止标点的纯短句 → 返回原文单段
     */
    fun split(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        // Phase 1：标记所有 Markdown 块的字符区间
        val blockRanges = collectMarkdownBlockRanges(text)

        // Phase 2：以块区间为隔板，块外的纯文本按句末标点切
        val segments = mutableListOf<String>()
        var cursor = 0
        for (range in blockRanges) {
            if (range.first > cursor) {
                splitPlainText(text.substring(cursor, range.first)).forEach { seg ->
                    if (seg.isNotBlank()) segments.add(seg.trim())
                }
            }
            // 块本身整段保留（不做标点切分）
            val block = text.substring(range.first, range.last + 1).trim()
            if (block.isNotBlank()) segments.add(block)
            cursor = range.last + 1
        }
        if (cursor < text.length) {
            splitPlainText(text.substring(cursor)).forEach { seg ->
                if (seg.isNotBlank()) segments.add(seg.trim())
            }
        }

        return segments
    }

    /**
     * 收集所有 Markdown 块的字符区间。
     * 多类规则可能重叠（如表格行也被列表正则匹配）：用区间合并避免交叉切分。
     */
    private fun collectMarkdownBlockRanges(text: String): List<IntRange> {
        val raw = mutableListOf<IntRange>()
        sequenceOf(
            CODE_FENCE_REGEX, TABLE_BLOCK_REGEX, LIST_BLOCK_REGEX, QUOTE_BLOCK_REGEX, HEADING_REGEX
        ).forEach { regex ->
            regex.findAll(text).forEach { m -> raw.add(m.range) }
        }
        if (raw.isEmpty()) return emptyList()

        // 按起点排序，合并重叠 / 相邻区间
        raw.sortBy { it.first }
        val merged = mutableListOf<IntRange>()
        var cur = raw[0]
        for (i in 1 until raw.size) {
            val next = raw[i]
            cur = if (next.first <= cur.last + 1) {
                cur.first..maxOf(cur.last, next.last)
            } else {
                merged.add(cur)
                next
            }
        }
        merged.add(cur)
        return merged
    }

    /**
     * 块外纯文本按句末标点切。
     * 切分点：标点字符之后；遇到双换行（段落分隔）也作为切分点。
     */
    private fun splitPlainText(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val out = mutableListOf<String>()
        val buf = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            buf.append(ch)
            // 句末标点：把标点本身收进当前句，然后切
            if (ch in SENTENCE_TERMINATORS) {
                // 处理"标点 + 引号/括号"的情况：把紧随的右引号 / 右括号也吃进当前句
                while (i + 1 < text.length && text[i + 1] in CLOSING_PUNCT) {
                    i++
                    buf.append(text[i])
                }
                flushBuffer(buf, out)
            }
            // 双换行：段落级切分
            else if (ch == '\n' && i + 1 < text.length && text[i + 1] == '\n') {
                flushBuffer(buf, out)
                // 跳过多余换行
                while (i + 1 < text.length && text[i + 1] == '\n') i++
            }
            i++
        }
        flushBuffer(buf, out)
        return out
    }

    /** 句末标点之后允许吸入当前句的右侧标点（中英引号 / 括号）。 */
    private val CLOSING_PUNCT = setOf('"', '\'', '”', '’', '」', '』', ')', '）', ']', '】', '》')

    private fun flushBuffer(buf: StringBuilder, out: MutableList<String>) {
        val s = buf.toString().trim()
        if (s.isNotEmpty()) out.add(s)
        buf.clear()
    }
}
