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

    /**
     * 占位符正则。
     *
     * 兼容点（实测润色器经常做这种「人性化包装」，必须容忍）：
     * - 内部数字两侧可能有空格：`<<BLOCK_ 1 >>`
     * - 大小写：`<<block_1>>`
     * - 外层包裹会在 [restore] 单独剥离，这里只识别核心 token
     *
     * 注意：必须与 [makePlaceholder] 输出的核心形式保持兼容。
     */
    private val PLACEHOLDER_REGEX = Regex("""<<\s*BLOCK_\s*(\d+)\s*>>""", RegexOption.IGNORE_CASE)

    /**
     * 容易把占位符"包起来"的字符：反引号、加粗 `**`、单星号 `*`、
     * 中文「」『』""''、英文 "" ''。
     *
     * [restore] 把这些前后缀剥掉后再做替换，避免出现：
     *   `\`<<BLOCK_1>>\``  →  渲染成代码字面量
     *   `**<<BLOCK_1>>**`  →  整段被加粗包住的占位符泄漏
     */
    private val PLACEHOLDER_WRAPPER_REGEX = Regex(
        """(?:\*\*|\*|`|「|」|『|』|"|"|"|'|'|')+"""
    )

    /** 围栏式代码块：```lang\n...\n``` */
    private val CODE_FENCE_REGEX = Regex("""(?ms)```[a-zA-Z0-9_+\-]*\n.*?\n```""")

    /**
     * GFM 表格（含分隔符行 `|---|`）。
     *
     * 兼容三种常见 LLM 输出差异：
     * 1. 每行末尾 `|` 可选（CommonMark $4.4.1: trailing `|` is optional）
     * 2. 最后一行可能没有 `\n`（工具返回常 trim 尾部换行）
     * 3. 首行可能是分隔符行（无表头表格）
     *
     * 结构上拆为三段：
     * ① 表头行（可选）：以 `|` 开头、可选尾 `|`（1 行或多行，如占位表头）
     * ② 分隔符行（必选）：`|` 开头，内容为 `-` `:` `|` 空格组合，至少 3 个 `-`
     * ③ 数据行（可选）：以 `|` 开头、可选尾 `|`；末行可无 `\n`
     *
     * 仍要求所有行都以 `|` 开头（CommonMark $4.4.1: initial `|` 是 required）。
     * 旧版要求每行结尾 `|` + `\n`，导致"末尾表格无尾换行"和"行尾无 `|`"
     * 两种常见 LLM 输出直接不被抽取，表格被原样塞给润色器改写为段落。
     */
    private val TABLE_BLOCK_REGEX = Regex(
        """(?m)(?:^\s*\|.*(?:\|\s*)?$\n)*^\s*\|[\s:|\-]{3,}(?:\|\s*)?$\n(?:^\s*\|.*(?:\|\s*)?$\n?)*"""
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

        // 兜底：确保换行结尾 regex 能匹配末尾表格/列表/代码块。
        // 工具返回的字符串经常 trim 掉尾部换行，而 TABLE_BLOCK_REGEX /
        // LIST_BLOCK_REGEX / CODE_FENCE_REGEX 都依赖行结尾 \n。
        // 末尾多一个 \n 在回填后会被 MarkdownPreprocessor 的
        // EXCESS_NEWLINES 正确折叠，不会产生多余空行。
        val text = if (rawAnswer.endsWith('\n')) rawAnswer else "$rawAnswer\n"

        // 顺序很重要：先抽代码块（可能内嵌 |、-、$，避免被后续规则误伤）
        var working = text
        working = replaceMatches(working, CODE_FENCE_REGEX, blocks)
        working = replaceMatches(working, BLOCK_LATEX_REGEX, blocks)
        working = replaceMatches(working, TABLE_BLOCK_REGEX, blocks)
        working = replaceMatches(working, LIST_BLOCK_REGEX, blocks)

        return ExtractResult(working, blocks)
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

        // 预处理：剥掉占位符四周的包裹符号（反引号 / 加粗 / 中英文引号等）。
        // 这一步必须在 findAll 之前做，否则 `\`<<BLOCK_1>>\`` 会被 Markwon
        // 当成"内含占位符 token 的代码字面量"渲染出来。
        val stripped = stripPlaceholderWrappers(polishedText)

        // 第一步：把占位符替换回原始块，并在前后补空行
        // Kotlin Regex.replace 的 lambda 版本不会对返回值做反向引用替换，
        // 因此可以直接返回 block.original，无需 Matcher.quoteReplacement。
        val sb = StringBuilder()
        var lastEnd = 0
        PLACEHOLDER_REGEX.findAll(stripped).forEach { match ->
            // 把匹配到的占位符归一化为 <<BLOCK_N>>（去内部空格、大写化），再查 map
            val canonical = makePlaceholder(match.groupValues[1].toInt())
            val block = byPlaceholder[canonical]
            // 占位符之前的普通文本
            sb.append(stripped, lastEnd, match.range.first)
            if (block != null) {
                used.add(canonical)
                // 前置空行：占位符之前若不是段落起点（已有 \n\n），追加换行直到形成 blank line
                if (sb.isNotEmpty() && !sb.endsWith("\n\n")) {
                    if (sb.endsWith("\n")) sb.append("\n") else sb.append("\n\n")
                }
                sb.append(block.original.trimEnd())
                // 后置空行：**无条件**补 \n\n，让结构化块独立成段。
                //
                // 旧版只在「下一个字符不是 \n」时补 \n\n，否则只补 1 个 \n。
                // 问题：润色器最常输出
                //   <<BLOCK_1>>\n后续句子
                // 这种形态——占位符后第一个字符就是 \n，于是只补 1 个 \n，
                // 回填后表格末行后只隔单个 \n，CommonMark / GFM TablePlugin
                // 严格要求表格后必须 blank line，否则整张表格被降级成段落。
                //
                // 表现就是"表格神秘失踪"：表格前空行正常、表格自己看起来对，
                // 但渲染不出来。
                //
                // 一律补 \n\n 是安全的：MarkdownPreprocessor 会把 3+ 连续换行
                // 折叠回 \n\n，不会产生超大段落空隙。
                sb.append("\n\n")
            } else {
                // 未知占位符：保留原样（不应发生）
                sb.append(match.value)
            }
            lastEnd = match.range.last + 1
        }
        sb.append(stripped, lastEnd, stripped.length)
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

    /**
     * 剥掉占位符四周一层（或多层）包裹符号。
     *
     * 例如：
     *   `\`<<BLOCK_1>>\``   → `<<BLOCK_1>>`
     *   `**<<BLOCK_2>>**`   → `<<BLOCK_2>>`
     *   `「<<BLOCK_3>>」`   → `<<BLOCK_3>>`
     *
     * 实现上用一个简单的"占位符 token + 前后包裹"匹配，
     * 只在占位符出现的位置做剥离，不会影响普通文本里的反引号 / 加粗。
     */
    private fun stripPlaceholderWrappers(text: String): String {
        if (!text.contains("BLOCK_", ignoreCase = true)) return text
        val wrappedRegex = Regex(
            """(${PLACEHOLDER_WRAPPER_REGEX.pattern})(<<\s*BLOCK_\s*\d+\s*>>)(${PLACEHOLDER_WRAPPER_REGEX.pattern})""",
            RegexOption.IGNORE_CASE
        )
        // 多轮替换，防止出现嵌套包裹（例如 **`<<BLOCK_1>>`**）
        var current = text
        repeat(3) {
            val next = wrappedRegex.replace(current) { m -> m.groupValues[2] }
            if (next == current) return current
            current = next
        }
        return current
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
