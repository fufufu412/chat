package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.protocol.APIMessage
import java.util.concurrent.ConcurrentHashMap

/**
 * 检查点管理器
 *
 * 负责 SubAgent 检查点的保存、恢复和管理
 *
 * 特性：
 * - 内存存储（快速访问）
 * - 任务关联（按 taskId 分组）
 * - 数量限制（防止内存泄漏）
 * - 自动清理（过期检查点）
 *
 * 使用方式：
 * ```kotlin
 * val manager = CheckpointManager()
 *
 * // 保存检查点
 * val checkpoint = manager.saveCheckpoint(taskId, iteration, state, messages, results)
 *
 * // 恢复检查点
 * val restored = manager.restoreCheckpoint(checkpointId)
 *
 * // 列出任务的检查点
 * val checkpoints = manager.listCheckpoints(taskId)
 * ```
 */
class CheckpointManager(
    /** 每个任务最大检查点数量 */
    private val maxCheckpointsPerTask: Int = 5,

    /** 检查点过期时间（毫秒），默认 30 分钟 */
    private val checkpointExpiryMs: Long = 30 * 60 * 1000L
) {
    companion object {
        private const val TAG = "CheckpointManager"
    }

    /** 检查点存储：checkpointId -> SubAgentCheckpoint */
    private val checkpoints = ConcurrentHashMap<String, SubAgentCheckpoint>()

    /** 任务索引：taskId -> List<checkpointId> */
    private val taskIndex = ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<String>>()

    /**
     * 保存检查点
     *
     * @param taskId 任务 ID
     * @param iteration 当前迭代数
     * @param state 当前状态
     * @param messageHistory 消息历史
     * @param toolResults 工具执行结果
     * @param tokensUsed 已消耗 token
     * @param metadata 扩展元数据
     * @return 创建的检查点
     */
    fun saveCheckpoint(
        taskId: String,
        iteration: Int,
        state: SubAgentState,
        messageHistory: List<APIMessage>,
        toolResults: Map<String, ToolNodeOutput>,
        tokensUsed: Int,
        metadata: Map<String, Any?> = emptyMap()
    ): SubAgentCheckpoint {
        val checkpointId = generateCheckpointId(taskId)

        val checkpoint = SubAgentCheckpoint(
            checkpointId = checkpointId,
            taskId = taskId,
            iteration = iteration,
            state = state,
            messageHistory = messageHistory.toList(), // 复制以防止外部修改
            toolResults = toolResults.toMap(),
            tokensUsed = tokensUsed,
            createdAt = System.currentTimeMillis(),
            metadata = metadata
        )

        // 存储检查点
        checkpoints[checkpointId] = checkpoint

        // 更新任务索引
        taskIndex.getOrPut(taskId) { java.util.concurrent.CopyOnWriteArrayList<String>() }.add(checkpointId)

        // 清理过多的检查点
        trimCheckpointsForTask(taskId)

        // 清理过期检查点
        cleanExpiredCheckpoints()

        Log.i(TAG, "检查点已保存: $checkpointId (任务: $taskId, 迭代: $iteration, 状态: $state)")

        return checkpoint
    }

    /**
     * 从状态机上下文创建检查点
     */
    fun saveCheckpointFromContext(
        context: SubAgentContext,
        messageHistory: List<APIMessage>,
        toolResults: Map<String, ToolNodeOutput>
    ): SubAgentCheckpoint {
        return saveCheckpoint(
            taskId = context.taskId,
            iteration = context.iteration,
            state = context.currentState,
            messageHistory = messageHistory,
            toolResults = toolResults,
            tokensUsed = context.tokensUsed
        )
    }

    /**
     * 恢复检查点
     *
     * @param checkpointId 检查点 ID
     * @return 检查点数据，如果不存在则返回 null
     */
    fun restoreCheckpoint(checkpointId: String): SubAgentCheckpoint? {
        val checkpoint = checkpoints[checkpointId]

        if (checkpoint == null) {
            Log.w(TAG, "检查点不存在: $checkpointId")
            return null
        }

        // 检查是否过期
        if (isExpired(checkpoint)) {
            Log.w(TAG, "检查点已过期: $checkpointId")
            deleteCheckpoint(checkpointId)
            return null
        }

        Log.i(TAG, "检查点已恢复: $checkpointId (任务: ${checkpoint.taskId}, 迭代: ${checkpoint.iteration})")
        return checkpoint
    }

    /**
     * 获取任务最新的检查点
     *
     * @param taskId 任务 ID
     * @return 最新检查点，如果不存在则返回 null
     */
    fun getLatestCheckpoint(taskId: String): SubAgentCheckpoint? {
        val checkpointIds = taskIndex[taskId] ?: return null

        if (checkpointIds.isEmpty()) return null

        // 获取最后一个检查点（最新的）
        val latestId = checkpointIds.last()
        return checkpoints[latestId]
    }

    /**
     * 列出任务的所有检查点
     *
     * @param taskId 任务 ID
     * @return 检查点列表（按创建时间升序）
     */
    fun listCheckpoints(taskId: String): List<SubAgentCheckpoint> {
        val checkpointIds = taskIndex[taskId] ?: return emptyList()

        return checkpointIds
            .mapNotNull { checkpoints[it] }
            .sortedBy { it.createdAt }
    }

    /**
     * 删除检查点
     *
     * @param checkpointId 检查点 ID
     * @return 是否成功删除
     */
    fun deleteCheckpoint(checkpointId: String): Boolean {
        val checkpoint = checkpoints.remove(checkpointId)

        if (checkpoint != null) {
            // 从任务索引中移除
            taskIndex[checkpoint.taskId]?.remove(checkpointId)
            Log.d(TAG, "检查点已删除: $checkpointId")
            return true
        }

        return false
    }

    /**
     * 删除任务的所有检查点
     *
     * @param taskId 任务 ID
     * @return 删除的检查点数量
     */
    fun deleteCheckpointsForTask(taskId: String): Int {
        val checkpointIds = taskIndex.remove(taskId) ?: return 0

        var deletedCount = 0
        for (id in checkpointIds) {
            if (checkpoints.remove(id) != null) {
                deletedCount++
            }
        }

        Log.d(TAG, "已删除任务 $taskId 的 $deletedCount 个检查点")
        return deletedCount
    }

    /**
     * 清理所有检查点
     */
    fun clearAll() {
        val count = checkpoints.size
        checkpoints.clear()
        taskIndex.clear()
        Log.d(TAG, "已清理所有 $count 个检查点")
    }

    /**
     * 获取检查点统计信息
     */
    fun getStats(): CheckpointStats {
        val totalCheckpoints = checkpoints.size
        val totalTasks = taskIndex.size
        val totalMessages = checkpoints.values.sumOf { it.messageHistory.size }
        val totalTokens = checkpoints.values.sumOf { it.tokensUsed }

        return CheckpointStats(
            totalCheckpoints = totalCheckpoints,
            totalTasks = totalTasks,
            totalMessages = totalMessages,
            totalTokens = totalTokens,
            oldestCheckpointTime = checkpoints.values.minByOrNull { it.createdAt }?.createdAt,
            newestCheckpointTime = checkpoints.values.maxByOrNull { it.createdAt }?.createdAt
        )
    }

    /**
     * 检查是否存在检查点
     */
    fun hasCheckpoint(checkpointId: String): Boolean {
        return checkpoints.containsKey(checkpointId)
    }

    /**
     * 检查任务是否有检查点
     */
    fun hasCheckpointsForTask(taskId: String): Boolean {
        val ids = taskIndex[taskId]
        return ids != null && ids.isNotEmpty()
    }

    // === 私有方法 ===

    /**
     * 生成检查点 ID
     */
    private fun generateCheckpointId(taskId: String): String {
        return "ckpt_${taskId}_${System.currentTimeMillis()}"
    }

    /**
     * 检查检查点是否过期
     */
    private fun isExpired(checkpoint: SubAgentCheckpoint): Boolean {
        val elapsed = System.currentTimeMillis() - checkpoint.createdAt
        return elapsed > checkpointExpiryMs
    }

    /**
     * 清理任务的过多检查点
     */
    private fun trimCheckpointsForTask(taskId: String) {
        val checkpointIds = taskIndex[taskId] ?: return

        if (checkpointIds.size > maxCheckpointsPerTask) {
            // 删除最旧的检查点
            val toRemove = checkpointIds.size - maxCheckpointsPerTask
            val sortedIds = checkpointIds
                .mapNotNull { id -> checkpoints[id]?.let { checkpoint -> id to checkpoint } }
                .sortedBy { it.second.createdAt }

            for (i in 0 until toRemove) {
                val (id, _) = sortedIds[i]
                deleteCheckpoint(id)
            }

            Log.d(TAG, "已清理任务 $taskId 的 $toRemove 个旧检查点")
        }
    }

    /**
     * 清理过期检查点
     */
    private fun cleanExpiredCheckpoints() {
        val expiredIds = checkpoints.values
            .filter { isExpired(it) }
            .map { it.checkpointId }

        for (id in expiredIds) {
            deleteCheckpoint(id)
        }

        if (expiredIds.isNotEmpty()) {
            Log.d(TAG, "已清理 ${expiredIds.size} 个过期检查点")
        }
    }
}

/**
 * 检查点统计信息
 */
data class CheckpointStats(
    /** 检查点总数 */
    val totalCheckpoints: Int,

    /** 任务总数 */
    val totalTasks: Int,

    /** 消息总数 */
    val totalMessages: Int,

    /** Token 总数 */
    val totalTokens: Int,

    /** 最旧检查点时间 */
    val oldestCheckpointTime: Long?,

    /** 最新检查点时间 */
    val newestCheckpointTime: Long?
) {
    /**
     * 生成简要报告
     */
    fun toBriefReport(): String {
        return buildString {
            appendLine("=== 检查点统计 ===")
            appendLine("检查点数: $totalCheckpoints")
            appendLine("任务数: $totalTasks")
            appendLine("消息数: $totalMessages")
            appendLine("Token数: $totalTokens")
            oldestCheckpointTime?.let { appendLine("最旧: ${formatTime(it)}") }
            newestCheckpointTime?.let { appendLine("最新: ${formatTime(it)}") }
        }
    }

    private fun formatTime(timestamp: Long): String {
        val elapsed = System.currentTimeMillis() - timestamp
        return when {
            elapsed < 1000 -> "${elapsed}ms"
            elapsed < 60_000 -> "${elapsed / 1000}s"
            else -> "${elapsed / 60_000}m"
        }
    }
}