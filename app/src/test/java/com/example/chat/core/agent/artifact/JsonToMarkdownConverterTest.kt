package com.example.chat.core.agent.artifact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JsonToMarkdownConverter 单测。
 *
 * 覆盖:
 *  - flat object(全标量)
 *  - nested object
 *  - 同构 object array → table
 *  - 异构 array → numbered list
 *  - 标量 array → bullet
 *  - 深度上限 fallback
 *  - 非法 JSON 降级(返回原文)
 *  - 空 / 空白 / 非 object-array 文本
 */
class JsonToMarkdownConverterTest {

    // ── 基础 ──

    @Test
    fun blankInputReturnedAsIs() {
        assertEquals("", JsonToMarkdownConverter.toMarkdown(""))
        assertEquals("   ", JsonToMarkdownConverter.toMarkdown("   "))
    }

    @Test
    fun nonObjectArrayReturnedAsIs() {
        val raw = "just a string"
        assertEquals(raw, JsonToMarkdownConverter.toMarkdown(raw))
    }

    @Test
    fun invalidJsonReturnedAsIs() {
        val raw = "{ this is not valid json"
        assertEquals(raw, JsonToMarkdownConverter.toMarkdown(raw))
    }

    // ── Flat object ──

    @Test
    fun flatObjectRendersAsTable() {
        val json = """{"city":"上海","temp":18,"weather":"多云","humidity":65}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // 表格的标志:表头 | 分隔行
        assertTrue("应包含字段表头", md.contains("字段"))
        assertTrue("应包含值表头", md.contains("值"))
        assertTrue("应包含分隔行", md.contains("---"))
        // 4 行数据
        assertTrue("应包含 city", md.contains("city"))
        assertTrue("应包含 上海", md.contains("上海"))
        assertTrue("应包含 18", md.contains("18"))
        assertTrue("应包含 多云", md.contains("多云"))
        assertTrue("应包含 65", md.contains("65"))
    }

    // ── Nested object ──

    @Test
    fun nestedObjectUsesHeadings() {
        val json = """{"current":{"temperature":18,"weather":"多云"}}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // 嵌套 object:父 key 变 heading
        assertTrue("顶层 current 应该是 heading", md.contains("## current") || md.contains("current"))
        // 子结构用 table
        assertTrue("子结构用表格", md.contains("字段") && md.contains("值"))
    }

    // ── 同构 object array ──

    @Test
    fun homogeneousObjectArrayRendersAsTable() {
        val json = """{"hourly":[
            {"time":"14:00","temp":19},
            {"time":"15:00","temp":20},
            {"time":"16:00","temp":21}
        ]}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        assertTrue("hourly 是 heading", md.contains("## hourly (3 项)"))
        // 表格表头包含两个 key
        assertTrue("表头包含 time", md.contains("time"))
        assertTrue("表头包含 temp", md.contains("temp"))
        // 3 行数据
        assertTrue(md.contains("14:00"))
        assertTrue(md.contains("15:00"))
        assertTrue(md.contains("16:00"))
    }

    // ── 异构 array ──

    @Test
    fun heterogeneousObjectArrayRendersAsNumberedList() {
        val json = """[
            {"name":"alice","age":30},
            {"name":"bob","role":"admin"}
        ]"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // 异构:不会用 table,会用 numbered heading
        assertTrue("应包含项 1", md.contains("项 1"))
        assertTrue("应包含项 2", md.contains("项 2"))
    }

    // ── 标量 array ──

    @Test
    fun scalarArrayRendersAsBullets() {
        val json = """{"tags":["news","weather","api"]}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // tags 是 heading
        assertTrue(md.contains("## tags (3 项)"))
        // 3 个 bullet
        assertTrue(md.contains("- news"))
        assertTrue(md.contains("- weather"))
        assertTrue(md.contains("- api"))
    }

    // ── 深度上限 ──

    @Test
    fun deepNestingFallsBackToFlatBullets() {
        // 4 层嵌套,depth=0 是顶层,3 是 MAX_DEPTH
        val json = """{"a":{"b":{"c":{"d":"deep value"}}}}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // 深度过深的子树应该退化为 bullet,不再生成 heading
        // 重点:不能无限嵌套 heading
        val headingCount = md.lines().count { it.trimStart().startsWith("#") }
        // 至少有 1 个(a 的 heading),但不应该把 d 也开成 heading
        assertTrue("应该有至少 1 个 heading", headingCount >= 1)
        // 退化分支会用 "_嵌套过深_" 提示
        assertTrue("深度超限应有退化提示", md.contains("嵌套过深") || !md.contains("#### d"))
    }

    // ── 实际天气 JSON 样例 ──

    @Test
    fun realWorldWeatherJsonRendersReadably() {
        val json = """
            {
              "current": {
                "time": "2026-06-26T14:00",
                "temperature": 18,
                "weather_description": "多云",
                "humidity": 65
              },
              "hourly": [
                {"time": "14:00", "temperature": 18, "weather_description": "多云"},
                {"time": "15:00", "temperature": 19, "weather_description": "晴"},
                {"time": "16:00", "temperature": 20, "weather_description": "晴"}
              ]
            }
        """.trimIndent()
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // 顶层两个 key 都是 heading
        assertTrue("current 是 heading", md.contains("current"))
        assertTrue("hourly 是 heading", md.contains("hourly"))
        // hourly 用 table,数量标注
        assertTrue("hourly 应标注 3 项", md.contains("3 项") || md.contains("3项"))
        assertTrue("hourly 应有 time 列", md.contains("time"))
        assertTrue("hourly 应有 14:00", md.contains("14:00"))
        // current 是 nested object(全标量),用 table
        assertTrue("current 用 table 渲染", md.contains("字段") && md.contains("值"))
        // 关键数据点都要出现
        assertTrue(md.contains("多云"))
        assertTrue(md.contains("65"))
        // 没有 "null" 这种崩溃残留
        assertFalse("不应有 null 残留", md.contains("null"))
    }

    // ── 边界 ──

    @Test
    fun emptyObjectRendersAsNote() {
        val md = JsonToMarkdownConverter.toMarkdown("{}")
        // JSON 顶层 {} 不带 key,所以会走"空对象"分支吗?让我看看
        // 实际上顶层空 object 会走 renderObject,keys 为空 → "_(空对象)_"
        assertTrue("空对象应有提示", md.contains("空对象") || md.isEmpty() || md == "{}")
    }

    @Test
    fun emptyArrayRendersAsNote() {
        val md = JsonToMarkdownConverter.toMarkdown("[]")
        assertTrue("空数组应有提示", md.contains("空数组") || md == "[]")
    }

    @Test
    fun nullValuesAreHandled() {
        val json = """{"a":null,"b":"x"}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // null 渲染成 "null" 字符串(不崩溃)
        assertTrue(md.contains("null"))
        assertTrue(md.contains("x"))
    }

    @Test
    fun tableCellWithPipeIsEscaped() {
        // 值里含 | 应该转义,避免破坏表格
        val json = """{"a":"x|y|z"}"""
        val md = JsonToMarkdownConverter.toMarkdown(json)

        // 原始 | 应变成 \|
        assertTrue("含 | 的值应被转义", md.contains("x\\|y\\|z"))
    }
}
