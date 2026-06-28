package com.example.chat.core.agent.tool

import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * delegate_tasks 元工具的调度器（Hermes 并行原语，替代旧 spawn_parallel）。
 *
 * 输入：LLM 提交的子任务列表 `[{id, prompt, skill_id?, depends_on?, max_retries?, timeout_ms?, failure_strategy?}, ...]`
 * 输出：每个子任务的执行摘要（按 id 聚合）
 *
 * 调度策略（Kahn 拓扑分层）：
 * - 同层（互不依赖）任务通过 `supervisorScope + async` 并行执行
 * - 跨层依赖按拓扑序串行，下游任务可拿到上游 summary 作为 prompt 补充
 *
 * v2 增强：
 * - 任务状态机（PENDING → RUNNING → COMPLETED / FAILED / SKIPPED）
 * - 并发限流（Semaphore(maxChildren)）
 * - 失败策略（PROPAGATE: 上游失败→下游跳过 / ISOLATE: 上游失败不影响下游）
 * - 重试机制（maxRetries > 0 时失败后自动重试，指数退避）
 * - 数据流引用（${tasks.xxx.result} 占位符替换，由 DelegateTaskExecutor 调用）
 */
class DelegateTasksScheduler {

    companion object {
        private const val TAG = "DelegateScheduler"
        /** 重试退避基数（毫秒） */
        private const val RETRY_BACKOFF_BASE_MS = 1000L
    }

    // ─── 任务状态机 ───

    enum class TaskState {
        PENDING,    // 等待前置依赖完成
        RUNNING,    // 正在执行
        COMPLETED,  // 执行成功
        FAILED,     // 执行失败（含重试耗尽）
        SKIPPED     // 因上游失败被跳过
    }

    // ─── 失败策略 ───

    enum class FailureStrategy {
        /** 上游失败 → 下游标记为 SKIPPED（推荐） */
        PROPAGATE,
        /** 上游失败不影响下游执行（下游拿不到上游结果但可继续） */
        ISOLATE
    }

    // ─── 数据模型 ───

    data class Task(
        val id: String,
        val prompt: String,
        val skillId: String?,
        val dependsOn: List<String>,
        /** 单任务最大重试次数（0 = 不重试，由 DelegationConfig.defaultMaxRetries 填充） */
        val maxRetries: Int = 0,
        /** 单任务超时毫秒（0 = 用全局 defaultTimeoutMs，由 DelegateTaskExecutor 填充） */
        val timeoutMs: Long = 0L,
        /** 失败策略（由 DelegationConfig.defaultFailureStrategy 填充） */
        val failureStrategy: FailureStrategy = FailureStrategy.PROPAGATE
    )

    data class TaskOutcome(
        val id: String,
        val summary: String,
        val success: Boolean,
        val tokensUsed: Int,
        /** 任务最终状态 */
        val state: TaskState = if (success) TaskState.COMPLETED else TaskState.FAILED,
        /** 实际重试次数 */
        val retryCount: Int = 0,
        /** 单任务执行耗时（毫秒） */
        val durationMs: Long = 0L
    )

    /**
     * DAG 整体执行结果。
     *
     * 含所有任务 outcome + 统计摘要，供 DelegateTaskExecutor 格式化输出。
     */
    data class DAGResult(
        val outcomes: List<TaskOutcome>,
        val totalDurationMs: Long,
        val successCount: Int,
        val failureCount: Int,
        val skippedCount: Int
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
     * 按拓扑分层执行任务（v2 增强）。
     *
     * @param tasks 全部子任务
     * @param maxChildren 同层最大并发数（Semaphore 限流）
     * @param executor 单个任务的执行函数：(task, upstreamOutcomes) -> TaskOutcome
     *                 upstreamOutcomes 含本任务依赖的所有上游任务结果（按 id 索引）
     * @return DAGResult 含所有 outcome + 统计
     */
    suspend fun execute(
        tasks: List<Task>,
        maxChildren: Int = 4,
        executor: suspend (Task, Map<String, TaskOutcome>) -> TaskOutcome
    ): DAGResult {
        if (tasks.isEmpty()) {
            return DAGResult(outcomes = emptyList(), totalDurationMs = 0L, successCount = 0, failureCount = 0, skippedCount = 0)
        }
        val dagStartedAt = System.currentTimeMillis()
        val layered = layer(tasks)
        val allOutcomes = LinkedHashMap<String, TaskOutcome>(tasks.size)
        val semaphore = Semaphore(maxChildren.coerceAtLeast(1))

        Log.d(TAG, "delegate.execute layers=${layered.size} totalTasks=${tasks.size} maxChildren=$maxChildren")

        for ((layerIdx, layer) in layered.withIndex()) {
            Log.d(TAG, "delegate.layer #$layerIdx size=${layer.size} ids=${layer.map { it.id }}")

            // 先检查哪些任务需要跳过（上游失败 + PROPAGATE 策略）
            val skippableTasks = layer.filter { task ->
                shouldSkip(task, allOutcomes)
            }

            // 跳过的任务直接记录 outcome
            skippableTasks.forEach { task ->
                val skipOutcome = TaskOutcome(
                    id = task.id,
                    summary = "已跳过：上游任务失败（策略=${task.failureStrategy}）",
                    success = false,
                    tokensUsed = 0,
                    state = TaskState.SKIPPED,
                    retryCount = 0,
                    durationMs = 0L
                )
                allOutcomes[task.id] = skipOutcome
                Log.d(TAG, "delegate.task ${task.id} SKIPPED (upstream failure)")
            }

            // 执行非跳过的任务
            val executableTasks = layer.filter { task -> !shouldSkip(task, allOutcomes) }
            if (executableTasks.isEmpty()) continue

            val results: List<TaskOutcome> = if (executableTasks.size == 1) {
                val t = executableTasks.first()
                val upstreams = collectUpstreams(t, allOutcomes)
                listOf(executeWithRetry(t, upstreams, executor, semaphore))
            } else {
                supervisorScope {
                    executableTasks.map { task ->
                        async {
                            val upstreams = collectUpstreams(task, allOutcomes)
                            executeWithRetry(task, upstreams, executor, semaphore)
                        }
                    }.awaitAll()
                }
            }
            results.forEach { allOutcomes[it.id] = it }
        }

        val outcomes = allOutcomes.values.toList()
        val totalDurationMs = System.currentTimeMillis() - dagStartedAt
        return DAGResult(
            outcomes = outcomes,
            totalDurationMs = totalDurationMs,
            successCount = outcomes.count { it.state == TaskState.COMPLETED },
            failureCount = outcomes.count { it.state == TaskState.FAILED },
            skippedCount = outcomes.count { it.state == TaskState.SKIPPED }
        )
    }

    // ─── 内部方法 ───

    /**
     * 检查任务是否应被跳过。
     *
     * 规则：任一上游 FAILED 且当前策略为 PROPAGATE → SKIPPED。
     * ISOLATE 策略下上游失败不阻断下游。
     */
    private fun shouldSkip(task: Task, allOutcomes: Map<String, TaskOutcome>): Boolean {
        if (task.dependsOn.isEmpty()) return false
        if (task.failureStrategy == FailureStrategy.ISOLATE) return false
        return task.dependsOn.any { dep ->
            allOutcomes[dep]?.state == TaskState.FAILED || allOutcomes[dep]?.state == TaskState.SKIPPED
        }
    }

    /**
     * 带重试的任务执行。
     *
     * 失败后 retryCount < maxRetries 时自动重试，指数退避。
     * 重试间延迟：RETRY_BACKOFF_BASE_MS * 2^retryAttempt（1s, 2s, 4s, ...）
     */
    private suspend fun executeWithRetry(
        task: Task,
        upstreams: Map<String, TaskOutcome>,
        executor: suspend (Task, Map<String, TaskOutcome>) -> TaskOutcome,
        semaphore: Semaphore
    ): TaskOutcome {
        var attempt = 0
        val maxAttempts = task.maxRetries + 1  // 首次执行 + 重试次数

        while (attempt < maxAttempts) {
            val taskStartedAt = System.currentTimeMillis()
            attempt++

            val outcome = try {
                semaphore.withPermit {
                    Log.d(TAG, "delegate.task ${task.id} attempt=$attempt/$maxAttempts")
                    executor(task, upstreams)
                }
            } catch (e: Exception) {
                Log.e(TAG, "delegate.task ${task.id} attempt=$attempt failed: ${e.message}", e)
                TaskOutcome(
                    id = task.id,
                    summary = "执行失败：${e.message}",
                    success = false,
                    tokensUsed = 0,
                    state = TaskState.FAILED,
                    retryCount = attempt - 1,
                    durationMs = System.currentTimeMillis() - taskStartedAt
                )
            }

            // 成功或耗尽重试 → 返回
            if (outcome.success || outcome.state == TaskState.SKIPPED) {
                return outcome.copy(
                    retryCount = attempt - 1,
                    durationMs = outcome.durationMs + (System.currentTimeMillis() - taskStartedAt - outcome.durationMs)
                )
            }

            // 失败但还有重试机会 → 退避后继续
            if (attempt < maxAttempts) {
                val backoffMs = RETRY_BACKOFF_BASE_MS * (1L shl (attempt - 1))  // 1s, 2s, 4s...
                Log.d(TAG, "delegate.task ${task.id} retrying in ${backoffMs}ms (attempt=$attempt)")
                delay(backoffMs)
            }
        }

        // 所有重试耗尽，返回最后一次的失败结果
        // 如果没进入循环（maxAttempts=0），返回默认失败
        return TaskOutcome(
            id = task.id,
            summary = "执行失败：重试 ${task.maxRetries} 次后仍不成功",
            success = false,
            tokensUsed = 0,
            state = TaskState.FAILED,
            retryCount = task.maxRetries,
            durationMs = 0L
        )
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
