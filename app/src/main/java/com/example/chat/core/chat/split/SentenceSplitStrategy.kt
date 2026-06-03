package com.example.chat.core.chat.split

/**
 * 分句策略：将模型回复文本拆分为分句单元（每个单元 = 一个气泡的渲染内容）。
 *
 * 设计目标：
 * 1. 保护 markdown 原子块（fenced code / 块级 LaTeX / 列表项 / 标题 / 引用 / 表格）完整性
 * 2. 剩余纯文本按标点 + 配对符号分句（与 [SentenceSplitter] 行为一致）
 * 3. 单元按出现顺序还原
 *
 * 预留扩展点：未来可注入英文 / 中英混排的策略实现，调用方无须感知。
 */
fun interface SentenceSplitStrategy {
    /** 将文本拆分为分句单元（每个单元 = 一个气泡的渲染内容） */
    fun split(text: String): List<SentenceUnit>
}

/**
 * 分句单元。`Text` 表示普通文本，`MarkdownBlock` 表示一个不可切分的原子块。
 * 每个单元最终都会构造成一个独立的 [com.example.chat.ui.chat.ChatUiMessage]。
 */
sealed class SentenceUnit {
    abstract val content: String

    data class Text(override val content: String) : SentenceUnit()
    data class MarkdownBlock(
        override val content: String,
        val kind: BlockKind,
    ) : SentenceUnit()

    enum class BlockKind { FENCED_CODE, BLOCK_LATEX, HEADING, LIST_ITEM, BLOCKQUOTE, TABLE, HORIZONTAL_RULE }
}
