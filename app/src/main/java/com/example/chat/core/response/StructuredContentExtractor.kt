package com.example.chat.core.response

/**
 * 结构化内容抽取器（方案 A：包装层润色）
 *
 * 用于工具执行结果场景：把 rawAnswer 中的代码块、表格、长列表等结构化内容
 * 抽取出来替换为 PUA 哨兵占位符（详见 PLACEHOLDER_OPEN/CLOSE），仅把"摘要 + 占位符
 * + 摘要注释"的精简文本送给润色器。LLM 返回后再用原始结构化块原样回填，保证：
 *
 * - 输入 token 大幅下降（避免润色器因输入过长而思考超时）
 * - 结构化内容 0 风险被 LLM 误改写（公式 / 代码 / 数据列表）
 * - 润色器通过摘要行理解占位符内容，写出准确的过渡话（而非瞎编）
 *
 * 设计原则：
 * - 纯函数，无状态，便于单元测试
 * - 启用条件：rawAnswer 中**包含任一结构化块**才抽取（与长度无关）
 *   旧版按 800 字符长度阈值，导致绝大多数工具回复绕开抽取，
 *   表格 / 列表被原样塞给 LLM 重写，回复格式抖动严重
 * - 抽取后若占位符被 LLM 丢失，restore() 会兜底追加，避免内容彻底丢失
 * - restore() 还会在结构化块前后强制补空行，防止润色器把占位符压进句尾
 *   导致 Markwon 表格/代码块识别失败（视觉上"详细数据气泡为空"）
 *
 * 哨兵字符选择（PUA）：
 * - 旧版用 `<<BLOCK_N>>` 这类自然语言字符串，LLM 经常包反引号 / 加粗 /
 *   加空格 / 改大小写 / 完全丢失；即便 restore() 兜底，MarkdownSanitizer 的
 *   "删除残留占位符"分支会把表格内容一起删掉——这是历史"占位符 + 表格神秘失踪"
 *   的根因
 * - PUA（Private Use Area）字符不在主流 LLM 训练语料里，LLM 几乎不可能
 *   误打也不可能"人性化包装"。即便乱码，兜底删除即可，损失可控
 *
 * 摘要行机制：
 * - extract() 在每个占位符下一行添加 `[摘要: ...]`，帮助润色器理解内容
 * - restore() 在替换占位符之前先清理残留摘要行（LLM 可能照抄），再回填原始块
 * - MarkdownSanitizer 作为兜底也会清理泄漏的摘要行
 */
object StructuredContentExtractor {

    /**
     * 占位符格式：PUA 哨兵字符包裹数字。
     *
     * 设计依据：旧版用 `<<BLOCK_N>>` 这种自然语言里的字符串占位符，LLM 经常
     * - 包反引号 / 加粗 / 加引号：`\`<<BLOCK_1>>\`` / `**<<BLOCK_1>>**`
     * - 加空格：`<<BLOCK 1>>`
     * - 改大小写：`<<Block_1>>`
     * - 完全丢失
     * 即便 [restore] 有兜底，MarkdownSanitizer 的"删除残留占位符"分支会**连
     * 带把表格内容一起删掉**——这才是用户看到的"占位符 + 表格神秘失踪"的根因。
     *
     * PUA（Private Use Area，U+E000..U+F8FF）字符不在主流 LLM 训练语料里，
     * LLM 几乎不可能输出也不可能"误打"。即便乱码，兜底删除即可，损失可控。
     *
     * 格式：`<N>`（3 字符：开始哨兵 + 数字 + 结束哨兵）
     * 其中 `<N>` 是单个 ASCII 数字字符 1-9（典型工具结果不会超过 9 个块）。
     */
    private const val PLACEHOLDER_OPEN = ""
    private const val PLACEHOLDER_CLOSE = ""

    /**
     * 占位符正则：匹配 PUA 哨兵包裹的数字（兼容 LLM 偶尔在数字两侧加空格）。
     *
     * 兼容点：
     * - 数字两侧可能有空格：` 1 `
     * - 数字位可能多余：通常 1-9，过长视为异常跳过
     *
     * 注意：必须与 [makePlaceholder] 输出的核心形式保持兼容。
     */
    private val PLACEHOLDER_REGEX = Regex("""\s*(\d{1,2})\s*""")

    /**
     * 摘要行正则：匹配 `[摘要: ...]` 独占一行。
     *
     * extract() 在每个占位符下一行添加摘要行，帮助润色器理解内容。
     * restore() 在替换占位符之前先清理残留摘要行（LLM 可能照抄）。
     * MarkdownSanitizer 也用此正则做兜底清理。
     */
    internal val SUMMARY_LINE_REGEX = Regex("""(?m)^\[摘要:.*]$\n?""")

    /** 摘要内容最大长度（字符数），避免过长占用 token */
    private const val SUMMARY_MAX_LENGTH = 80

    /**
     * 容易把 PUA 哨兵"包起来"的字符：反引号、加粗 `**`、单星号 `*`、
     * 中文「」『』""''、英文 "" ''。
     *
     * PUA 字符 LLM 几乎不会包，但保留兜底以防少数模型学会。
     * [restore] 把这些前后缀剥掉后再做替换，避免渲染异常。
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
    data class Block(val placeholder: String, val original: String, val summary: String = "")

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
        working = replaceMatches(working, CODE_FENCE_REGEX, blocks, "code")
        working = replaceMatches(working, BLOCK_LATEX_REGEX, blocks, "latex")
        working = replaceMatches(working, TABLE_BLOCK_REGEX, blocks, "table")
        working = replaceMatches(working, LIST_BLOCK_REGEX, blocks, "list")

        // 无抽取时返回原始输入，避免尾部追加的 \n 透传给调用方
        return if (blocks.isEmpty()) {
            ExtractResult(rawAnswer, blocks)
        } else {
            ExtractResult(working, blocks)
        }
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

        // 预处理 1：清理 LLM 可能照抄的摘要行 `[摘要: ...]`。
        // 摘要行是给润色器看的参考信息，不应出现在最终输出中。
        val cleaned = SUMMARY_LINE_REGEX.replace(polishedText, "")

        // 预处理 2：剥掉占位符四周的包裹符号（反引号 / 加粗 / 中英文引号等）。
        // 这一步必须在 findAll 之前做，否则 `\`1\`` 会被 Markwon
        // 当成"内含哨兵 token 的代码字面量"渲染出来。
        val stripped = stripPlaceholderWrappers(cleaned)

        // 第一步：把占位符替换回原始块，并在前后补空行
        // Kotlin Regex.replace 的 lambda 版本不会对返回值做反向引用替换，
        // 因此可以直接返回 block.original，无需 Matcher.quoteReplacement。
        val sb = StringBuilder()
        var lastEnd = 0
        PLACEHOLDER_REGEX.findAll(stripped).forEach { match ->
            // 把匹配到的占位符归一化为标准 PUA 哨兵（去内部空格），再查 map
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
                //   1\n后续句子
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
     * 剥掉 PUA 哨兵四周一层（或多层）包裹符号。
     *
     * 例如：
     *   `\`1\``   → `1`
     *   `**2**`   → `2`
     *   `「3」`   → `3`
     *
     * 实现上用一个简单的"哨兵 token + 前后包裹"匹配，
     * 只在哨兵出现的位置做剥离，不会影响普通文本里的反引号 / 加粗。
     *
     * 早退检查改为"是否包含开始哨字符"，避免对纯文本做无谓正则扫描。
     */
    private fun stripPlaceholderWrappers(text: String): String {
        if (!text.contains(PLACEHOLDER_OPEN)) return text
        val wrappedRegex = Regex(
            """(${PLACEHOLDER_WRAPPER_REGEX.pattern})($PLACEHOLDER_OPEN\s*\d{1,2}\s*$PLACEHOLDER_CLOSE)(${PLACEHOLDER_WRAPPER_REGEX.pattern})"""
        )
        // 多轮替换，防止出现嵌套包裹（例如 **`1`**）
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
     *
     * 替换结果为 `<PUA_OPEN>N<PUA_CLOSE>\n[摘要: xxx]`，摘要帮助润色器理解占位符内容。
     * 哨兵字符不可见，prompt 里展示给 LLM 时需用 ASCII 等价物（见 ToolResultStrategy）。
     */
    private fun replaceMatches(
        text: String,
        regex: Regex,
        blocks: MutableList<Block>,
        blockType: String
    ): String {
        return regex.replace(text) { match ->
            val index = blocks.size + 1
            val placeholder = makePlaceholder(index)
            val summary = generateSummary(match.value, blockType)
            blocks.add(Block(placeholder, match.value, summary))
            if (summary.isNotEmpty()) {
                "$placeholder\n[摘要: $summary]"
            } else {
                placeholder
            }
        }
    }

    /**
     * 为结构化块生成纯文本摘要，帮助润色器理解占位符内容。
     *
     * 规则：
     * - 代码块：语言 + 行数 + 第一行代码
     * - 表格：列名 + 数据行数
     * - 列表：前 1-2 项
     * - 公式：标记为"数学公式"
     * - 摘要总长不超过 [SUMMARY_MAX_LENGTH] 字符
     */
    private fun generateSummary(blockContent: String, blockType: String): String {
        val lines = blockContent.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""

        return when (blockType) {
            "code" -> {
                val firstLine = lines.first().trim()
                // 提取语言标识
                val lang = if (firstLine.startsWith("```")) {
                    firstLine.removePrefix("```").trim().ifEmpty { null }
                } else null
                val lineCount = lines.size - 2 // 去掉首尾 ```
                val parts = mutableListOf<String>()
                parts.add("代码")
                if (lang != null) parts.add(lang)
                parts.add("${lineCount}行")
                parts.joinToString(", ").take(SUMMARY_MAX_LENGTH)
            }
            "table" -> {
                // 提取表头列名
                val headerLine = lines.firstOrNull { it.trim().startsWith("|") }
                val columns = headerLine
                    ?.trim()
                    ?.trim('|')
                    ?.split('|')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() && !it.all { c -> c in ":- " } }
                    ?: emptyList()
                val dataRows = lines.count { it.trim().startsWith("|") && !it.trim().contains("---") }
                val parts = mutableListOf<String>()
                if (columns.isNotEmpty()) parts.add("列: ${columns.joinToString("|")}")
                parts.add("${dataRows}行数据")
                parts.joinToString(", ").take(SUMMARY_MAX_LENGTH)
            }
            "list" -> {
                // 提取前 1-2 项
                val items = lines.take(2).map { line ->
                    line.trim().replaceFirst(Regex("""^[-*\d.]+\s+"""), "").take(30)
                }
                "列表: ${items.joinToString(", ")}${if (lines.size > 2) ", ..." else ""}"
                    .take(SUMMARY_MAX_LENGTH)
            }
            "latex" -> {
                "数学公式".take(SUMMARY_MAX_LENGTH)
            }
            else -> ""
        }
    }

    /**
     * 生成 PUA 哨兵占位符：`<OPEN>N<CLOSE>`，N 为 1-9 的数字。
     *
     * 用单字符哨兵而非 `<<BLOCK_N>>` 长字符串：
     * - 哨兵字符 LLM 几乎无法误打（不在训练语料中）
     * - 即便 LLM 误输出（包反引号/加粗），MarkdownSanitizer 兜底删除损失可控
     * - 即便 restore() 完全失败，至少不再泄漏可读字符串 `<<BLOCK_1>>`
     */
    private fun makePlaceholder(index: Int): String =
        "$PLACEHOLDER_OPEN$index$PLACEHOLDER_CLOSE"
}
