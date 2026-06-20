package com.example.chat.core.response

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * StructuredContentExtractor 单元测试。
 *
 * 关注：
 * - 仅在含结构化块时抽取（旧版按 800 字符长度阈值，已废弃）
 * - 代码块 / 表格 / 长列表 / 块级公式能识别并替换成 <<BLOCK_N>>
 * - restore 能把占位符回填为原始结构化块，并自动补段落空行
 * - LLM 漏写占位符时，缺失的块以追加方式兜底，避免内容丢失
 * - LLM 修改了占位符前后的语气文本时，结构化内容不被污染
 */
class StructuredContentExtractorTest {

    @Test
    fun `不含结构化块时不抽取`() {
        val text = "你好。这是很短的回复。"
        val result = StructuredContentExtractor.extract(text)
        assertFalse(result.hasExtraction)
        assertEquals(text, result.placeholderText)
        assertTrue(result.blocks.isEmpty())
    }

    @Test
    fun `空白输入直接透传`() {
        val result = StructuredContentExtractor.extract("")
        assertFalse(result.hasExtraction)
        assertEquals("", result.placeholderText)
    }

    @Test
    fun `短内容含代码块也会抽取`() {
        val text = "看下这段：\n```\ncode\n```\n就这样"
        val result = StructuredContentExtractor.extract(text)
        assertTrue("短内容含代码块也应触发抽取（新版无长度阈值）", result.hasExtraction)
        assertEquals(1, result.blocks.size)
    }

    @Test
    fun `代码块被抽取为占位符`() {
        val code = """
            ```kotlin
            fun hello() {
                println("hi")
            }
            ```
        """.trimIndent()
        val text = "前面一句话\n$code\n后面一句话"
        val result = StructuredContentExtractor.extract(text)
        assertTrue("应触发抽取", result.hasExtraction)
        assertEquals(1, result.blocks.size)
        assertTrue("占位符文本应不再包含代码", !result.placeholderText.contains("fun hello()"))
        assertTrue("占位符文本应包含 <<BLOCK_1>>", result.placeholderText.contains("<<BLOCK_1>>"))
        assertTrue("原始块保留", result.blocks[0].original.contains("fun hello()"))
    }

    @Test
    fun `合法 Markdown 表格被抽取为占位符`() {
        val table = """
            | 名称 | 数量 |
            | --- | --- |
            | 苹果 | 3 |
            | 香蕉 | 5 |
        """.trimIndent()
        val text = "前面叙述\n$table\n后面叙述"
        val result = StructuredContentExtractor.extract(text)
        assertTrue(result.hasExtraction)
        assertTrue(result.placeholderText.contains("<<BLOCK_"))
        assertTrue(result.blocks.any { it.original.contains("| 苹果 | 3 |") })
    }

    @Test
    fun `没有分隔符行的伪表格不会被抽取`() {
        // 只有 | 的连续行，但没有 |---| 分隔符 → 不视为真正的 Markdown 表格
        val text = """
            前面叙述
            | 名称 | 数量 |
            | 苹果 | 3 |
            后面叙述
        """.trimIndent()
        val result = StructuredContentExtractor.extract(text)
        assertFalse("无分隔符行的伪表格不应被抽走", result.hasExtraction)
    }

    @Test
    fun `三行列表也会被抽取`() {
        val list = """
            - 第一项
            - 第二项
            - 第三项
        """.trimIndent()
        val text = "前面叙述\n$list\n后面叙述"
        val result = StructuredContentExtractor.extract(text)
        assertTrue("3 行列表应被抽取（旧版要求 5 行偏严）", result.hasExtraction)
        assertTrue(result.blocks.any { it.original.contains("- 第三项") })
    }

    @Test
    fun `两行列表不会被抽取`() {
        val text = """
            前面叙述
            - 第一项
            - 第二项
            后面叙述
        """.trimIndent()
        val result = StructuredContentExtractor.extract(text)
        assertFalse("2 行列表保持叙述化", result.hasExtraction)
    }

    @Test
    fun `块级公式被抽取为占位符`() {
        val text = "看下这个公式 \$\$E = mc^2\$\$ 很经典"
        val result = StructuredContentExtractor.extract(text)
        assertTrue(result.hasExtraction)
        assertTrue(result.blocks.any { it.original.contains("E = mc^2") })
    }

    @Test
    fun `restore 正确回填占位符`() {
        val code = "```python\nprint('a.b.c.')\nx = 1.0\n```"
        val text = "前面叙述\n$code\n后面叙述"
        val extracted = StructuredContentExtractor.extract(text)
        assertTrue(extracted.hasExtraction)

        // 模拟 LLM 返回：原样保留占位符，但前后改写语气
        val placeholder = Regex("""<<BLOCK_\d+>>""").find(extracted.placeholderText)?.value ?: ""
        val polished = "我看了下你的代码~\n${placeholder}\n这就是输出"

        val restored = StructuredContentExtractor.restore(polished, extracted.blocks)
        assertTrue("代码块原文应被回填", restored.contains("print('a.b.c.')") && restored.contains("x = 1.0"))
        assertFalse("占位符应被替换掉", restored.contains("<<BLOCK_"))
    }

    @Test
    fun `restore 在占位符紧跟文字时自动补段落空行`() {
        val table = "| a | b |\n| --- | --- |\n| 1 | 2 |"
        val text = "前面叙述\n$table\n后面叙述"
        val extracted = StructuredContentExtractor.extract(text)
        assertTrue(extracted.hasExtraction)

        // 模拟 LLM 把占位符压在一句话末尾（没有任何换行）
        val placeholder = Regex("""<<BLOCK_\d+>>""").find(extracted.placeholderText)?.value ?: ""
        val polished = "看下数据：${placeholder}就这样"

        val restored = StructuredContentExtractor.restore(polished, extracted.blocks)
        // 表格前后必须各有一个空行（至少 \n\n），否则 Markwon TablePlugin 识别失败
        val tableStart = restored.indexOf("| a | b |")
        assertTrue("表格应被回填", tableStart > 0)
        val before = restored.substring(0, tableStart)
        assertTrue("表格之前应至少含一个换行段落分隔", before.endsWith("\n\n") || before.endsWith("\n\n"))
    }

    @Test
    fun `LLM 漏写占位符时缺失块追加到末尾`() {
        val code = "```\nimportant_data\n```"
        val text = "前面叙述\n$code\n后面叙述"
        val extracted = StructuredContentExtractor.extract(text)
        assertTrue(extracted.hasExtraction)

        // 模拟 LLM 把占位符弄丢了
        val polishedWithoutPlaceholder = "我看了下，没什么特别的。"
        val restored = StructuredContentExtractor.restore(polishedWithoutPlaceholder, extracted.blocks)

        assertTrue("缺失的代码块应追加到末尾", restored.contains("important_data"))
        assertTrue("用户文本应保留", restored.contains("我看了下"))
    }

    @Test
    fun `多个块按顺序编号且各自被回填`() {
        val code = "```\ncode_a\n```"
        val table = "| a | b |\n| --- | --- |\n| 1 | 2 |"
        val text = "前面叙述\n$code\n中间一句话\n$table\n后面叙述"
        val extracted = StructuredContentExtractor.extract(text)
        // 至少应抽到 2 个块
        assertTrue("应抽到至少 2 个块", extracted.blocks.size >= 2)

        // 模拟 LLM 完整保留所有占位符
        val placeholders = Regex("""<<BLOCK_\d+>>""")
            .findAll(extracted.placeholderText)
            .map { it.value }
            .toList()
        val polished = "看~\n${placeholders.joinToString("\n")}\n就这样"

        val restored = StructuredContentExtractor.restore(polished, extracted.blocks)
        assertTrue(restored.contains("code_a"))
        assertTrue(restored.contains("| 1 | 2 |"))
        assertFalse(restored.contains("<<BLOCK_"))
    }

    @Test
    fun `restore 空块列表时直接返回原文`() {
        val polished = "纯文本回复。"
        val restored = StructuredContentExtractor.restore(polished, emptyList())
        assertEquals(polished, restored)
    }
}
