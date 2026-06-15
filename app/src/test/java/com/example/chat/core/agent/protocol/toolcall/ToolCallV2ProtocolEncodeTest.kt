package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.ResultStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归测试：ToolCallV2Protocol.encodeResponse() 注入的内部标签
 * 必须在 ObservationUtils.stripInternalLabels() 后不再出现。
 *
 * 复现 bug：润色超时时回退到 rawAnswer，而 rawAnswer 来自 OrchestratorAgent 的
 * max-steps 兜底（reviewer.fallbackOnMaxSteps），该路径未剥离内部标签，
 * 导致 [成功 子agent mcp_xxx] 等内部标签泄漏到用户聊天气泡。
 */
class ToolCallV2ProtocolEncodeTest {

    private val protocol = ToolCallV2Protocol()

    // ── internalLabelsOf() 基础行为 ──

    @Test
    fun `internalLabelsOf 包含所有 encodeResponse 使用的状态关键字`() {
        val regex = ToolCallV2Protocol.internalLabelsOf()
        for (keyword in ToolCallV2Protocol.INTERNAL_LABEL_KEYWORDS) {
            assertTrue(
                "关键字 '$keyword' 必须在 regex 中可命中",
                regex.containsMatchIn("[$keyword 测试] xxx")
            )
        }
    }

    @Test
    fun `internalLabelsOf 不会误伤用户内容中的方括号`() {
        val regex = ToolCallV2Protocol.internalLabelsOf()
        // 这些是 LLM 输出中合法的方括号用法，不应被 strip 掉
        val safeCases = listOf(
            "用户说[开心地笑了] 大家继续聊天",
            "参考资料[1] 表明…",
            "执行结果[详见附录 A] 已就绪",
        )
        for (text in safeCases) {
            assertEquals(
                "不应剥离: $text",
                text,
                regex.replace(text, "").trim()
            )
        }
    }

    // ── encodeResponse + stripInternalLabels 组合 ──

    @Test
    fun `单个成功 sub-agent 的标签被 strip`() {
        val response = AgentResponse(
            success = true,
            results = listOf(
                AgentResultEntry(
                    agentId = "mcp_da672927-6f7b-4521-a6a0-7cb0be719ba6",
                    skillId = "mcp_da672927-6f7b-4521-a6a0-7cb0be719ba6",
                    summary = "北京今天晴，18~26℃",
                    status = ResultStatus.SUCCESS
                )
            )
        )

        val encoded = protocol.encodeResponse(response)
        val stripped = ObservationUtils.stripInternalLabels(encoded)

        // 复现 bug 中的具体场景：encodeResponse 输出前缀 [成功 子agent mcp_xxx] 必须被剥离
        assertEquals("北京今天晴，18~26℃", stripped)
        assertFalse(
            "strip 后不应包含 [成功 子agent",
            stripped.contains("[成功 子agent")
        )
    }

    @Test
    fun `失败和超时的标签都被 strip`() {
        val response = AgentResponse(
            success = false,
            results = listOf(
                AgentResultEntry(
                    agentId = "a1",
                    skillId = "a1",
                    summary = "查询失败原因",
                    status = ResultStatus.FAILED
                ),
                AgentResultEntry(
                    agentId = "a2",
                    skillId = "a2",
                    summary = "30s 内未返回",
                    status = ResultStatus.TIMEOUT
                )
            )
        )

        val encoded = protocol.encodeResponse(response)
        val stripped = ObservationUtils.stripInternalLabels(encoded)

        assertFalse(stripped.contains("[失败"))
        assertFalse(stripped.contains("[超时"))
        // 内容应该被保留
        assertTrue(stripped.contains("查询失败原因"))
        assertTrue(stripped.contains("30s 内未返回"))
    }

    @Test
    fun `并行多 sub-agent 多个标签全部被 strip`() {
        val response = AgentResponse(
            success = true,
            results = listOf(
                AgentResultEntry(
                    agentId = "weather_tj",
                    skillId = "weather_tj",
                    summary = "天津明天晴",
                    status = ResultStatus.SUCCESS
                ),
                AgentResultEntry(
                    agentId = "weather_cs",
                    skillId = "weather_cs",
                    summary = "长沙明天小雨",
                    status = ResultStatus.SUCCESS
                ),
                AgentResultEntry(
                    agentId = "weather_bj",
                    skillId = "weather_bj",
                    summary = "北京多云",
                    status = ResultStatus.FAILED
                )
            )
        )

        val encoded = protocol.encodeResponse(response)
        val stripped = ObservationUtils.stripInternalLabels(encoded)

        // 不应残留任何 [成功 子agent xxx] / [失败 子agent xxx] 标签
        assertFalse("不应残留成功标签", stripped.contains("[成功 子agent"))
        assertFalse("不应残留失败标签", stripped.contains("[失败 子agent"))
        // 并行结果统计描述保留：[并行结果] 标签被 strip，统计文本"2/3 成功，1 失败"是有意义信息应保留
        assertTrue("应保留并行统计", stripped.contains("2/3 成功，1 失败"))
        // 真实内容保留
        assertTrue(stripped.contains("天津明天晴"))
        assertTrue(stripped.contains("长沙明天小雨"))
        assertTrue(stripped.contains("北京多云"))
    }

    @Test
    fun `整体响应失败时执行失败前缀也被视为可剥离文本 由调用方控制`() {
        // 文档化当前行为：encodeResponse 在 !success && error != null 时返回
        // "执行失败: ${response.error}"——这不含方括号标签，是合法的用户可见文本，
        // strip 后保持不变。
        val response = AgentResponse(
            success = false,
            results = emptyList(),
            error = "网络异常"
        )

        val encoded = protocol.encodeResponse(response)
        val stripped = ObservationUtils.stripInternalLabels(encoded)

        assertEquals("执行失败: 网络异常", encoded)
        assertEquals(encoded, stripped)
    }

    @Test
    fun `strip 不会在标签中间截断合法文本`() {
        // 极端情况：strip 后的内容不应出现 "[]" 空标签残留
        val response = AgentResponse(
            success = true,
            results = listOf(
                AgentResultEntry(
                    agentId = "x",
                    skillId = "x",
                    summary = "输出完毕",
                    status = ResultStatus.SUCCESS
                )
            )
        )

        val encoded = protocol.encodeResponse(response)
        val stripped = ObservationUtils.stripInternalLabels(encoded)

        assertFalse("不应残留空方括号", stripped.contains("[]"))
        assertFalse("不应以 [ 开头", stripped.startsWith("["))
    }
}
