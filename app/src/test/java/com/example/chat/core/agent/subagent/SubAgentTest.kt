package com.example.chat.core.agent.subagent

import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.tool.BlockedToolsContext
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.core.agent.react.StableContext
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SubAgent] 单元测试。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SubAgentTest {

    private fun fakeInput(): AgentInput {
        return AgentInput(
            userMessage = "测试任务",
            conversationContext = mockk<ConversationContext>(relaxed = true),
            role = mockk<BotRole>(relaxed = true),
            sessionId = "test-session"
        )
    }

    private fun fakeSnapshot(): ContextSnapshot {
        // 适配新版 ContextSnapshot 签名（stable/ephemeral/multimodal 三段式）
        // Pre-existing fix: ContextSnapshot 构造签名变更后未同步更新此测试
        return ContextSnapshot(
            stable = StableContext(role = mockk<BotRole>(relaxed = true))
        )
    }

    private fun successOutput(): AgentOutput {
        return AgentOutput(
            finalAnswer = "子代理完成",
            toolCalls = emptyList(),
            totalTokensUsed = 100
        )
    }

    @Test
    fun `depth exceeded returns error output`() = runTest {
        val subAgent = SubAgent(
            depth = 2,
            maxDepth = 1,
            role = SubAgentRole.LEAF,
            parentTraceId = null,
            blockedTools = emptySet(),
            timeoutMs = 5000L,
            runDelegate = { _, _, _, _, _, _, _ -> successOutput() }
        )

        val output = subAgent.run(
            input = fakeInput(),
            config = AgentConfig(),
            messageId = null,
            skillScope = SkillScope.ALL,
            snapshot = fakeSnapshot()
        )

        assertTrue(output.finalAnswer.contains("深度超限"))
        assertEquals(0, output.totalTokensUsed)
    }

    @Test
    fun `timeout returns timeout output`() = runTest {
        val timeoutDelegate: suspend (
            AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?
        ) -> AgentOutput = { _, _, _, _, _, _, _ ->
            delay(500L)
            successOutput()
        }
        val subAgent = SubAgent(
            depth = 1,
            maxDepth = 2,
            role = SubAgentRole.LEAF,
            parentTraceId = null,
            blockedTools = emptySet(),
            timeoutMs = 50L,
            runDelegate = timeoutDelegate
        )

        val output = subAgent.run(
            input = fakeInput(),
            config = AgentConfig(),
            messageId = null,
            skillScope = SkillScope.ALL,
            snapshot = fakeSnapshot()
        )

        assertTrue(output.finalAnswer.contains("超时"))
        assertEquals(0, output.totalTokensUsed)
    }

    @Test
    fun `successful run returns delegate output`() = runTest {
        val subAgent = SubAgent(
            depth = 1,
            maxDepth = 2,
            role = SubAgentRole.LEAF,
            parentTraceId = null,
            blockedTools = emptySet(),
            timeoutMs = 5000L,
            runDelegate = { _, _, _, _, _, _, _ -> successOutput() }
        )

        val output = subAgent.run(
            input = fakeInput(),
            config = AgentConfig(),
            messageId = null,
            skillScope = SkillScope.ALL,
            snapshot = fakeSnapshot()
        )

        assertEquals("子代理完成", output.finalAnswer)
        assertEquals(100, output.totalTokensUsed)
    }

    @Test
    fun `blockedTools are propagated via coroutine context`() = runTest {
        val blockedTools = setOf("delegate_tasks")
        var capturedBlockedTools: Set<String>? = null
        val delegate: suspend (
            AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?
        ) -> AgentOutput = { _, _, _, _, _, _, _ ->
            capturedBlockedTools = currentCoroutineContext()[BlockedToolsContext]?.blockedTools
            successOutput()
        }
        val subAgent = SubAgent(
            depth = 1,
            maxDepth = 2,
            role = SubAgentRole.LEAF,
            parentTraceId = null,
            blockedTools = blockedTools,
            timeoutMs = 5000L,
            runDelegate = delegate
        )

        subAgent.run(
            input = fakeInput(),
            config = AgentConfig(),
            messageId = null,
            skillScope = SkillScope.ALL,
            snapshot = fakeSnapshot()
        )

        assertEquals(blockedTools, capturedBlockedTools)
    }

    @Test
    fun `orchestrator role does not block tools`() = runTest {
        var capturedBlockedTools: Set<String>? = null
        val delegate: suspend (
            AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?
        ) -> AgentOutput = { _, _, _, _, _, _, _ ->
            capturedBlockedTools = currentCoroutineContext()[BlockedToolsContext]?.blockedTools
            successOutput()
        }
        val subAgent = SubAgent(
            depth = 1,
            maxDepth = 3,
            role = SubAgentRole.ORCHESTRATOR,
            parentTraceId = null,
            blockedTools = emptySet(),
            timeoutMs = 5000L,
            runDelegate = delegate
        )

        subAgent.run(
            input = fakeInput(),
            config = AgentConfig(),
            messageId = null,
            skillScope = SkillScope.ALL,
            snapshot = fakeSnapshot()
        )

        assertTrue(capturedBlockedTools.isNullOrEmpty())
    }
}
