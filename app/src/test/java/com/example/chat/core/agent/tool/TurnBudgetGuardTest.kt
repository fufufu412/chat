package com.example.chat.core.agent.tool

import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TurnBudgetGuard] 单元测试。
 *
 * 覆盖场景：
 * - 空 executions 直接返回
 * - 总字符数 < budget 不触发富化
 * - 总字符数 > budget 按大小倒序强制富化
 * - 多模态 / 已协议化 / 错误 跳过
 * - readFile pin（effectiveToolOutputLimit） 不被富化
 */
class TurnBudgetGuardTest {

    private val enricher = mockk<ObservationEnricher>(relaxed = true)
    private val config = mockk<AgentConfigLoader>(relaxed = true)

    private fun fakeCall(id: String, name: String = "executeScript"): ToolCall =
        ToolCall(id = id, function = ToolCallFunction(name = name, arguments = "{}"))

    private fun fakeExec(
        id: String,
        toolName: String,
        text: String,
        isError: Boolean = false,
        isStructured: Boolean = false,
        isImage: Boolean = false
    ): ToolParallelExecutor.ToolExecution {
        val artifact = if (isImage) {
            com.example.chat.core.agent.tool.artifact.ToolArtifact.ImageArtifact(
                toolName = toolName,
                imagePath = "/tmp/img.png"
            )
        } else null
        val result = ToolExecuteResult(
            text = if (isStructured) "<output status=\"ok\" total=\"${text.length}B\" path=\"files://x\">$text</output>" else text,
            isError = isError,
            isStructured = isStructured,
            outputArtifact = artifact
        )
        val dispatchResult = ToolDispatcher.DispatchResult.ToolResult(
            toolName = toolName,
            result = result,
            skillId = null
        )
        return ToolParallelExecutor.ToolExecution(
            toolCall = fakeCall(id, toolName),
            result = dispatchResult,
            startedAt = 0L,
            durationMs = 0L
        )
    }

    @Test
    fun `empty executions returns immediately`() {
        every { config.effectiveTurnBudgetChars(any()) } returns 10_000
        val guard = TurnBudgetGuard(enricher, config)
        val out = guard.enforceTurnBudget(emptyList(), 32_000)
        assertTrue(out.isEmpty())
        verify(exactly = 0) { enricher.enrich(any(), any(), any()) }
    }

    @Test
    fun `zero context window returns immediately`() {
        every { config.effectiveTurnBudgetChars(0) } returns 0
        val guard = TurnBudgetGuard(enricher, config)
        val out = guard.enforceTurnBudget(listOf(fakeExec("1", "executeScript", "abc".repeat(100))), 0)
        assertEquals(1, out.size)
        verify(exactly = 0) { enricher.enrich(any(), any(), any()) }
    }

    @Test
    fun `total chars within budget does not call enricher`() {
        every { config.effectiveTurnBudgetChars(any()) } returns 10_000
        val guard = TurnBudgetGuard(enricher, config)
        val execs = listOf(
            fakeExec("1", "executeScript", "x".repeat(1_000)),
            fakeExec("2", "executeScript", "y".repeat(1_000))
        )
        val out = guard.enforceTurnBudget(execs, 32_000)
        // 输入输出应原样
        assertSame(execs[0], out[0])
        assertSame(execs[1], out[1])
        verify(exactly = 0) { enricher.enrich(any(), any(), any()) }
    }

    @Test
    fun `total chars over budget calls enricher on largest items`() {
        // budget = 1000 chars；两个 800 chars 的项相加 1600 chars > budget
        every { config.effectiveTurnBudgetChars(any()) } returns 1_000
        val guard = TurnBudgetGuard(enricher, config)
        val bigText = "x".repeat(800)
        val enrichedBig = ToolExecuteResult(
            text = "<output status=\"ok\" total=\"${bigText.length}B\" path=\"files://x\">summary</output>",
            isStructured = true
        )
        // enricher 对 800 chars 的项返回"协议化后"短文本
        every {
            enricher.enrich(toolName = "executeScript", skillId = any(), result = match {
                it.text == bigText
            })
        } returns enrichedBig

        val execs = listOf(
            fakeExec("1", "executeScript", bigText),
            fakeExec("2", "executeScript", bigText)
        )
        val out = guard.enforceTurnBudget(execs, 32_000)
        // 至少调一次 enrich（可能两次都可能，取决于 budget 余量）
        verify(atLeast = 1) { enricher.enrich(toolName = "executeScript", skillId = any(), result = any()) }
        // 至少第一项被改写
        assertNotSame(execs[0], out[0])
    }

    @Test
    fun `error results are skipped from offload`() {
        every { config.effectiveTurnBudgetChars(any()) } returns 100
        val guard = TurnBudgetGuard(enricher, config)
        val execs = listOf(
            fakeExec("1", "executeScript", "x".repeat(500), isError = true),
            fakeExec("2", "executeScript", "y".repeat(500))
        )
        val out = guard.enforceTurnBudget(execs, 32_000)
        // 错误项不应被富化 → 输出与输入同一对象
        assertSame(execs[0], out[0])
        // 第二项可能被富化
        verify(exactly = 0) { enricher.enrich(toolName = "executeScript", skillId = any(), result = match { it.isError }) }
    }

    @Test
    fun `already structured results are skipped from offload`() {
        every { config.effectiveTurnBudgetChars(any()) } returns 100
        val guard = TurnBudgetGuard(enricher, config)
        val execs = listOf(
            fakeExec("1", "executeScript", "x".repeat(500), isStructured = true)
        )
        val out = guard.enforceTurnBudget(execs, 32_000)
        // 已协议化项不调 enrich
        verify(exactly = 0) { enricher.enrich(any(), any(), any()) }
        assertSame(execs[0], out[0])
    }

    @Test
    fun `image artifacts are skipped from offload`() {
        every { config.effectiveTurnBudgetChars(any()) } returns 100
        val guard = TurnBudgetGuard(enricher, config)
        val execs = listOf(
            fakeExec("1", "screenshot_analyze", "x".repeat(500), isImage = true)
        )
        val out = guard.enforceTurnBudget(execs, 32_000)
        // 图片类 artifact 不调 enrich
        verify(exactly = 0) { enricher.enrich(any(), any(), any()) }
        assertSame(execs[0], out[0])
    }

    @Test
    fun `builtin intercepted results are not inspected`() {
        every { config.effectiveTurnBudgetChars(any()) } returns 100
        val guard = TurnBudgetGuard(enricher, config)
        val builtinExec = ToolParallelExecutor.ToolExecution(
            toolCall = fakeCall("1", "finish"),
            result = ToolDispatcher.DispatchResult.BuiltinIntercepted(name = "finish", argumentsJson = "{}"),
            startedAt = 0L,
            durationMs = 0L
        )
        val out = guard.enforceTurnBudget(listOf(builtinExec), 32_000)
        // BuiltinIntercepted 不参与 turn budget
        assertSame(builtinExec, out[0])
        verify(exactly = 0) { enricher.enrich(any(), any(), any()) }
    }

    @Test
    fun `enforceTurnBudget stops once total within budget`() {
        // budget = 500 chars；一项 800 chars 富化后变 100 chars，总和 100 < 500 → 停止
        every { config.effectiveTurnBudgetChars(any()) } returns 500
        val guard = TurnBudgetGuard(enricher, config)
        val bigText = "x".repeat(800)
        val enrichedShort = ToolExecuteResult(
            text = "<output status=\"ok\" total=\"${bigText.length}B\" path=\"files://x\">s</output>",
            isStructured = true
        )
        every {
            enricher.enrich(toolName = "executeScript", skillId = any(), result = match { it.text == bigText })
        } returns enrichedShort
        val execs = listOf(
            fakeExec("1", "executeScript", bigText)
        )
        guard.enforceTurnBudget(execs, 32_000)
        // 至少富化了一次
        verify(exactly = 1) { enricher.enrich(toolName = "executeScript", skillId = any(), result = any()) }
    }
}
