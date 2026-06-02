package com.example.chat.core.chat

/**
 * 中文句子分割器
 *
 * 设计原则：
 * 1. 引号内的标点不分句（保持引用内容完整性）
 * 2. 省略号不作为句子结束符（表示语气延续）
 * 3. 考虑配对符号（引号、括号等）
 * 4. 保持简洁高效
 *
 * 参考：
 * - jieba 分句逻辑
 * - pkuseg 分句逻辑
 * - 中文标点符号使用规范
 *
 * @deprecated 使用 [com.example.chat.core.chat.split.SentenceSplitStrategy] 替代。
 *   新的分句策略支持 markdown 原子块保护，避免代码块/公式被切断。
 *   本类保留供 [com.example.chat.core.chat.split.MarkdownAwareSplitStrategy] 内部调用。
 */
@Deprecated(
    message = "Use SentenceSplitStrategy instead. MarkdownAwareSplitStrategy provides markdown-aware splitting.",
    replaceWith = ReplaceWith(
        "SentenceSplitStrategy",
        "com.example.chat.core.chat.split.SentenceSplitStrategy"
    )
)
object SentenceSplitter {

    /**
     * 句子结束符（真正的句子边界）
     */
    private val SENTENCE_DELIMITERS = setOf('。', '！', '？', '；', '\n')

    /**
     * 引号配对（左引号 -> 右引号）
     */
    private val QUOTE_PAIRS = mapOf(
        '"' to '"',
        '\u201C' to '\u201D',  // " "
        '\u2018' to '\u2019',  // ' '
        '「' to '」',
        '『' to '』',
        '《' to '》'
    )

    /**
     * 括号配对（左括号 -> 右括号）
     */
    private val BRACKET_PAIRS = mapOf(
        '(' to ')',
        '（' to '）',
        '[' to ']',
        '【' to '】',
        '{' to '}',
        '｛' to '｝'
    )

    /**
     * 所有左配对符号
     */
    private val LEFT_PAIRS = (QUOTE_PAIRS.keys + BRACKET_PAIRS.keys).toSet()

    /**
     * 所有右配对符号
     */
    private val RIGHT_PAIRS = (QUOTE_PAIRS.values + BRACKET_PAIRS.values).toSet()

    /**
     * 省略号（不作为句子结束符）
     */
    private val ELLIPSIS_CHARS = setOf('…', '·')

    /**
     * 将文本分割成句子
     *
     * @param text 待分割的文本
     * @return 句子列表
     */
    fun split(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val buffer = StringBuilder()
        val pairStack = mutableListOf<Char>() // 配对符号栈
        var i = 0

        while (i < text.length) {
            val char = text[i]

            // 1. 处理英文省略号 "..."（三个连续的点）
            if (char == '.' && i + 2 < text.length && text[i + 1] == '.' && text[i + 2] == '.') {
                // 省略号不分句，直接添加到缓冲区
                buffer.append("...")
                i += 3
                continue
            }

            // 2. 处理左配对符号（入栈）
            if (char in LEFT_PAIRS) {
                buffer.append(char)
                pairStack.add(char)
                i++
                continue
            }

            // 3. 处理右配对符号（出栈）
            if (char in RIGHT_PAIRS) {
                buffer.append(char)
                // 尝试匹配栈顶的左符号
                if (pairStack.isNotEmpty()) {
                    val leftChar = pairStack.last()
                    val expectedRight = QUOTE_PAIRS[leftChar] ?: BRACKET_PAIRS[leftChar]
                    if (expectedRight == char) {
                        pairStack.removeAt(pairStack.lastIndex)
                    }
                }
                i++
                continue
            }

            // 4. 处理中文省略号（不分句）
            if (char in ELLIPSIS_CHARS) {
                buffer.append(char)
                i++
                continue
            }

            // 5. 处理句子结束符
            if (char in SENTENCE_DELIMITERS) {
                buffer.append(char)

                // 只有在配对符号栈为空时才分句（不在引号或括号内）
                if (pairStack.isEmpty()) {
                    val sentence = buffer.toString().trim()
                    if (sentence.isNotEmpty()) {
                        sentences.add(sentence)
                    }
                    buffer.clear()
                }
                i++
                continue
            }

            // 6. 普通字符，直接添加
            buffer.append(char)
            i++
        }

        // 7. 处理剩余内容
        val remaining = buffer.toString().trim()
        if (remaining.isNotEmpty()) {
            sentences.add(remaining)
        }

        return sentences
    }

    /**
     * 将文本分割成句子（带调试信息）
     *
     * @param text 待分割的文本
     * @return 句子列表和调试信息
     */
    fun splitWithDebug(text: String): Pair<List<String>, String> {
        val sentences = split(text)
        val debug = buildString {
            appendLine("原文: $text")
            appendLine("分句结果 (${sentences.size} 句):")
            sentences.forEachIndexed { index, sentence ->
                appendLine("  [$index] $sentence")
            }
        }
        return sentences to debug
    }
}
