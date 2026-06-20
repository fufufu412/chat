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
 * - 启用阈值：rawAnswer 长度 ≥ [ENABLE_THRESHOLD]，短内容直接 noop
 * - 抽取后若占位符被 LLM 丢失，restore() 会兜底追加，避免内容彻底丢失
 */
object StructuredContentExtractor {

    /** 启用阈值：低于此长度不抽取，直接走完整润色 */
    const val ENABLE_THRESHOLD = 800

    /** 占位符正则：必须与 [makePlaceholder] 保持一致 */
    private val PLACEHOLDER_REGEX = Regex("""<<BLOCK_(\d+)>>""")

    /** 围栏式代码块：```lang\n...\n``` */
    private val CODE_FENCE_REGEX = Regex("""(?ms)```[a-zA-Z0-9_+\-]*\n.*?\n```""")

    /** 表格：连续 `|...|` 行（≥ 2 行视为表格） */
    private val TABLE_BLOCK_REGEX = Regex("""(?m)(^\s*\|.*\|\s*$\n?){2,}""")

    /** 列表：连续 `- ` / `* ` / `数字.` 行（≥ 5 行视为长列表） */
    private val LIST_BLOCK_REGEX = Regex("""(?m)(^\s{0,3}([-*]|\d+\.)\s.+$\n?){5,}""")

    /**
     * 抽取出的结构化块。
     *
     * @property placeholder 占位符文本，例如 `<<BLOCK_1>>`
     * @property original 原始内容（含换行；回填时原样写回）
     */
    data class Block(val placeholder: String, val original: String)

    /**
     * 抽取结果。
     *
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
     * 抽取顺序（避免相互覆盖）：代码块 → 表格 → 长列表。
     * 已被前一规则抽走的区段不会被后续规则二次匹配（占位符已替换原文）。
     *
     * @param rawAnswer 工具结果原文
     * @return 抽取结果；若 rawAnswer 长度 < [ENABLE_THRESHOLD]，返回空抽取（原样透传）
     */
    fun extract(rawAnswer: String): ExtractResult {
        if (rawAnswer.length < ENABLE_THRESHOLD) {
            return ExtractResult(rawAnswer, emptyList())
        }

        val blocks = mutableListOf<Block>()
        var text = rawAnswer

        // 顺序很重要：先抽代码块（可能内嵌 |、-，避免被后续规则误伤）
        text = replaceMatches(text, CODE_FENCE_REGEX, blocks)
        text = replaceMatches(text, TABLE_BLOCK_REGEX, blocks)
        text = replaceMatches(text, LIST_BLOCK_REGEX, blocks)

        return ExtractResult(text, blocks)
    }

    /**
     * 用原始结构化块回填 LLM 润色后的文本。
     *
     * 兜底策略：若 LLM 漏写了某个占位符，将该块以单独一段追加到末尾，
     * 避免数据/代码彻底丢失。
     *
     * @param polishedText LLM 返回的润色文本（应保留 `<<BLOCK_N>>` 占位符）
     * @param blocks [extract] 返回的块列表
     * @return 回填后的最终文本
     */
    fun restore(polishedText: String, blocks: List<Block>): String {
        if (blocks.isEmpty()) return polishedText

        val byPlaceholder = blocks.associateBy { it.placeholder }
        val used = mutableSetOf<String>()

        // Kotlin Regex.replace 的 lambda 版本不会对返回值做反向引用替换，
        // 因此可以直接返回 block.original，无需 Matcher.quoteReplacement。
        val restored = PLACEHOLDER_REGEX.replace(polishedText) { match ->
            val ph = match.value
            val block = byPlaceholder[ph]
            if (block != null) {
                used.add(ph)
                block.original
            } else {
                // 未知占位符：保留原样（不应发生）
                ph
            }
        }

        // 兜底：被 LLM 漏写的块追加到末尾
        val missing = blocks.filterNot { used.contains(it.placeholder) }
        if (missing.isEmpty()) return restored

        return buildString {
            append(restored.trimEnd())
            for (block in missing) {
                append("\n\n")
                append(block.original)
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
