package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测试 PlannerToolCallProtocol.decodeToPlan() 的工具调用强制约束。
 *
 * 核心变更：LLM 未调用任何工具时，不再降级为 fast_finish，
 * 而是返回 null 触发 OrchestratorPlanner 重试。
 *
 * 覆盖场景：
 * 1. LLM 不调用工具 + content 非空 → 返回 null（触发重试）
 * 2. LLM 不调用工具 + content 为空 → 返回 null
 * 3. LLM 调用 fast_finish → 正常解码为 isFastPath=true 的 ExecutionPlan
 * 4. LLM 调用 submit_execution_plan → 正常解码
 */
class PlannerToolCallEnforcementTest {

    private val protocol = PlannerToolCallProtocol()

    // ── 场景 1：LLM 不调用工具 + content 非空 → 返回 null ──

    @Test
    fun `LLM输出纯文本且content非空时返回null触发重试`() {
        val result = protocol.decodeToPlan(
            toolCalls = emptyList(),
            content = "你好！我是AI助手，很高兴认识你。",
            userMessage = "你好"
        )
        // 之前的行为：降级为 fast_finish（isFastPath=true）
        // 现在的行为：返回 null，触发 OrchestratorPlanner 重试
        assertNull("LLM 不调用工具时应返回 null 触发重试，而非降级为 fast_finish", result)
    }

    @Test
    fun `LLM输出纯文本回答妈妈时返回null触发重试`() {
        // 复现用户报告的具体场景：输入"妈妈"，LLM 直接文本回复
        val result = protocol.decodeToPlan(
            toolCalls = emptyList(),
            content = "妈妈你好呀！",
            userMessage = "妈妈"
        )
        assertNull("输入'妈妈'时 LLM 不调用工具应返回 null", result)
    }

    @Test
    fun `LLM输出长文本但不调用工具时返回null`() {
        val longContent = "这是一个很长的回答，包含了很多内容，" .repeat(50)
        val result = protocol.decodeToPlan(
            toolCalls = null,
            content = longContent,
            userMessage = "帮我写一篇文章"
        )
        assertNull("长文本也不应降级为 fast_finish", result)
    }

    // ── 场景 2：LLM 不调用工具 + content 为空 → 返回 null ──

    @Test
    fun `LLM不调用工具且content为空时返回null`() {
        val result = protocol.decodeToPlan(
            toolCalls = null,
            content = "",
            userMessage = "你好"
        )
        assertNull("content 为空也应返回 null", result)
    }

    @Test
    fun `LLM不调用工具且content为空白时返回null`() {
        val result = protocol.decodeToPlan(
            toolCalls = emptyList(),
            content = "   ",
            userMessage = "你好"
        )
        assertNull("content 为空白也应返回 null", result)
    }

    // ── 场景 3：LLM 调用 fast_finish → 正常解码 ──

    @Test
    fun `LLM调用fast_finish时正常解码为FastPath`() {
        val result = protocol.decodeToPlan(
            toolCalls = listOf(
                ToolCall("id1", "function", ToolCallFunction("fast_finish", """{"question":"你好"}"""))
            ),
            content = "",
            userMessage = "你好"
        )
        assertNotNull("调用 fast_finish 应正常解码", result)
        assertTrue("fast_finish 应标记为 isFastPath", result!!.isFastPath)
        assertEquals(1, result.steps.size)
        assertTrue(result.steps.first().action is com.example.chat.core.agent.model.action.AgentAction.Finish)
    }

    @Test
    fun `fast_finish的answer包含question前缀标记`() {
        val result = protocol.decodeToPlan(
            toolCalls = listOf(
                ToolCall("id1", "function", ToolCallFunction("fast_finish", """{"question":"妈妈"}"""))
            ),
            content = "",
            userMessage = "妈妈"
        )
        assertNotNull(result)
        val action = result!!.steps.first().action as com.example.chat.core.agent.model.action.AgentAction.Finish
        assertTrue("answer 应包含【question】前缀", action.answer.startsWith("【question】："))
        assertTrue("answer 应包含用户问题", action.answer.contains("妈妈"))
    }

    // ── 场景 4：LLM 调用 submit_execution_plan → 正常解码 ──

    @Test
    fun `LLM调用submit_execution_plan时正常解码`() {
        val validArgs = """
            {"steps":[{"step_index":1,"action_type":"finish","description":"回答用户","answer":"你好"}],"thought":"简单","confidence":1.0}
        """.trimIndent()
        val result = protocol.decodeToPlan(
            toolCalls = listOf(
                ToolCall("id1", "function", ToolCallFunction("submit_execution_plan", validArgs))
            ),
            content = "",
            userMessage = "你好"
        )
        assertNotNull("调用 submit_execution_plan 应正常解码", result)
        assertEquals(1, result!!.steps.size)
    }

    // ── 边界场景 ──

    @Test
    fun `LLM调用未知工具时返回null`() {
        val result = protocol.decodeToPlan(
            toolCalls = listOf(
                ToolCall("id1", "function", ToolCallFunction("unknown_tool", "{}"))
            ),
            content = "",
            userMessage = "你好"
        )
        assertNull("未知工具应返回 null", result)
    }

    @Test
    fun `toolCalls为null时返回null`() {
        val result = protocol.decodeToPlan(
            toolCalls = null,
            content = "直接回复",
            userMessage = "你好"
        )
        assertNull(result)
    }
}
