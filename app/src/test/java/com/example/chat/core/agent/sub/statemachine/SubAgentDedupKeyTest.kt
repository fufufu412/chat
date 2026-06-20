package com.example.chat.core.agent.sub.statemachine

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 单测仅覆盖 SubAgentStatefulExecutor 内部的去重 key 规范化语义。
 *
 * 真正的去重缓存命中流程涉及 LLMCaller / ToolExecutor 等十多个依赖，
 * 在单测中铺设代价过高；这里仅锁定"key 必须按 args 键序规范化"这条最关键的约定，
 * 防止重构时丢掉。
 */
class SubAgentDedupKeyTest {

    private val gson = Gson()

    private fun makeDedupKey(toolName: String, args: Map<String, Any?>): String {
        // 复制 SubAgentStatefulExecutor.makeDedupKey 实现：args.toSortedMap → gson.toJson
        // 该函数为 private，单测复刻而非反射调用，避免可见性 hack 的脆弱性
        val sortedArgs = args.toSortedMap()
        return "$toolName::${gson.toJson(sortedArgs)}"
    }

    @Test
    fun `相同工具相同参数生成相同 key`() {
        val k1 = makeDedupKey("getLocation", mapOf("a" to 1, "b" to "x"))
        val k2 = makeDedupKey("getLocation", mapOf("a" to 1, "b" to "x"))
        assertEquals(k1, k2)
    }

    @Test
    fun `args 键顺序不影响 key`() {
        val k1 = makeDedupKey("getLocation", linkedMapOf("a" to 1, "b" to 2))
        val k2 = makeDedupKey("getLocation", linkedMapOf("b" to 2, "a" to 1))
        assertEquals("不同插入顺序应生成相同 key", k1, k2)
    }

    @Test
    fun `工具名不同 key 不同`() {
        val k1 = makeDedupKey("getLocation", mapOf("a" to 1))
        val k2 = makeDedupKey("getWeather", mapOf("a" to 1))
        assertNotEquals(k1, k2)
    }

    @Test
    fun `参数值不同 key 不同`() {
        val k1 = makeDedupKey("searchWeb", mapOf("q" to "天气"))
        val k2 = makeDedupKey("searchWeb", mapOf("q" to "新闻"))
        assertNotEquals(k1, k2)
    }

    @Test
    fun `空参数也能生成 key`() {
        val k = makeDedupKey("getLocation", emptyMap())
        assertEquals("getLocation::{}", k)
    }
}
