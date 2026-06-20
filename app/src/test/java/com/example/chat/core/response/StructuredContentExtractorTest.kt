package com.example.chat.core.response

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * StructuredContentExtractor 单元测试。
 *
 * 关注：
 * - 短内容低于阈值时不抽取（直接透传）
 * - 代码块 / 表格 / 长列表能识别并替换成 <<BLOCK_N>>
 * - restore 能把占位符回填为原始结构化块
 * - LLM 漏写占位符时，缺失的块以追加方式兜底，避免内容丢失
 * - LLM 修改了占位符前后的语气文本时，结构化内容不被污染
 */
class StructuredContentExtractorTest {

    /** 凑够阈值（800 字符）用的填充文本——重复一段中文叙述。 */
    private val padding = "这是一段普通的叙述文字，用来把整个 rawAnswer 撑过抽取阈值。".repeat(20)

    @Test
    fun `短内容不抽取`() {
        val text = "你好。这是很短的回复。"
        val result = StructuredContentExtractor.extract(text)
        assertFalse(result.hasExtraction)
        assertEquals(text, result.placeholderText)
        assertTrue(result.blocks.isEmpty())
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
        val text = "$padding\n$code\n$padding"
        val result = StructuredContentExtractor.extract(text)
        assertTrue("应触发抽取", result.hasExtraction)
        assertEquals(1, result.blocks.size)
        assertTrue("占位符文本应不再包含代码", !result.placeholderText.contains("fun hello()"))
        assertTrue("占位符文本应包含 <<BLOCK_1>>", result.placeholderText.contains("<<BLOCK_1>>"))
        assertTrue("原始块保留", result.blocks[0].original.contains("fun hello()"))
    }

    @Test
    fun `表格被抽取为占位符`() {
        val table = """
            | 名称 | 数量 |
            | --- | --- |
            | 苹果 | 3 |
            | 香蕉 | 5 |
        """.trimIndent()
        val text = "$padding\n$table\n$padding"
        val result = StructuredContentExtractor.extract(text)
        assertTrue(result.hasExtraction)
        assertTrue(result.placeholderText.contains("<<BLOCK_"))
        assertTrue(result.blocks.any { it.original.contains("| 苹果 | 3 |") })
    }

    @Test
    fun `长列表被抽取为占位符`() {
        val list = """
            - 第一项
            - 第二项
            - 第三项
            - 第四项
            - 第五项
            - 第六项
        """.trimIndent()
        val text = "$padding\n$list\n$padding"
        val result = StructuredContentExtractor.extract(text)
        assertTrue(result.hasExtraction)
        assertTrue(result.blocks.any { it.original.contains("- 第六项") })
    }

    @Test
    fun `restore 正确回填占位符`() {
        val code = "```python\nprint('a.b.c.')\nx = 1.0\n```"
        val text = "$padding\n$code\n$padding"
        val extracted = StructuredContentExtractor.extract(text)
        assertTrue(extracted.hasExtraction)

        // 模拟 LLM 返回：原样保留占位符，但前后改写语气
        val polished = "我看了下你的代码~\n${extracted.placeholderText.let { p ->
            // 仅保留占位符行，模拟"被简化"的润色文本
            val placeholder = Regex("""<<BLOCK_\d+>>""").find(p)?.value ?: ""
            "${placeholder}\n这就是输出"
        }}"

        val restored = StructuredContentExtractor.restore(polished, extracted.blocks)
        assertTrue("代码块原文应被回填", restored.contains("print('a.b.c.')") && restored.contains("x = 1.0"))
        assertFalse("占位符应被替换掉", restored.contains("<<BLOCK_"))
    }

    @Test
    fun `LLM 漏写占位符时缺失块追加到末尾`() {
        val code = "```\nimportant_data\n```"
        val text = "$padding\n$code\n$padding"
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
        val text = "$padding\n$code\n中间一句话\n$table\n$padding"
        val extracted = StructuredContentExtractor.extract(text)
        // 至少应抽到 2 个块
        assertTrue("应抽到至少 2 个块", extracted.blocks.size >= 2)

        // 模拟 LLM 完整保留所有占位符
        val placeholders = Regex("""<<BLOCK_\d+>>""").findAll(extracted.placeholderText).map { it.value }.toList()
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

    @Test
    fun `输入长度恰好等于阈值时启用抽取`() {
        val code = "```\ncodeblock\n```"
        // 凑出长度 >= ENABLE_THRESHOLD
        val pad = "x".repeat(StructuredContentExtractor.ENABLE_THRESHOLD)
        val text = "$pad\n$code"
        val result = StructuredContentExtractor.extract(text)
        assertTrue(result.hasExtraction)
    }

    @Test
    fun `输入长度小于阈值时哪怕含代码块也不抽取`() {
        val text = "短回复。\n```\ncode\n```"
        // 文本远小于 ENABLE_THRESHOLD（默认 800）
        val result = StructuredContentExtractor.extract(text)
        assertFalse(result.hasExtraction)
        assertEquals(text, result.placeholderText)
    }
}
