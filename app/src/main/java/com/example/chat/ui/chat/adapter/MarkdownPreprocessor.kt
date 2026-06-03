package com.example.chat.ui.chat.adapter

/**
 * Markdown 预处理工具：把渲染前的三步处理（清理换行 / LaTeX 升级 / 围栏代码块抽取）
 * 抽为脱离 Android Context 的纯函数。同时集中维护供分句层复用的"md 原子块"识别正则。
 *
 * 设计要点：
 * - 正则常量（[FENCED_CODE] / [BLOCK_LATEX] / [INLINE_LATEX]）放在顶层 `internal val`，
 *   供 [MarkdownAwareSplitStrategy] 直接复用，避免分句与渲染的原子块识别规则偏移。
 * - 围栏代码块区间使用 `\u0000CB{i}\u0000` 占位，块级 LaTeX 使用 `\u0000LB{i}\u0000` 占位，
 *   还原时按索引精确回填。
 */
internal object MarkdownPreprocessor {

    /** 匹配块级公式 `$$...$$`（含跨行） */
    internal val BLOCK_LATEX = Regex("""\$\$[\s\S]*?\$\$""")

    /** 匹配行内单 `$...$`：内部非空、不含 `$` 与换行，避免误吞货币 / 跨行 */
    internal val INLINE_LATEX = Regex("""\$([^$\n]+?)\$""")

    /** 匹配围栏代码块 ` ```...``` `（含语言标识与跨行），清理换行时需保护其内部内容 */
    internal val FENCED_CODE = Regex("""```[\s\S]*?```""")

    /** 表格分隔行：仅含 |、-、:、空格、+（如 |---|---:| ） */
    internal val TABLE_SEPARATOR = Regex("""^\|?[\s\-:|+]+\|?\s*$""")

    /** 水平分割线：3 个及以上 -、* 或 _（可夹空格），如 ---、***、_ _ _ */
    internal val HORIZONTAL_RULE = Regex("""^\s{0,3}([-*_])\s*(\1\s*){2,}$""")

    /**
     * 步骤 1：清理模型回复中的意外换行。
     *
     * - 仅含空白的行清空
     * - 3 个及以上连续换行折叠为最多一个空行
     * - 去掉首尾空白
     * - 围栏代码块内的内容原样保留（占位保护），避免破坏代码缩进与空行
     */
    fun normalizeNewlines(input: String): String {
        if (input.isEmpty()) return input

        val codeBlocks = mutableListOf<String>()
        val withPlaceholders = FENCED_CODE.replace(input) { m ->
            codeBlocks.add(m.value)
            "\u0000CB${codeBlocks.size - 1}\u0000"
        }

        var cleaned = withPlaceholders
            .replace(Regex("""(?m)^[ \t]+$"""), "")   // 仅含空白的行清空
            .replace(Regex("""\n{3,}"""), "\n\n")       // 折叠多余空行
            .trim()

        codeBlocks.forEachIndexed { i, block ->
            cleaned = cleaned.replace("\u0000CB${i}\u0000", block)
        }
        return cleaned
    }

    /**
     * 步骤 2：行内公式预处理。
     *
     * 把单美元 `$...$` 包成 `$$...$$`，以便 Markwon 的 inline LaTeX 识别。
     * - 已成对的块级 `$$...$$` 先占位保留，避免被单 `$` 规则二次包裹
     * - 仅转换同一行内成对、内部不含换行 / 美元符的单 `$...$`
     */
    fun upgradeInlineLatex(input: String): String {
        if (!input.contains('$')) return input

        val blocks = mutableListOf<String>()
        val withPlaceholders = BLOCK_LATEX.replace(input) { m ->
            blocks.add(m.value)
            "\u0000LB${blocks.size - 1}\u0000"
        }

        val converted = INLINE_LATEX.replace(withPlaceholders) { m ->
            "$$${m.groupValues[1]}$$"
        }

        var result = converted
        blocks.forEachIndexed { i, block ->
            result = result.replace("\u0000LB${i}\u0000", block)
        }
        return result
    }

    /**
     * 提取围栏代码块区间，返回占位符列表与掩码文本。
     * 供 [MarkdownAwareSplitStrategy] 复用 md 原子块识别逻辑。
     */
    fun extractFencedCodeBlocks(input: String): ExtractedBlocks {
        val placeholders = mutableListOf<String>()
        val masked = FENCED_CODE.replace(input) { m ->
            placeholders.add(m.value)
            "\u0000CB${placeholders.size - 1}\u0000"
        }
        return ExtractedBlocks(placeholders, masked)
    }

    data class ExtractedBlocks(val placeholders: List<String>, val masked: String)
}
