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
 * - 缩进代码块 / 行尾硬换行 / `\$` 转义 / preprocess 单入口
 */
class MarkdownPreprocessorTest {

    // ==================== normalizeNewlines ====================

    @Test
    fun `normalizeNewlines 应折叠多余空行`() {
        // 现行规范（见 MarkdownPreprocessor.EXCESS_NEWLINES 的注释）：
        // 3+ 连续换行折叠为「一个空行」（\n\n），而不是合并为单个 \n。
        // 原因：表格 / 列表 / 代码块前后必须保留 blank line 才能被 Markwon 正确解析；
        //       折叠成单个 \n 会让结构化块塌成段落（注释明确禁止）。
        val input = "第一行。\n\n\n\n第二行。"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        assertEquals("第一行。\n\n第二行。", output)
    }

    @Test
    fun `normalizeNewlines 应清空纯空白行`() {
        // 用 2 空格行(仍属"纯空白"垃圾行)而不用 4 空格/tab,
        // 因为 4 空格或 tab 行已被升级为 INDENT_CODE 占位保护,不应清空
        // 折叠后：清空 2 个空白行 → 剩 4 个连续 \n → 折叠为 \n\n（一个空行）
        val input = "第一行。\n  \n  \n第二行。"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        assertEquals("第一行。\n\n第二行。", output)
    }

    @Test
    fun `normalizeNewlines 应trim首尾空白`() {
        // 首尾 2 空格不是 4 空格, 走 trim 路径
        val input = "  \n第一行。\n第二行。\n  "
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

    // ==================== Phase 2: 缩进代码块 / 硬换行 / 转义 / 单入口 ====================

    @Test
    fun `normalizeNewlines 应保护4空格缩进代码块`() {
        val input = "前言。\n    if (x) {\n        return y;\n    }\n结语。"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        // 4 空格缩进的代码块应原样保留
        assertTrue(output.contains("    if (x) {"))
        assertTrue(output.contains("        return y;"))
    }

    @Test
    fun `normalizeNewlines 应保护行尾两空格硬换行`() {
        // "第一行  \n  \n  \n第二行"：中间两行为 "2 空格 + 换行" 硬换行,不应被清空
        val input = "第一行  \n  \n  \n第二行"
        val output = MarkdownPreprocessor.normalizeNewlines(input)
        // 硬换行被保护, 文本中应包含尾部 2 空格 + 换行
        assertTrue("应保留第一行尾部硬换行", output.contains("第一行  \n"))
    }

    @Test
    fun `upgradeInlineLatex 美元符被反斜杠转义时不应识别为公式`() {
        val input = "价格 \\\$3.14 美金"
        val output = MarkdownPreprocessor.upgradeInlineLatex(input)
        // `\$` 被转义, 不应升级
        assertEquals(input, output)
    }

    @Test
    fun `preprocess 单入口等价于两步串行`() {
        val input = "公式 \$x = 1\$。\n\n\n\n代码：\n```kotlin\nval a = 1\n```"
        val single = MarkdownPreprocessor.preprocess(input)
        val twoStep = MarkdownPreprocessor.upgradeInlineLatex(
            MarkdownPreprocessor.normalizeNewlines(input)
        )
        assertEquals(twoStep, single)
    }
}