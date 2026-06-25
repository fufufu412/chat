package com.example.chat.core.agent.tool

import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ToolParallelExecutor] 单元测试。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ToolParallelExecutorTest {

    private fun fakeToolCall(id: String, name: String, args: String = "{}"): ToolCall {
        return ToolCall(
            id = id,
            function = ToolCallFunction(name = name, arguments = args)
        )
    }

    private fun fakeToolResult(name: String): ToolDispatcher.DispatchResult.ToolResult {
        return ToolDispatcher.DispatchResult.ToolResult(
            toolName = name,
            result = ToolExecuteResult(text = "result:$name", isError = false),
            skillId = null
        )
    }

    @Test
    fun `disabled parallel executes sequentially`() = runTest {
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "readFile"),
            fakeToolCall("2", "readFile")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            fakeToolResult(firstArg<ToolCall>().function.name)
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = false)
        val results = executor.execute(calls, config, "session")

        assertEquals(2, results.size)
        assertEquals("1", results[0].toolCall.id)
        assertEquals("2", results[1].toolCall.id)
        coVerify(exactly = 2) { dispatcher.dispatch(any(), "session") }
    }

    @Test
    fun `read tools execute concurrently when enabled`() = runTest {
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "readFile"),
            fakeToolCall("2", "readFile"),
            fakeToolCall("3", "readFile")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            fakeToolResult(firstArg<ToolCall>().function.name)
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        assertEquals(3, results.size)
        coVerify(exactly = 3) { dispatcher.dispatch(any(), "session") }
    }

    @Test
    fun `builtin tools are executed serially and separate from read tools`() = runTest {
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "readFile"),
            fakeToolCall("2", BuiltinToolNames.FINISH),
            fakeToolCall("3", "readFile")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            val name = firstArg<ToolCall>().function.name
            if (name in BuiltinToolNames.ALL) {
                ToolDispatcher.DispatchResult.BuiltinIntercepted(name, "{}")
            } else {
                fakeToolResult(name)
            }
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        assertEquals(3, results.size)
        assertEquals("1", results[0].toolCall.id)
        assertEquals(BuiltinToolNames.FINISH, results[1].toolCall.function.name)
        assertEquals("3", results[2].toolCall.id)
        // 结果类型正确
        assertTrue(results[1].result is ToolDispatcher.DispatchResult.BuiltinIntercepted)
    }

    @Test
    fun `write tools with same path are serial`() = runTest {
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "createFile", "{\"path\":\"/tmp/a.txt\"}"),
            fakeToolCall("2", "createFile", "{\"path\":\"/tmp/a.txt\"}"),
            fakeToolCall("3", "createFile", "{\"path\":\"/tmp/b.txt\"}")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            fakeToolResult(firstArg<ToolCall>().function.name)
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        assertEquals(3, results.size)
        assertEquals("1", results[0].toolCall.id)
        assertEquals("2", results[1].toolCall.id)
        assertEquals("3", results[2].toolCall.id)
        // 虽然路径冲突分组串行，但 dispatch 仍会被调用 3 次
        coVerify(exactly = 3) { dispatcher.dispatch(any(), "session") }
    }

    @Test
    fun `results are returned in original order`() = runTest {
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("c", "readFile"),
            fakeToolCall("a", "readFile"),
            fakeToolCall("b", "readFile")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            fakeToolResult(firstArg<ToolCall>().function.name)
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        assertEquals(listOf("c", "a", "b"), results.map { it.toolCall.id })
    }

    @Test
    fun `partial failure does not stop other tools in concurrent group`() = runTest {
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "readFile"),
            fakeToolCall("2", "readFile")
        )
        coEvery { dispatcher.dispatch(calls[0], "session") } returns fakeToolResult("readFile")
        coEvery { dispatcher.dispatch(calls[1], "session") } returns ToolDispatcher.DispatchResult.ToolResult(
            toolName = "readFile",
            result = ToolExecuteResult(text = "错误: 失败", isError = true),
            skillId = null
        )

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        assertEquals(2, results.size)
        assertTrue(results[0].result is ToolDispatcher.DispatchResult.ToolResult)
        assertTrue(results[1].result is ToolDispatcher.DispatchResult.ToolResult)
    }

    @Test
    fun `executeScript and execute now go to default concurrent group`() = runTest {
        // 策略变更:execute / executeScript 不再被强制串行,走默认 read 工具分组(与 readFile 同组并发)
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "executeScript", "{\"skillId\":\"a\",\"script\":\"x.py\"}"),
            fakeToolCall("2", "executeScript", "{\"skillId\":\"b\",\"script\":\"y.py\"}"),
            fakeToolCall("3", "readFile")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            fakeToolResult(firstArg<ToolCall>().function.name)
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        // 3 个 tool_call 都应执行,顺序与原始一致
        assertEquals(3, results.size)
        assertEquals(listOf("1", "2", "3"), results.map { it.toolCall.id })
        coVerify(exactly = 3) { dispatcher.dispatch(any(), "session") }
    }

    @Test
    fun `checkEnvironment is still forced serial to avoid duplicate Termux probes`() = runTest {
        // checkEnvironment 仍必须串行(状态探测,N 次并发会浪费 Termux 端资源)
        val dispatcher = mockk<ToolDispatcher>()
        val executor = ToolParallelExecutor(dispatcher)
        val calls = listOf(
            fakeToolCall("1", "readFile"),
            fakeToolCall("2", "checkEnvironment"),
            fakeToolCall("3", "executeScript", "{\"skillId\":\"a\",\"script\":\"x.py\"}"),
            fakeToolCall("4", "readFile")
        )
        coEvery { dispatcher.dispatch(any(), "session") } answers {
            fakeToolResult(firstArg<ToolCall>().function.name)
        }

        val config = AgentConfigLoader.ParallelConfig(enabled = true, maxConcurrency = 4)
        val results = executor.execute(calls, config, "session")

        // 4 个 tool_call 都应执行,顺序与原始一致
        assertEquals(4, results.size)
        assertEquals(listOf("1", "2", "3", "4"), results.map { it.toolCall.id })
        coVerify(exactly = 4) { dispatcher.dispatch(any(), "session") }
    }
}
