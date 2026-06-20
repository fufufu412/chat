package com.example.chat.core.agent.gateway.handler

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定 [OutputExtractor] 在 C2 弱化后的契约：
 *
 * **仅识别两种强信号**：
 *  1) ```json 代码块（LLM 显式标注是 JSON）
 *  2) 整段是裸 JSON（trim 后以 `{` 开头、以 `}` 结尾，且花括号平衡）
 *
 * **不再支持**：从自然语言中扫描第一个 `{` 兜底——避免把对话文本里偶然出现的
 * `{` 误识别为结构化数据。
 */
class OutputExtractorTest {

    private val gson = Gson()

    // ============ 代码块识别 ============

    @Test
    fun `识别 json 代码块`() {
        val text = """
            这是说明
            ```json
            {"city": "上海", "temp": 25}
            ```
            其他文字
        """.trimIndent()

        val out = OutputExtractor.extract(text, gson)

        assertEquals("上海", out["city"])
        assertEquals(25.0, out["temp"])  // gson 解析数字默认 Double
    }

    @Test
    fun `代码块内嵌套对象正常解析`() {
        val text = """
            ```json
            {"user": {"name": "Alice", "age": 30}, "active": true}
            ```
        """.trimIndent()

        val out = OutputExtractor.extract(text, gson)

        @Suppress("UNCHECKED_CAST")
        val user = out["user"] as Map<String, Any?>
        assertEquals("Alice", user["name"])
        assertEquals(true, out["active"])
    }

    @Test
    fun `多个代码块取第一个`() {
        val text = """
            ```json
            {"first": 1}
            ```
            然后
            ```json
            {"second": 2}
            ```
        """.trimIndent()

        val out = OutputExtractor.extract(text, gson)

        assertEquals(1.0, out["first"])
        assertTrue("不应解析第二个块", !out.containsKey("second"))
    }

    // ============ 裸 JSON 识别（工具直出场景） ============

    @Test
    fun `整段裸 JSON 直接解析`() {
        val text = """{"city": "上海", "lat": 31.2}"""

        val out = OutputExtractor.extract(text, gson)

        assertEquals("上海", out["city"])
        assertEquals(31.2, out["lat"])
    }

    @Test
    fun `整段裸 JSON 带前后空白也能解析`() {
        val text = "  \n  {\"city\": \"上海\"}  \n  "

        val out = OutputExtractor.extract(text, gson)

        assertEquals("上海", out["city"])
    }

    // ============ 拒绝：自然语言中夹带的 {...}（C2 修复点） ============

    @Test
    fun `拒绝_自然语言中夹带的花括号片段`() {
        // 这是 C2 修复的核心场景：之前会扫描第一个 '{' 解析，把对话文本误当 JSON
        val text = "用户在 {city: 上海} 的天气是多云"

        val out = OutputExtractor.extract(text, gson)

        assertTrue("自然语言中嵌入的 {...} 不应被识别为 JSON", out.isEmpty())
    }

    @Test
    fun `拒绝_前后有自然语言包裹的 JSON 子串`() {
        val text = "返回结果：{\"city\": \"上海\"}，请使用此数据。"

        val out = OutputExtractor.extract(text, gson)

        // 没有代码块标识、整段也不是纯 JSON（前后有文字），按 C2 契约拒绝
        assertTrue("前后有文字时不应识别为 JSON", out.isEmpty())
    }

    @Test
    fun `拒绝_花括号开头但有结尾噪声`() {
        val text = "{\"city\": \"上海\"} 仅供参考"

        val out = OutputExtractor.extract(text, gson)

        assertTrue("结尾有非空白字符时应拒绝（防 prompt 注入污染）", out.isEmpty())
    }

    @Test
    fun `拒绝_合法 JSON 后跟非法 JSON`() {
        // {"a": 1} 之后又出现一个 {，整段不是平衡的纯 JSON
        val text = "{\"a\": 1} {不合法}"

        val out = OutputExtractor.extract(text, gson)

        assertTrue("整段不是平衡的纯 JSON 应拒绝", out.isEmpty())
    }

    // ============ 其他边界 ============

    @Test
    fun `空字符串_返回空 map`() {
        assertTrue(OutputExtractor.extract("", gson).isEmpty())
    }

    @Test
    fun `纯空白_返回空 map`() {
        assertTrue(OutputExtractor.extract("   \n\t  ", gson).isEmpty())
    }

    @Test
    fun `无任何 JSON 痕迹的纯文本_返回空 map`() {
        val out = OutputExtractor.extract("已获取当前位置：上海", gson)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `代码块内 JSON 损坏_返回空 map 而非崩溃`() {
        val text = """
            ```json
            {city: 上海, ...} (语法错误)
            ```
        """.trimIndent()

        val out = OutputExtractor.extract(text, gson)

        assertTrue("解析失败应安全返回空 map", out.isEmpty())
    }

    @Test
    fun `代码块为空_返回空 map`() {
        val text = """
            ```json
            ```
        """.trimIndent()

        val out = OutputExtractor.extract(text, gson)

        assertTrue(out.isEmpty())
    }

    @Test
    fun `JSON 数组_当前实现不支持顶层数组_返回空 map`() {
        // 当前 extract 仅识别 Map 类型；顶层 JSON 数组属于不支持范围
        val text = """[1, 2, 3]"""

        val out = OutputExtractor.extract(text, gson)

        assertTrue("仅支持顶层对象", out.isEmpty())
    }

    @Test
    fun `重复修复未转义内部引号_仍能解析`() {
        // repairJsonQuotes 的兜底场景：值字符串内部含未转义引号
        val text = """{"msg": "hello "world""}"""

        val out = OutputExtractor.extract(text, gson)

        // 至少不崩，且 msg 字段存在
        assertEquals("repairJsonQuotes 应能修复并保留字段", true, out.containsKey("msg"))
    }
}
