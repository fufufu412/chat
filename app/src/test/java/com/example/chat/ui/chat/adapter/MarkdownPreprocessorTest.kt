package com.example.chat.ui.chat.adapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MarkdownPreprocessor 单元测试
 *
 * 验收用例（设计文档 §6.4）：
 * - normalizeNewlines：多余空行折叠、纯空白行清空、首尾 trim、围栏代码块内空行/缩进原样保留
 * - upgradeInlineLatex：`$x$` → `$$x$$`、已成对 `$$x$$` 不重复包裹、块级占位保护、跨行 `$x\ny$` 不识别
 */
class MarkdownPreprocessorTest {

    // ==================== normalizeNewlines ====================

    @Test
    fun `normalizeNewlines 应折叠多余空行`() {
        val input = "第一行。\n\n\n\n第二行。"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        assertEquals("第一行。\n\n第二行。", output)
    }

    @Test
    fun `normalizeNewlines 应清空纯空白行`() {
        val input = "第一行。\n    \n\t\t\n第二行。"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        assertEquals("第一行。\n\n第二行。", output)
    }

    @Test
    fun `normalizeNewlines 应trim首尾空白`() {
        val input = "   \n第一行。\n第二行。\n   "
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        assertEquals("第一行。\n第二行。", output)
    }

    @Test
    fun `normalizeNewlines 应保护围栏代码块内空行和缩进`() {
        val input = "前言。\n```kotlin\nfun main() {\n    println(1)\n\n    println(2)\n}\n```结语。"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        // 代码块内的空行和缩进应完整保留
        assertTrue(output.contains("    println(1)"))
        assertTrue(output.contains("\n\n    println(2)"))
    }

    @Test
    fun `normalizeNewlines 空输入应返回空`() {
        val output = MarkdownPreprocessor.normalizeNewlines("")
        assertEquals("", output)
    }

    // ==================== upgradeInlineLatex ====================

    @Test
    fun `upgradeInlineLatex 应将单美元包裹为双美元`() {
        val input = "公式 \$x = 1\$ 显示。"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        assertEquals("公式 \$\$x = 1\$\$ 显示。", output)
    }

    @Test
    fun `upgradeInlineLatex 已成对双美元不应重复包裹`() {
        val input = "公式 \$\$x = 1\$\$ 显示。"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        assertEquals("公式 \$\$x = 1\$\$ 显示。", output)
    }

    @Test
    fun `upgradeInlineLatex 块级公式应保护不被二次处理`() {
        val input = "\$\$\\begin{matrix}a & b\\\\c & d\\end{matrix}\$\$ 和行内 \$n\$ 。"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        // 块级公式保持原样，行内公式升级
        assertTrue(output.contains("\$\$\\begin{matrix}"))
        assertTrue(output.contains("\$\$ 和行内 \$\$n\$\$"))
    }

    @Test
    fun `upgradeInlineLatex 跨行单美元不应识别`() {
        val input = "公式 \$x\ny\$ 不应识别。"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        // 跨行不识别，保持原样
        assertEquals(input, output)
    }

    @Test
    fun `upgradeInlineLatex 无美元符号应原样返回`() {
        val input = "普通文本无公式。"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        assertEquals(input, output)
    }

    @Test
    fun `upgradeInlineLatex 多个行内公式应全部升级`() {
        val input = "\$a\$ 和 \$b\$ 以及 \$c\$。"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        assertEquals("\$\$a\$\$ 和 \$\$b\$\$ 以及 \$\$c\$\$。", output)
    }
}