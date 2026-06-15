package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.protocol.toolcall.PlannerToolCallProtocol
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.infra.storage.PreferencesStorage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归测试：MiniMax-M3 偶发返回残缺的 submit_execution_plan 参数（如仅 {"steps": ），
 * 解码抛 EOFException 导致空白最终回复 / agent 崩溃。
 *
 * 修复策略：planBatch 解码失败时最多重试 PLAN_MAX_ATTEMPTS 次；
 * 全部失败时降级为非空回复，绝不返回空白。
 */
class OrchestratorPlannerRetryTest {

    private val validArgs = """
        {"steps":[{"step_index":1,"action_type":"finish","description":"回答用户","answer":"你好"}],"thought":"简单","confidence":1.0}
    """.trimIndent()

    private fun stubResult(): LLMCaller.LLMCallResult = LLMCaller.LLMCallResult(
        content = "",
        tokensUsed = 100,
        toolCalls = listOf(
            ToolCall("id_stub", "function", ToolCallFunction("submit_execution_plan", "{\"steps\": "))
        ),
        finishReason = "tool_calls"
    )

    private fun validResult(): LLMCaller.LLMCallResult = LLMCaller.LLMCallResult(
        content = "",
        tokensUsed = 120,
        toolCalls = listOf(
            ToolCall("id_ok", "function", ToolCallFunction("submit_execution_plan", validArgs))
        ),
        finishReason = "tool_calls"
    )

    @Test
    fun `规划残缺时重试并采用第二次的有效计划`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        // 跟进 OrchestratorPlanner 构造器新增的 preferencesStorage 参数（历史 commit 引入）
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        coEvery {
            llmCaller.call(any(), any(), any(), any(), any(), any())
        } returnsMany listOf(stubResult(), validResult())

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage)
        val plan = planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        assertEquals(1, plan.steps.size)
        val action = plan.steps.first().action
        assertTrue(action is AgentAction.Finish)
        assertEquals("你好", (action as AgentAction.Finish).answer)
        coVerify(exactly = 2) {
            llmCaller.call(any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `规划连续残缺时降级为非空回复而非空白`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        coEvery {
            llmCaller.call(any(), any(), any(), any(), any(), any())
        } returns stubResult()

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage)
        val plan = planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        assertEquals(1, plan.steps.size)
        val action = plan.steps.first().action
        assertTrue(action is AgentAction.Finish)
        assertTrue("降级回复不能为空", (action as AgentAction.Finish).answer.isNotBlank())
        coVerify(exactly = 2) {
            llmCaller.call(any(), any(), any(), any(), any(), any())
        }
    }
}
