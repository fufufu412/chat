package com.example.chat.core.chat.split

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MarkdownAwareSplitStrategy 单元测试
 *
 * 验收用例（设计文档 §4.4）：
 * - 普通中文多句 → 切为 N 个 Text
 * - 含 ```代码块（跨多个标点）→ 整块作为 1 个 MarkdownBlock(FENCED_CODE)
 * - 块级 `$$公式$$` 跨句 → 整块 1 个 MarkdownBlock(BLOCK_LATEX)
 * - 列表项含句号 → 整个列表项作为 1 个 MarkdownBlock(LIST_ITEM)
 * - 代码块内含中英标点 → 内部不被切
 * - 超长代码块（>2000 字符）→ 拆为 N 个同 kind 块，按行边界
 * - 顺序保持：句子A + 代码块 + 句子B → [Text(A), MarkdownBlock, Text(B)]
 */
class MarkdownAwareSplitStrategyTest {

    private val strategy = MarkdownAwareSplitStrategy()

    @Test
    fun `普通中文多句应切为Text单元`() {
        val text = "这是第一句。这是第二句！这是第三句？"
        val units = strategy.split(text)

        assertEquals(3, units.size)
        assertTrue(units.all { it is SentenceUnit.Text })
        assertEquals("这是第一句。", (units[0] as SentenceUnit.Text).content)
        assertEquals("这是第二句！", (units[1] as SentenceUnit.Text).content)
        assertEquals("这是第三句？", (units[2] as SentenceUnit.Text).content)
    }

    @Test
    fun `fenced code block 应作为单个MarkdownBlock不被切断`() {
        val text = "这是前言。```kotlin\nval x = 1\nval y = 2\nprintln(x + y)\n```这是结语。"
        val units = strategy.split(text)

        assertEquals(3, units.size)
        assertTrue(units[0] is SentenceUnit.Text)
        assertTrue(units[1] is SentenceUnit.MarkdownBlock)
        assertTrue(units[2] is SentenceUnit.Text)

        val codeBlock = units[1] as SentenceUnit.MarkdownBlock
        assertEquals(SentenceUnit.BlockKind.FENCED_CODE, codeBlock.kind)
        assertTrue(codeBlock.content.startsWith("```kotlin"))
        assertTrue(codeBlock.content.endsWith("```"))
    }

    @Test
    fun `块级LaTeX应作为单个MarkdownBlock不被切断`() {
        val text = "这是说明。\$\$\\begin{aligned}a &= b + c\\\\d &= e - f\\end{aligned}\$\$这是补充。"
        val units = strategy.split(text)

        assertEquals(3, units.size)
        assertTrue(units[0] is SentenceUnit.Text)
        assertTrue(units[1] is SentenceUnit.MarkdownBlock)
        assertTrue(units[2] is SentenceUnit.Text)

        val latexBlock = units[1] as SentenceUnit.MarkdownBlock
        assertEquals(SentenceUnit.BlockKind.BLOCK_LATEX, latexBlock.kind)
        assertTrue(latexBlock.content.startsWith("\$\$"))
        assertTrue(latexBlock.content.endsWith("\$\$"))
    }

    @Test
    fun `列表项含句号应作为单个MarkdownBlock不被切断`() {
        val text = "这是开头。\n- 第一项内容。\n- 第二项内容！\n\n这是结尾。"
        val units = strategy.split(text)

        // 预期：开头Text + 列表MarkdownBlock + 结尾Text
        assertTrue(units.size >= 2)
        val listBlock = units.filterIsInstance<SentenceUnit.MarkdownBlock>()
            .firstOrNull { it.kind == SentenceUnit.BlockKind.LIST_ITEM }
        assertTrue(listBlock != null)
        assertTrue(listBlock!!.content.contains("第一项内容。"))
        assertTrue(listBlock.content.contains("第二项内容！"))
    }

    @Test
    fun `代码块内含标点不应被切断`() {
        val text = "```python\n# 这是一个注释！\nprint('Hello, World!')\nx = 1 + 2; y = 3\n```"
        val units = strategy.split(text)

        assertEquals(1, units.size)
        assertTrue(units[0] is SentenceUnit.MarkdownBlock)
        val block = units[0] as SentenceUnit.MarkdownBlock
        assertEquals(SentenceUnit.BlockKind.FENCED_CODE, block.kind)
        // 内部标点（！'!;）完整保留
        assertTrue(block.content.contains("！"))
        assertTrue(block.content.contains("!"))
        assertTrue(block.content.contains(";"))
    }

    @Test
    fun `超长代码块应按行拆为多个同kind块`() {
        // 构造 >2000 字符的代码块
        val lines = mutableListOf("```kotlin")
        for (i in 1..100) {
            lines.add("// Line $i: " + "x".repeat(20))
        }
        lines.add("```")
        val longCode = lines.joinToString("\n")

        assertTrue(longCode.length > 2000)

        val units = MarkdownAwareSplitStrategy(maxAtomicChars = 500).split(longCode)

        assertTrue(units.size > 1)
        assertTrue(units.all { it is SentenceUnit.MarkdownBlock })
        assertTrue(units.all { (it as SentenceUnit.MarkdownBlock).kind == SentenceUnit.BlockKind.FENCED_CODE })
        // 每块不超过阈值（允许最后一块略超）
        units.filterIsInstance<SentenceUnit.MarkdownBlock>().forEach { block ->
            assertTrue(block.content.length <= 600) // 略超阈值（行边界）
        }
    }

    @Test
    fun `顺序保持_句子_代码块_句子`() {
        val text = "句子A。```code\nblock\n```句子B。"
        val units = strategy.split(text)

        assertEquals(3, units.size)
        assertTrue(units[0] is SentenceUnit.Text)
        assertTrue(units[1] is SentenceUnit.MarkdownBlock)
        assertTrue(units[2] is SentenceUnit.Text)

        val textA = (units[0] as SentenceUnit.Text).content
        val textB = (units[2] as SentenceUnit.Text).content
        assertTrue(textA.contains("句子A"))
        assertTrue(textB.contains("句子B"))
    }

    @Test
    fun `标题行应作为MarkdownBlock`() {
        val text = "## 这是标题\n这是正文。"
        val units = strategy.split(text)

        assertTrue(units.any { it is SentenceUnit.MarkdownBlock && it.kind == SentenceUnit.BlockKind.HEADING })
    }

    @Test
    fun `引用块应作为MarkdownBlock`() {
        val text = "> 这是引用。\n> 引用续行。\n\n这是正文。"
        val units = strategy.split(text)

        val quoteBlock = units.filterIsInstance<SentenceUnit.MarkdownBlock>()
            .firstOrNull { it.kind == SentenceUnit.BlockKind.BLOCKQUOTE }
        assertTrue(quoteBlock != null)
        assertTrue(quoteBlock!!.content.contains("引用"))
    }

    @Test
    fun `空文本返回空列表`() {
        val units = strategy.split("")
        assertTrue(units.isEmpty())

        val units2 = strategy.split("   ")
        assertTrue(units2.isEmpty())
    }

    @Test
    fun `markdown表格应作为单个MarkdownBlock不被切断`() {
        val text = "这是说明。\n| 名称 | 年龄 |\n|------|------|\n| 张三 | 25 |\n| 李四 | 30 |\n\n这是结尾。"
        val units = strategy.split(text)

        val tableBlock = units.filterIsInstance<SentenceUnit.MarkdownBlock>()
            .firstOrNull { it.kind == SentenceUnit.BlockKind.TABLE }
        assertTrue("应找到 TABLE 类型的 MarkdownBlock", tableBlock != null)
        assertTrue(tableBlock!!.content.contains("张三"))
        assertTrue(tableBlock.content.contains("李四"))
        assertTrue(tableBlock.content.contains("|------|"))
    }

    @Test
    fun `表格内含句号不应被分句`() {
        val text = "| 步骤 | 说明 |\n|------|------|\n| 1 | 打开应用。|\n| 2 | 点击设置。|"
        val units = strategy.split(text)

        assertEquals("整个表格应为单个单元", 1, units.size)
        assertTrue(units[0] is SentenceUnit.MarkdownBlock)
        val block = units[0] as SentenceUnit.MarkdownBlock
        assertEquals(SentenceUnit.BlockKind.TABLE, block.kind)
        assertTrue(block.content.contains("打开应用。"))
        assertTrue(block.content.contains("点击设置。"))
    }

    @Test
    fun `水平分割线应作为原子块`() {
        val text = "上文内容。\n\n---\n\n下文内容。"
        val units = strategy.split(text)

        val hrBlock = units.filterIsInstance<SentenceUnit.MarkdownBlock>()
            .firstOrNull { it.kind == SentenceUnit.BlockKind.HORIZONTAL_RULE }
        assertTrue("应找到 HORIZONTAL_RULE 类型的 MarkdownBlock", hrBlock != null)
        assertEquals("---", hrBlock!!.content.trim())
    }

    @Test
    fun `顺序保持_文本_表格_文本`() {
        val text = "前言。\n| A | B |\n|---|---|\n| 1 | 2 |\n后语。"
        val units = strategy.split(text)

        assertTrue(units.size >= 3)
        assertTrue(units[0] is SentenceUnit.Text)
        assertTrue(units[1] is SentenceUnit.MarkdownBlock)
        assertTrue(units.last() is SentenceUnit.Text)
        assertTrue((units[0] as SentenceUnit.Text).content.contains("前言"))
        assertTrue((units.last() as SentenceUnit.Text).content.contains("后语"))
    }
}