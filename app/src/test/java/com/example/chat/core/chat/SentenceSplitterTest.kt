package com.example.chat.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SentenceSplitter 单元测试。
 *
 * 覆盖：
 * - 纯文本按 `。！？.!?` 拆句
 * - `；…，、：` 不拆
 * - Markdown 块（代码 / 表格 / 列表 / 引用 / 标题）整块保留
 * - 块与文本混合
 * - 边界：空 / 全空白 / 极短
 */
class SentenceSplitterTest {

    // ─────────── 纯文本拆句 ───────────

    @Test
    fun `中文句号拆句`() {
        val text = "今天天气不错。我们去散步吧。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("今天天气不错。", "我们去散步吧。"), out)
    }

    @Test
    fun `感叹号问号拆句`() {
        val text = "真的吗？太好了！我们走吧。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("真的吗？", "太好了！", "我们走吧。"), out)
    }

    @Test
    fun `英文句末标点拆句`() {
        val text = "Hello world. How are you? I am fine!"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("Hello world.", "How are you?", "I am fine!"), out)
    }

    @Test
    fun `分号不拆`() {
        val text = "第一项；第二项；第三项。"
        val out = SentenceSplitter.DEFAULT.split(text)
        // 分号不在终止符集合中，整段视为一句
        assertEquals(listOf("第一项；第二项；第三项。"), out)
    }

    @Test
    fun `省略号不拆`() {
        val text = "我想说…可是不知道怎么开口。算了。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("我想说…可是不知道怎么开口。", "算了。"), out)
    }

    @Test
    fun `英文三连点省略号作为终止符拆句`() {
        // "..." 三个连续英文句点作为整体终止符，吸入当前句后切分
        val text = "我想说...可是不知道怎么开口。算了。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("我想说...", "可是不知道怎么开口。", "算了。"), out)
    }

    @Test
    fun `英文三连点省略号在句末拆句`() {
        // "..." 出现在句末，作为终止符拆分
        val text = "就这样...后来再说吧。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("就这样...", "后来再说吧。"), out)
    }

    @Test
    fun `英文三连点省略号后跟右引号吸入当前句`() {
        // "..." 后跟右引号，引号应吸入当前句
        val text = "他说\"就这样...\"然后走了。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("他说\"就这样...\"", "然后走了。"), out)
    }

    @Test
    fun `逗号顿号冒号不拆`() {
        val text = "苹果，香蕉、橙子：都买。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("苹果，香蕉、橙子：都买。"), out)
    }

    @Test
    fun `右引号跟随上一句`() {
        val text = "他说「你来了」。我点了点头。"
        val out = SentenceSplitter.DEFAULT.split(text)
        // 句号本身已经把句子切开；右书名号 / 引号在前一句尾的情况已通过 CLOSING_PUNCT 处理
        // 这里测的是"。"后面没有右引号的常见场景
        assertEquals(listOf("他说「你来了」。", "我点了点头。"), out)
    }

    @Test
    fun `标点后跟右括号被吸入当前句`() {
        // "好。)" 中 ")" 应该跟随上一句，不该独占
        val text = "他笑了(很开心。)然后离开。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("他笑了(很开心。)", "然后离开。"), out)
    }

    @Test
    fun `双换行作为段落切分`() {
        val text = "第一段没有句号\n\n第二段也没有句号"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("第一段没有句号", "第二段也没有句号"), out)
    }

    @Test
    fun `无终止符的短句作为单段返回`() {
        val text = "嗯"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("嗯"), out)
    }

    // ─────────── 边界 ───────────

    @Test
    fun `空字符串返回空列表`() {
        assertTrue(SentenceSplitter.DEFAULT.split("").isEmpty())
    }

    @Test
    fun `全空白返回空列表`() {
        assertTrue(SentenceSplitter.DEFAULT.split("   \n\n  \t").isEmpty())
    }

    // ─────────── Markdown 块整块保留 ───────────

    @Test
    fun `代码块整块作为一段`() {
        val text = """
            这是一段说明。
            ```kotlin
            fun hello() {
                println("hi")
            }
            ```
            后面继续聊。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        assertEquals("这是一段说明。", out[0])
        assertTrue("代码块应整块保留", out[1].startsWith("```kotlin") && out[1].endsWith("```"))
        assertEquals("后面继续聊。", out[2])
    }

    @Test
    fun `表格整块作为一段不被句号切`() {
        val text = """
            数据如下。
            | 名称 | 数量 |
            | --- | --- |
            | 苹果 | 3 |
            | 香蕉 | 5 |
            就这些。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        assertEquals("数据如下。", out[0])
        // 表格块包含至少 4 行 |...|
        assertTrue("表格块应包含表头", out[1].contains("| 名称 | 数量 |"))
        assertTrue("表格块应包含数据", out[1].contains("| 苹果 | 3 |"))
        assertEquals("就这些。", out[2])
    }

    @Test
    fun `长列表整块作为一段`() {
        val text = """
            清单。
            - 第一项
            - 第二项
            - 第三项
            完毕。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        assertEquals("清单。", out[0])
        assertTrue(out[1].contains("- 第一项"))
        assertTrue(out[1].contains("- 第三项"))
        assertEquals("完毕。", out[2])
    }

    @Test
    fun `数字列表整块作为一段`() {
        val text = """
            步骤。
            1. 打开
            2. 编辑
            3. 保存
            完成。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        assertEquals("步骤。", out[0])
        assertTrue(out[1].contains("1. 打开"))
        assertTrue(out[1].contains("3. 保存"))
        assertEquals("完成。", out[2])
    }

    @Test
    fun `引用块整块作为一段`() {
        val text = """
            他说道。
            > 这是引用
            > 也在引用里
            然后呢。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        assertEquals("他说道。", out[0])
        assertTrue(out[1].contains("> 这是引用"))
        assertEquals("然后呢。", out[2])
    }

    @Test
    fun `标题行单独作为一段`() {
        val text = """
            介绍。
            ## 标题二
            正文。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        assertEquals("介绍。", out[0])
        assertEquals("## 标题二", out[1])
        assertEquals("正文。", out[2])
    }

    // ─────────── 复杂混合 ───────────

    @Test
    fun `代码块包含句号不被误切`() {
        val text = """
            看代码。
            ```python
            print("a.b.c.")
            x = 1.0
            ```
            就这样。
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(3, out.size)
        // 关键：代码块内的多个 "." 不应触发拆分
        assertTrue("代码块整块保留", out[1].contains("print(\"a.b.c.\")") && out[1].contains("x = 1.0"))
    }

    @Test
    fun `多段纯文本被句号正确拆开`() {
        val text = "你好啊！最近怎么样？我挺好的。你呢？"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("你好啊！", "最近怎么样？", "我挺好的。", "你呢？"), out)
    }

    @Test
    fun `代码块前后多句话各自拆分`() {
        val text = """
            第一句。第二句。
            ```
            code
            here
            ```
            第三句！第四句？
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(5, out.size)
        assertEquals("第一句。", out[0])
        assertEquals("第二句。", out[1])
        assertTrue(out[2].startsWith("```") && out[2].endsWith("```"))
        assertEquals("第三句！", out[3])
        assertEquals("第四句？", out[4])
    }

    @Test
    fun `表格中带感叹号不被切碎`() {
        val text = """
            | 列1 | 列2 |
            | --- | --- |
            | 哇! | 真的? |
        """.trimIndent()
        val out = SentenceSplitter.DEFAULT.split(text)
        // 整段都是表格，应该只有一段
        assertEquals(1, out.size)
        assertTrue(out[0].contains("| 哇! | 真的? |"))
    }

    // ─────────── 连续标点作为整体 ───────────

    @Test
    fun `连续感叹号作为整体不拆分`() {
        val text = "太棒了！！！"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("太棒了！！！"), out)
    }

    @Test
    fun `连续句号作为整体不拆分`() {
        val text = "好吧。。。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("好吧。。。"), out)
    }

    @Test
    fun `混合连续标点作为整体不拆分`() {
        val text = "什么！？！真的吗！？"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("什么！？！", "真的吗！？"), out)
    }

    @Test
    fun `连续标点后跟右引号吸入当前句`() {
        val text = "他说「太棒了！！！」然后走了。"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("他说「太棒了！！！」", "然后走了。"), out)
    }

    @Test
    fun `连续英文感叹号作为整体不拆分`() {
        val text = "Wow!!! That is amazing!!!"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("Wow!!!", "That is amazing!!!"), out)
    }

    @Test
    fun `连续标点中间穿插文本正常拆分`() {
        val text = "太好了！！！真的吗？当然！"
        val out = SentenceSplitter.DEFAULT.split(text)
        assertEquals(listOf("太好了！！！", "真的吗？", "当然！"), out)
    }

}
