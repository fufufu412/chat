package com.example.chat.core.response

/**
 * 结构化内容抽取器（方案 A：包装层润色）
 *
 * 用于工具执行结果场景：把 rawAnswer 中的代码块、表格、长列表等结构化内容
 * 抽取出来替换为占位符 `<<BLOCK_N>>`，仅把"摘要 + 占位符"的精简文本送给
 * 润色器。LLM 返回后再用原始结构化块原样回填，保证：
 *
 * - 输入 token 大幅下降（避免润色器因输入过长而思考超时）
 * - 结构化内容 0 风险被 LLM 误改写（公式 / 代码 / 数据列表）
 *
 * 设计原则：
 * - 纯函数，无状态，便于单元测试
 * - 启用条件：rawAnswer 中**包含任一结构化块**才抽取（与长度无关）
 *   旧版按 800 字符长度阈值，导致绝大多数工具回复绕开抽取，
 *   表格 / 列表被原样塞给 LLM 重写，回复格式抖动严重
 * - 抽取后若占位符被 LLM 丢失，restore() 会兜底追加，避免内容彻底丢失
 * - restore() 还会在结构化块前后强制补空行，防止润色器把占位符压进句尾
 *   导致 Markwon 表格/代码块识别失败（视觉上"详细数据气泡为空"）
 */
object StructuredContentExtractor {

    /** 占位符正则：必须与 [makePlaceholder] 保持一致 */
    private val PLACEHOLDER_REGEX = Regex("""<<BLOCK_(\d+)>>""")

    /** 围栏式代码块：```lang\n...\n``` */
    private val CODE_FENCE_REGEX = Regex("""(?ms)```[a-zA-Z0-9_+\-]*\n.*?\n```""")

    /**
     * 表格：必须含分隔符行（`|---|`），否则不视为真正的 Markdown 表格。
     * Markwon TablePlugin 也强依赖分隔行；旧规则只看「连续 |...| 行 ≥2」会误抽伪表。
     */
    private val TABLE_BLOCK_REGEX = Regex(
        """(?m)(^\s*\|.*\|\s*$\n)+^\s*\|[\s:|\-]+\|\s*$\n(^\s*\|.*\|\s*$\n?)*"""
    )

    /**
     * 列表：连续 `- ` / `* ` / `数字.` 行（≥ 3 行视为列表，旧版 5 行偏严，
     * 短列表也容易被润色器改写成段落）。
     */
    private val LIST_BLOCK_REGEX = Regex("""(?m)(^\s{0,3}([-*]|\d+\.)\s.+$\n?){3,}""")

    /** 块级公式 `$$...$$`（含跨行；与 MarkdownPreprocessor 的块级公式规则保持一致） */
    private val BLOCK_LATEX_REGEX = Regex("""(?<!\\)\$\$(?!\$)[\s\S]*?(?<!\\)\$\$""")

    /** 抽取结果。*/
    data class Block(val placeholder: String, val original: String)

    /**
     * @property placeholderText 替换占位符后的精简文本（送给 LLM 润色）
     * @property blocks 抽取出的块列表，按 placeholder 序号升序
     */
    data class ExtractResult(val placeholderText: String, val blocks: List<Block>) {
        /** 是否实际抽取了内容；为 false 时调用方可走原有完整润色路径 */
        val hasExtraction: Boolean get() = blocks.isNotEmpty()
    }

    /**
     * 从 rawAnswer 中抽取结构化块。
     *
     * 抽取顺序（避免相互覆盖）：代码块 → 块级公式 → 表格 → 长列表。
     * 已被前一规则抽走的区段不会被后续规则二次匹配（占位符已替换原文）。
     *
     * 不再按总长度过滤：只要含任一结构化块就抽取，确保短工具结果（如 400 字
     * 的天气表格）也能被冻结。
     */
    fun extract(rawAnswer: String): ExtractResult {
        if (rawAnswer.isBlank()) {
            return ExtractResult(rawAnswer, emptyList())
        }

        val blocks = mutableListOf<Block>()
        var text = rawAnswer

        // 顺序很重要：先抽代码块（可能内嵌 |、-、$，避免被后续规则误伤）
        text = replaceMatches(text, CODE_FENCE_REGEX, blocks)
        text = replaceMatches(text, BLOCK_LATEX_REGEX, blocks)
        text = replaceMatches(text, TABLE_BLOCK_REGEX, blocks)
        text = replaceMatches(text, LIST_BLOCK_REGEX, blocks)

        return ExtractResult(text, blocks)
    }

    /**
     * 用原始结构化块回填 LLM 润色后的文本。
     *
     * 兜底策略：
     * 1. 若 LLM 漏写了某个占位符，将该块以单独一段追加到末尾，避免内容丢失
     * 2. 命中的占位符回填后，若所在位置不是独立段落（前后没有空行），
     *    自动补 `\n\n`，防止表格 / 代码块紧挨叙述文字导致 Markwon 识别失败
     */
    fun restore(polishedText: String, blocks: List<Block>): String {
        if (blocks.isEmpty()) return polishedText

        val byPlaceholder = blocks.associateBy { it.placeholder }
        val used = mutableSetOf<String>()

        // 第一步：把占位符替换回原始块，并在前后补空行
        // Kotlin Regex.replace 的 lambda 版本不会对返回值做反向引用替换，
        // 因此可以直接返回 block.original，无需 Matcher.quoteReplacement。
        val sb = StringBuilder()
        var lastEnd = 0
        PLACEHOLDER_REGEX.findAll(polishedText).forEach { match ->
            val ph = match.value
            val block = byPlaceholder[ph]
            // 占位符之前的普通文本
            sb.append(polishedText, lastEnd, match.range.first)
            if (block != null) {
                used.add(ph)
                // 前置空行：占位符之前若不是段落起点（已有 \n\n），追加一个换行
                if (sb.isNotEmpty() && !sb.endsWith("\n\n")) {
                    if (sb.endsWith("\n")) sb.append("\n") else sb.append("\n\n")
                }
                sb.append(block.original.trimEnd())
                // 后置空行：占位符紧跟非空白文本时补两个换行
                val afterIndex = match.range.last + 1
                val nextChar = polishedText.getOrNull(afterIndex)
                if (nextChar != null && nextChar != '\n') {
                    sb.append("\n\n")
                } else {
                    sb.append('\n')
                }
            } else {
                // 未知占位符：保留原样（不应发生）
                sb.append(ph)
            }
            lastEnd = match.range.last + 1
        }
        sb.append(polishedText, lastEnd, polishedText.length)
        val restored = sb.toString()

        // 兜底：被 LLM 漏写的块追加到末尾
        val missing = blocks.filterNot { used.contains(it.placeholder) }
        if (missing.isEmpty()) return restored

        return buildString {
            append(restored.trimEnd())
            for (block in missing) {
                append("\n\n")
                append(block.original.trimEnd())
            }
        }
    }

    // ─────────── 内部工具 ───────────

    /**
     * 用占位符替换所有匹配项；按发现顺序追加到 [blocks]。
     */
    private fun replaceMatches(
        text: String,
        regex: Regex,
        blocks: MutableList<Block>
    ): String {
        return regex.replace(text) { match ->
            val placeholder = makePlaceholder(blocks.size + 1)
            blocks.add(Block(placeholder, match.value))
            placeholder
        }
    }

    private fun makePlaceholder(index: Int): String = "<<BLOCK_$index>>"
}
