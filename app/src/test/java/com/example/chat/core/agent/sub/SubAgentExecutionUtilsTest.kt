package com.example.chat.core.agent.sub

import com.example.chat.core.agent.gateway.handler.DotPathResolver
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定 [SubAgentExecutionUtils.aggregateStructuredOutput] 的双通道聚合契约：
 *
 * 1) 顶层字段提升：工具 output 的字段直接挂在 aggregated 顶层
 *    → 让 Planner 写的 {{stepN.output.<业务字段>}} 占位符能直接命中。
 * 2) `_byTool` 旁路：按工具名分组保留完整原始 output
 *    → 同名字段冲突时可走 {{stepN.output._byTool.<tool>.<field>}} 兜底。
 *
 * 这是 P0 修复的核心契约，重构时不得改坏。
 */
class SubAgentExecutionUtilsTest {

    private val gson = Gson()

    /** 构造一次成功的工具调用记录 */
    private fun successRecord(
        iteration: Int,
        nodeId: String,
        tool: String,
        args: Map<String, Any?> = emptyMap(),
        output: Map<String, Any?> = emptyMap(),
        result: String = ""
    ): DAGIterationRecord {
        val node = ToolCallNode(id = nodeId, tool = tool, args = args)
        val nodeOutput = ToolNodeOutput(
            nodeId = nodeId,
            result = result,
            isError = false,
            output = output
        )
        return DAGIterationRecord(
            iteration = iteration,
            nodes = listOf(node),
            results = mapOf(nodeId to nodeOutput)
        )
    }

    /** 构造一次失败的工具调用记录 */
    private fun errorRecord(
        iteration: Int,
        nodeId: String,
        tool: String,
        result: String = "tool failed",
        output: Map<String, Any?> = emptyMap()
    ): DAGIterationRecord {
        val node = ToolCallNode(id = nodeId, tool = tool, args = emptyMap())
        val nodeOutput = ToolNodeOutput(
            nodeId = nodeId,
            result = result,
            isError = true,
            output = output
        )
        return DAGIterationRecord(
            iteration = iteration,
            nodes = listOf(node),
            results = mapOf(nodeId to nodeOutput)
        )
    }

    @Test
    fun `空 history 返回空 map_无 byTool`() {
        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(emptyList())
        assertTrue("空 history 应返回空 map", aggregated.isEmpty())
        assertFalse("空 history 不应有 _byTool 字段", aggregated.containsKey("_byTool"))
    }

    @Test
    fun `单工具单字段_顶层提升`() {
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "getLocation",
                output = mapOf("city" to "上海")
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        assertEquals("city 字段应被提升到顶层", "上海", aggregated["city"])
        assertNotNull("_byTool 旁路应存在", aggregated["_byTool"])
    }

    @Test
    fun `多工具不同字段_全部并存于顶层`() {
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "getLocation",
                output = mapOf("city" to "上海", "lat" to 31.2)
            ),
            successRecord(
                iteration = 2, nodeId = "n2", tool = "getWeather",
                output = mapOf("temp" to 25, "weather" to "多云")
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        assertEquals("getLocation 的 city 应在顶层", "上海", aggregated["city"])
        assertEquals("getLocation 的 lat 应在顶层", 31.2, aggregated["lat"])
        assertEquals("getWeather 的 temp 应在顶层", 25, aggregated["temp"])
        assertEquals("getWeather 的 weather 应在顶层", "多云", aggregated["weather"])
    }

    @Test
    fun `同名字段_顶层后写覆盖前_byTool 各自保留`() {
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "searchPlace",
                output = mapOf("name" to "机场", "type" to "airport")
            ),
            successRecord(
                iteration = 2, nodeId = "n2", tool = "searchHotel",
                output = mapOf("name" to "酒店", "stars" to 5)
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        // 顶层：后写覆盖
        assertEquals("name 字段应被后写工具覆盖", "酒店", aggregated["name"])
        // 不冲突的字段都在顶层
        assertEquals("airport", aggregated["type"])
        assertEquals(5, aggregated["stars"])

        // _byTool：双份数据完整保留
        @Suppress("UNCHECKED_CAST")
        val byTool = aggregated["_byTool"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val placeOutput = byTool["searchPlace"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val hotelOutput = byTool["searchHotel"] as Map<String, Any?>
        assertEquals("机场", placeOutput["name"])
        assertEquals("酒店", hotelOutput["name"])
    }

    @Test
    fun `output 为空且 result 非空_退化为 toolName 到 result`() {
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "echoText",
                output = emptyMap(),
                result = "原始文本输出"
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        assertEquals("无结构化数据时退回 toolName→result 映射", "原始文本输出", aggregated["echoText"])

        // _byTool 下也应该有同样的兜底
        @Suppress("UNCHECKED_CAST")
        val byTool = aggregated["_byTool"] as Map<String, Any?>
        assertEquals("原始文本输出", byTool["echoText"])
    }

    @Test
    fun `output 为空且 result 也为空_完全跳过该工具`() {
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "noop",
                output = emptyMap(),
                result = ""
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        assertFalse("空数据应不进入聚合", aggregated.containsKey("noop"))
        assertTrue("整个聚合应为空", aggregated.isEmpty())
    }

    @Test
    fun `isError 为 true 的工具调用被忽略`() {
        val history = listOf(
            errorRecord(
                iteration = 1, nodeId = "n1", tool = "failingTool",
                result = "boom",
                output = mapOf("city" to "should-not-leak")
            ),
            successRecord(
                iteration = 2, nodeId = "n2", tool = "getLocation",
                output = mapOf("city" to "上海")
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        // 失败工具的字段不应污染顶层
        assertEquals("成功工具的 city 才应该出现", "上海", aggregated["city"])

        // 失败工具也不应出现在 _byTool
        @Suppress("UNCHECKED_CAST")
        val byTool = aggregated["_byTool"] as Map<String, Any?>
        assertNull("失败工具不应进入 _byTool", byTool["failingTool"])
        assertNotNull("成功工具应进入 _byTool", byTool["getLocation"])
    }

    @Test
    fun `跨多个 record 的聚合_所有字段汇总`() {
        // 同一 sub-agent 在两轮 DAG 迭代中分别调了不同工具
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "getLocation",
                output = mapOf("city" to "上海")
            ),
            successRecord(
                iteration = 2, nodeId = "n2", tool = "getWeather",
                output = mapOf("temp" to 25)
            ),
            successRecord(
                iteration = 3, nodeId = "n3", tool = "getNews",
                output = mapOf("headline" to "今日要闻")
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        assertEquals("上海", aggregated["city"])
        assertEquals(25, aggregated["temp"])
        assertEquals("今日要闻", aggregated["headline"])
    }

    @Test
    fun `同一 record 内多个工具同时执行_全部聚合`() {
        // DAGIterationRecord.results 可承载并行执行的多个工具
        val nodeA = ToolCallNode(id = "a", tool = "getLocation", args = emptyMap())
        val nodeB = ToolCallNode(id = "b", tool = "getDevice", args = emptyMap())
        val record = DAGIterationRecord(
            iteration = 1,
            nodes = listOf(nodeA, nodeB),
            results = mapOf(
                "a" to ToolNodeOutput(
                    nodeId = "a", result = "", isError = false,
                    output = mapOf("city" to "上海")
                ),
                "b" to ToolNodeOutput(
                    nodeId = "b", result = "", isError = false,
                    output = mapOf("model" to "Pixel")
                )
            )
        )

        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(listOf(record))

        assertEquals("上海", aggregated["city"])
        assertEquals("Pixel", aggregated["model"])
    }

    @Test
    fun `占位符命中验证_DotPathResolver 解析 city 字段`() {
        // 端到端：模拟"查地址→查天气"场景
        // 上游 sub-agent 调 getLocation 工具产出 {city, lat, lng}
        val locationHistory = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "getLocation",
                output = mapOf("city" to "上海", "lat" to 31.2, "lng" to 121.4)
            )
        )
        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(locationHistory)

        // 模拟下游 prompt 里写 {{step1.output.city}}：DAGExecutor / ContinuationManager 都会走这条路径
        // 即 DotPathResolver.resolve("city", aggregated)
        val resolved = DotPathResolver.resolve("city", aggregated)
        assertEquals("Planner 占位符 {{step1.output.city}} 必须能直接命中业务字段", "上海", resolved)

        val resolvedLat = DotPathResolver.resolve("lat", aggregated)
        assertEquals(31.2, resolvedLat)
    }

    @Test
    fun `byTool 下钻路径可访问_用于同名冲突的兜底引用`() {
        val history = listOf(
            successRecord(
                iteration = 1, nodeId = "n1", tool = "searchPlace",
                output = mapOf("name" to "机场")
            ),
            successRecord(
                iteration = 2, nodeId = "n2", tool = "searchHotel",
                output = mapOf("name" to "酒店")
            )
        )
        val aggregated = SubAgentExecutionUtils.aggregateStructuredOutput(history)

        // 顶层 name 已被后写覆盖，但调用方可以通过 _byTool 拿到首写工具的原值
        val placeName = DotPathResolver.resolve("_byTool.searchPlace.name", aggregated)
        val hotelName = DotPathResolver.resolve("_byTool.searchHotel.name", aggregated)
        assertEquals("机场", placeName)
        assertEquals("酒店", hotelName)
    }
}
