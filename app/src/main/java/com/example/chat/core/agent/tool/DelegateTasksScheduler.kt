package com.example.chat.core.agent.tool

import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

/**
 * delegate_tasks 元工具的调度器（Hermes 并行原语，替代旧 spawn_parallel）。
 *
 * 输入：LLM 提交的子任务列表 `[{id, prompt, skill_id?, depends_on?}, ...]`
 * 输出：每个子任务的执行摘要（按 id 聚合）
 *
 * 调度策略（Kahn 拓扑分层）：
 * - 同层（互不依赖）任务通过 `supervisorScope + async` 并行执行
 * - 跨层依赖按拓扑序串行，下游任务可拿到上游 summary 作为 prompt 补充
 *
 * 实施要点：
 * - **task 执行委托给 [com.example.chat.core.agent.planner.PlannerRunner]**：
 *   每个子任务 = 同一 PlannerRunner 实例的一次嵌套 run()，共享同一 ToolRegistry / SkillRegistry
 * - 子任务 message history 与父任务隔离（隔离 ContextSnapshot 的 conversationHistory）
 *
 * 阶段 C：定义结构 + 拓扑排序 + 并行调度框架；任务执行函数通过参数注入（避免循环依赖 PlannerRunner）
 */
class DelegateTasksScheduler {

    companion object {
        private const val TAG = "DelegateScheduler"
    }

    data class Task(
        val id: String,
        val prompt: String,
        val skillId: String?,
        val dependsOn: List<String>
    )

    data class TaskOutcome(
        val id: String,
        val summary: String,
        val success: Boolean,
        val tokensUsed: Int
    )

    /**
     * Kahn 算法分层。
     *
     * @return 每层为一个 List<Task>，同层任务可并行执行
     * @throws IllegalArgumentException 如果存在循环依赖或未知 id 引用
     */
    fun layer(tasks: List<Task>): List<List<Task>> {
        if (tasks.isEmpty()) return emptyList()

        // 校验 id 唯一性
        val ids = tasks.map { it.id }.toSet()
        require(ids.size == tasks.size) { "duplicate task id in delegate_tasks" }

        // 校验依赖引用
        for (t in tasks) {
            for (dep in t.dependsOn) {
                require(dep in ids) { "task ${t.id} depends on unknown id '$dep'" }
            }
        }

        val remaining = tasks.associateBy { it.id }.toMutableMap()
        val completed = HashSet<String>()
        val layers = mutableListOf<List<Task>>()

        while (remaining.isNotEmpty()) {
            // 当前层 = 所有依赖已完成的任务
            val ready = remaining.values.filter { task ->
                task.dependsOn.all { it in completed }
            }
            require(ready.isNotEmpty()) {
                "circular dependency detected: remaining=${remaining.keys}"
            }

            layers.add(ready)
            ready.forEach {
                remaining.remove(it.id)
                completed.add(it.id)
            }
        }

        return layers
    }

    /**
     * 按拓扑分层执行任务。
     *
     * @param tasks 全部子任务
     * @param executor 单个任务的执行函数：(task, upstreamOutcomes) -> TaskOutcome
     *                 upstreamOutcomes 含本任务依赖的所有上游任务结果（按 id 索引）
     */
    suspend fun execute(
        tasks: List<Task>,
        executor: suspend (Task, Map<String, TaskOutcome>) -> TaskOutcome
    ): List<TaskOutcome> {
        if (tasks.isEmpty()) return emptyList()
        val layered = layer(tasks)
        val allOutcomes = LinkedHashMap<String, TaskOutcome>(tasks.size)

        Log.d(TAG, "delegate.execute layers=${layered.size} totalTasks=${tasks.size}")

        for ((layerIdx, layer) in layered.withIndex()) {
            Log.d(TAG, "delegate.layer #$layerIdx size=${layer.size} ids=${layer.map { it.id }}")
            val results: List<TaskOutcome> = if (layer.size == 1) {
                val t = layer.first()
                val upstreams = collectUpstreams(t, allOutcomes)
                listOf(executor(t, upstreams))
            } else {
                supervisorScope {
                    layer.map { task ->
                        async {
                            val upstreams = collectUpstreams(task, allOutcomes)
                            try {
                                executor(task, upstreams)
                            } catch (e: Exception) {
                                Log.e(TAG, "delegate.task ${task.id} failed: ${e.message}", e)
                                TaskOutcome(
                                    id = task.id,
                                    summary = "执行失败：${e.message}",
                                    success = false,
                                    tokensUsed = 0
                                )
                            }
                        }
                    }.awaitAll()
                }
            }
            results.forEach { allOutcomes[it.id] = it }
        }

        return allOutcomes.values.toList()
    }

    private fun collectUpstreams(
        task: Task,
        allOutcomes: Map<String, TaskOutcome>
    ): Map<String, TaskOutcome> {
        if (task.dependsOn.isEmpty()) return emptyMap()
        val m = LinkedHashMap<String, TaskOutcome>(task.dependsOn.size)
        for (dep in task.dependsOn) {
            allOutcomes[dep]?.let { m[dep] = it }
        }
        return m
    }
}
