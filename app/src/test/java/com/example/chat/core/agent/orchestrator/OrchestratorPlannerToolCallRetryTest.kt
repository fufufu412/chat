package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.protocol.toolcall.PlannerToolCallProtocol
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.infra.storage.PreferencesStorage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 测试 OrchestratorPlanner 在 LLM 不调用工具时的重试机制。
 *
 * 核心变更：
 * - 当 LLM 未调用任何工具（纯文本回复）时，decodeToPlan 返回 null 触发重试
 * - 重试时注入 assistant 的原始文本回复 + 一条 user message 强制提示"必须调用工具"
 * - 最多重试 3 次，全部失败时降级为非空回复
 */
class OrchestratorPlannerToolCallRetryTest {

    private val validPlanArgs = """
        {"steps":[{"step_index":1,"action_type":"spawn_agent","description":"处理用户请求","skill_id":"weather","prompt":"查天气"}],"thought":"需要查天气","confidence":0.9}
    """.trimIndent()

    private fun noToolCallResult(content: String) = LLMCaller.LLMCallResult(
        content = content,
        tokensUsed = 100,
        toolCalls = null,
        finishReason = "stop"
    )

    private fun fastFinishResult(question: String) = LLMCaller.LLMCallResult(
        content = "",
        tokensUsed = 80,
        toolCalls = listOf(
            ToolCall("id_ff", "function", ToolCallFunction("fast_finish", """{"question":"$question"}"""))
        ),
        finishReason = "tool_calls"
    )

    private fun submitPlanResult() = LLMCaller.LLMCallResult(
        content = "",
        tokensUsed = 120,
        toolCalls = listOf(
            ToolCall("id_plan", "function", ToolCallFunction("submit_execution_plan", validPlanArgs))
        ),
        finishReason = "tool_calls"
    )

    // ── 场景 1：首次不调用工具，重试后调用 fast_finish ──

    @Test
    fun `首次纯文本回复后重试成功调用fast_finish`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        val retryExecutor = retryExecutorPassthrough()

        coEvery {
            llmCaller.callWithMessages(any(), any(), any(), any(), any(), any(), any())
        } returnsMany listOf(
            noToolCallResult("你好！我是AI助手。"),  // 第一次：纯文本
            fastFinishResult("你好")                  // 第二次：调用 fast_finish
        )

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage, retryExecutor)
        val plan = planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        assertTrue("重试后应走 fast_finish 路径", plan.isFastPath)
        assertEquals(1, plan.steps.size)
        coVerify(exactly = 2) {
            llmCaller.callWithMessages(any(), any(), any(), any(), any(), any(), any())
        }
    }

    // ── 场景 2：重试时注入强制提示 ──

    @Test
    fun `重试时messages中注入了工具调用提醒`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        val retryExecutor = retryExecutorPassthrough()

        val messagesSlot = slot<List<APIMessage>>()
        coEvery {
            llmCaller.callWithMessages(capture(messagesSlot), any(), any(), any(), any(), any(), any())
        } returnsMany listOf(
            noToolCallResult("直接回答文本"),  // 第一次
            fastFinishResult("你好")             // 第二次
        )

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage, retryExecutor)
        planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        // 第二次调用时的 messages 应包含强制提示
        coVerify(exactly = 2) {
            llmCaller.callWithMessages(any(), any(), any(), any(), any(), any(), any())
        }

        // 验证第二次调用注入了提醒 message
        // 注意：capture 只捕获最后一次调用的参数
        val lastMessages = messagesSlot.captured
        val hasReminder = lastMessages.any { msg ->
            msg.role == "user" && msg.content.contains("必须调用") && msg.content.contains("工具")
        }
        assertTrue("重试的 messages 应包含工具调用强制提醒", hasReminder)

        // 验证注入了 assistant 的原始文本回复
        val hasAssistantText = lastMessages.any { msg ->
            msg.role == "assistant" && msg.content.contains("直接回答文本")
        }
        assertTrue("重试的 messages 应包含 LLM 上次的纯文本回复", hasAssistantText)
    }

    // ── 场景 3：首次不调用工具，重试后调用 submit_execution_plan ──

    @Test
    fun `首次纯文本回复后重试成功调用submit_execution_plan`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        val retryExecutor = retryExecutorPassthrough()

        coEvery {
            llmCaller.callWithMessages(any(), any(), any(), any(), any(), any(), any())
        } returnsMany listOf(
            noToolCallResult("我来帮你查天气"),  // 第一次：纯文本
            submitPlanResult()                      // 第二次：调用 submit_execution_plan
        )

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage, retryExecutor)
        val plan = planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        assertEquals("重试后应走 submit_execution_plan 路径", 1, plan.steps.size)
        assertTrue(
            "步骤应为 spawn_agent",
            plan.steps.first().action is AgentAction.SpawnAgent
        )
    }

    // ── 场景 4：连续 3 次不调用工具，降级为非空回复 ──

    @Test
    fun `连续3次不调用工具时降级为非空回复`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        val retryExecutor = retryExecutorPassthrough()

        coEvery {
            llmCaller.callWithMessages(any(), any(), any(), any(), any(), any(), any())
        } returns noToolCallResult("我直接回答你了")

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage, retryExecutor)
        val plan = planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        assertEquals(1, plan.steps.size)
        val action = plan.steps.first().action
        assertTrue("降级应为 Finish", action is AgentAction.Finish)
        assertTrue(
            "降级回复不能为空",
            (action as AgentAction.Finish).answer.isNotBlank()
        )
        coVerify(exactly = 3) {
            llmCaller.callWithMessages(any(), any(), any(), any(), any(), any(), any())
        }
    }

    // ── 场景 5：首次调用工具但解码失败，重试时不注入工具调用提醒 ──

    @Test
    fun `调用工具但解码失败时重试不注入工具调用提醒`() = runTest {
        val promptBuilder = mockk<OrchestratorPromptBuilder>(relaxed = true)
        val llmCaller = mockk<LLMCaller>()
        val preferencesStorage = mockk<PreferencesStorage>(relaxed = true)
        val retryExecutor = retryExecutorPassthrough()

        val malformedArgs = """{"steps": """  // 残缺参数，会导致解码失败

        val messagesSlot = slot<List<APIMessage>>()
        coEvery {
            llmCaller.callWithMessages(capture(messagesSlot), any(), any(), any(), any(), any(), any())
        } returnsMany listOf(
            LLMCaller.LLMCallResult(  // 第一次：调用了工具但参数残缺
                content = "",
                tokensUsed = 100,
                toolCalls = listOf(
                    ToolCall("id_malformed", "function", ToolCallFunction("submit_execution_plan", malformedArgs))
                ),
                finishReason = "tool_calls"
            ),
            fastFinishResult("你好")  // 第二次：正常
        )

        val planner = OrchestratorPlanner(promptBuilder, llmCaller, preferencesStorage, retryExecutor)
        planner.planBatch(
            input = mockk(relaxed = true),
            config = mockk(relaxed = true),
            compressedContext = mockk(relaxed = true),
            protocol = PlannerToolCallProtocol(),
            messageId = null
        )

        // 第二次调用时的 messages 不应包含"必须调用工具"提醒
        // （因为第一次是调用了工具但解码失败，不是"没调用工具"）
        val lastMessages = messagesSlot.captured
        val hasToolCallReminder = lastMessages.any { msg ->
            msg.role == "user" && msg.content.contains("必须调用") && msg.content.contains("工具")
        }
        assertTrue(
            "工具调用但解码失败时，重试不应注入工具调用提醒",
            !hasToolCallReminder
        )
    }

    /**
     * 构造一个透传式 RetryExecutor mock：
     * 直接执行传入的 block 并把结果包成 Result.success / Result.failure，
     * 等价于"不做重试"，让本测试的关注点保持在 planBatch 自身的解码重试逻辑上。
     */
    private fun retryExecutorPassthrough(): RetryExecutor {
        val mock = mockk<RetryExecutor>()
        val ctxSlot = slot<ErrorContext>()
        val blockSlot = slot<suspend (Int) -> Any?>()
        coEvery { mock.execute(capture(ctxSlot), capture(blockSlot)) } coAnswers {
            try {
                Result.success(blockSlot.captured.invoke(1))
            } catch (e: Throwable) {
                Result.failure<Any?>(e)
            }
        }
        return mock
    }
}
