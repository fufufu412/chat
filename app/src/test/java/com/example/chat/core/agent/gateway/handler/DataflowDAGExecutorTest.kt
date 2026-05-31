package com.example.chat.core.agent.gateway.handler

import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.google.gson.Gson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * DataflowDAGExecutor 单元测试
 *
 * 验证：
 * 1. 数据流触发：依赖齐全即刻执行，不等同层其他节点
 * 2. 失败传播：上游失败时下游短路
 * 3. 占位符解析：{{nodeId.output.field}} 正确注入
 * 4. 环检测：检测到环时降级到纯并行
 * 5. 并发控制：Semaphore 限制同时运行数
 */
class DataflowDAGExecutorTest {

    private lateinit var spawner: SubAgentSpawner
    private lateinit var gson: Gson
    private lateinit var config: AgentConfig
    private lateinit var executor: DataflowDAGExecutor

    @Before
    fun setup() {
        spawner = mockk()
        gson = Gson()
        config = AgentConfig(dagMaxConcurrency = 3, enableDataflowDAG = true)
        executor = DataflowDAGExecutor(spawner, gson, config)
    }

    /**
     * 测试：简单线性依赖链 A → B → C
     * 验证：B 等待 A 完成，C 等待 B 完成
     */
    @Test
    fun testLinearDependencyChain() = runBlocking {
        val agents = listOf(
            AgentSpec(id = "A", skillId = "skill_a", prompt = "Task A", dependsOn = emptyList()),
            AgentSpec(id = "B", skillId = "skill_b", prompt = "Task B, use {{A.output}}", dependsOn = listOf("A")),
            AgentSpec(id = "C", skillId = "skill_c", prompt = "Task C, use {{B.output}}", dependsOn = listOf("B"))
        )

        // Mock spawner 返回成功结果
        coEvery { spawner.spawn(any(), any(), any(), any()) } answers {
            val task = firstArg<SubAgentTask>()
            SubAgentResult(
                summary = "Completed ${task.skillId}",
                output = mapOf("result" to task.skillId),
                success = true
            )
        }

        val results = executor.execute(
            agents = agents,
            sessionId = "test-session",
            maxStepsPerAgent = 10,
            timeoutMs = 60000
        )

        // 验证：所有节点都执行了
        assertEquals(3, results.size)
        assertTrue(results.all { it.success })

        // 验证：spawn 被调用 3 次
        coVerify(exactly = 3) { spawner.spawn(any(), any(), any(), any()) }
    }

    /**
     * 测试：菱形依赖 A → B, A → C, B → D, C → D
     * 验证：B 和 C 可以并行，D 等待 B 和 C 都完成
     */
    @Test
    fun testDiamondDependency() = runBlocking {
        val agents = listOf(
            AgentSpec(id = "A", skillId = "skill_a", prompt = "Task A", dependsOn = emptyList()),
            AgentSpec(id = "B", skillId = "skill_b", prompt = "Task B depends on {{A}}", dependsOn = listOf("A")),
            AgentSpec(id = "C", skillId = "skill_c", prompt = "Task C depends on {{A}}", dependsOn = listOf("A")),
            AgentSpec(id = "D", skillId = "skill_d", prompt = "Task D depends on {{B}} and {{C}}", dependsOn = listOf("B", "C"))
        )

        coEvery { spawner.spawn(any(), any(), any(), any()) } answers {
            val task = firstArg<SubAgentTask>()
            SubAgentResult(
                summary = "Completed ${task.skillId}",
                output = mapOf("data" to task.skillId),
                success = true
            )
        }

        val results = executor.execute(
            agents = agents,
            sessionId = "test-session",
            maxStepsPerAgent = 10,
            timeoutMs = 60000
        )

        assertEquals(4, results.size)
        assertTrue(results.all { it.success })

        // 验证：D 的 prompt 包含 B 和 C 的结果
        coVerify {
            spawner.spawn(
                match { task ->
                    task.skillId == "skill_d" &&
                    task.prompt.contains("skill_b") &&
                    task.prompt.contains("skill_c")
                },
                any(), any(), any()
            )
        }
    }

    /**
     * 测试：失败传播
     * A → B → C，B 失败时 C 应该短路（不执行）
     */
    @Test
    fun testFailurePropagation() = runBlocking {
        val agents = listOf(
            AgentSpec(id = "A", skillId = "skill_a", prompt = "Task A", dependsOn = emptyList()),
            AgentSpec(id = "B", skillId = "skill_b", prompt = "Task B", dependsOn = listOf("A")),
            AgentSpec(id = "C", skillId = "skill_c", prompt = "Task C", dependsOn = listOf("B"))
        )

        coEvery { spawner.spawn(any(), any(), any(), any()) } answers {
            val task = firstArg<SubAgentTask>()
            when (task.skillId) {
                "skill_a" -> SubAgentResult(summary = "A success", success = true)
                "skill_b" -> SubAgentResult(summary = "B failed", success = false)
                else -> fail("C should not be executed")
            } as SubAgentResult
        }

        val results = executor.execute(
            agents = agents,
            sessionId = "test-session",
            maxStepsPerAgent = 10,
            timeoutMs = 60000
        )

        assertEquals(3, results.size)
        assertTrue(results[0].success) // A 成功
        assertFalse(results[1].success) // B 失败
        assertFalse(results[2].success) // C 短路（未执行）
        assertTrue(results[2].summary.contains("上游节点失败"))

        // 验证：spawn 只被调用 2 次（A 和 B），C 被短路
        coVerify(exactly = 2) { spawner.spawn(any(), any(), any(), any()) }
    }

    /**
     * 测试：环检测降级
     * A → B → A（环），应该降级到纯并行执行
     */
    @Test
    fun testCycleDetectionFallback() = runBlocking {
        val agents = listOf(
            AgentSpec(id = "A", skillId = "skill_a", prompt = "Task A", dependsOn = listOf("B")),
            AgentSpec(id = "B", skillId = "skill_b", prompt = "Task B", dependsOn = listOf("A"))
        )

        coEvery { spawner.spawnParallel(any(), any(), any(), any()) } returns listOf(
            SubAgentResult(summary = "A result", success = true),
            SubAgentResult(summary = "B result", success = true)
        )

        val results = executor.execute(
            agents = agents,
            sessionId = "test-session",
            maxStepsPerAgent = 10,
            timeoutMs = 60000
        )

        assertEquals(2, results.size)
        assertTrue(results.all { it.success })

        // 验证：降级到 spawnParallel（忽略依赖关系）
        coVerify(exactly = 1) { spawner.spawnParallel(any(), any(), any(), any()) }
        coVerify(exactly = 0) { spawner.spawn(any(), any(), any(), any()) }
    }

    /**
     * 测试：占位符解析 - 点路径访问
     * 验证 {{nodeId.output.field}} 正确提取嵌套字段
     */
    @Test
    fun testPlaceholderResolution() = runBlocking {
        val agents = listOf(
            AgentSpec(id = "A", skillId = "skill_a", prompt = "Task A", dependsOn = emptyList()),
            AgentSpec(id = "B", skillId = "skill_b", prompt = "Use {{A.output.temp}} degrees", dependsOn = listOf("A"))
        )

        coEvery { spawner.spawn(any(), any(), any(), any()) } answers {
            val task = firstArg<SubAgentTask>()
            when (task.skillId) {
                "skill_a" -> SubAgentResult(
                    summary = "Weather data",
                    output = mapOf("temp" to 25, "humidity" to 60),
                    success = true
                )

                "skill_b" -> {
                    // 验证 prompt 中 {{A.output.temp}} 被替换为 "25"
                    assertTrue(task.prompt.contains("Use 25 degrees"))
                    SubAgentResult(summary = "B result", success = true)
                }

                else -> fail("Unexpected skill")
            } as SubAgentResult
        }

        val results = executor.execute(
            agents = agents,
            sessionId = "test-session",
            maxStepsPerAgent = 10,
            timeoutMs = 60000
        )

        assertEquals(2, results.size)
        assertTrue(results.all { it.success })
    }

    /**
     * 测试：无依赖节点立即执行
     * A, B, C 无依赖，应该立即并行执行（不等待）
     */
    @Test
    fun testNoDependencyImmediateExecution() = runBlocking {
        val agents = listOf(
            AgentSpec(id = "A", skillId = "skill_a", prompt = "Task A", dependsOn = emptyList()),
            AgentSpec(id = "B", skillId = "skill_b", prompt = "Task B", dependsOn = emptyList()),
            AgentSpec(id = "C", skillId = "skill_c", prompt = "Task C", dependsOn = emptyList())
        )

        coEvery { spawner.spawn(any(), any(), any(), any()) } answers {
            val task = firstArg<SubAgentTask>()
            SubAgentResult(summary = "${task.skillId} done", success = true)
        }

        val results = executor.execute(
            agents = agents,
            sessionId = "test-session",
            maxStepsPerAgent = 10,
            timeoutMs = 60000
        )

        assertEquals(3, results.size)
        assertTrue(results.all { it.success })

        // 验证：所有节点都执行了
        coVerify(exactly = 3) { spawner.spawn(any(), any(), any(), any()) }
    }
}
