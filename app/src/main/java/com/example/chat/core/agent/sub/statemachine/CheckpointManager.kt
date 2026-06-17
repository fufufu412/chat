package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.protocol.APIMessage
import java.util.concurrent.ConcurrentHashMap

/**
 * 检查点管理器
 *
 * 负责 SubAgent 检查点的保存和管理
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
            messageHistory = messageHistory.toList(),
            toolResults = toolResults.toMap(),
            tokensUsed = tokensUsed,
            createdAt = System.currentTimeMillis(),
            metadata = metadata
        )

        checkpoints[checkpointId] = checkpoint
        taskIndex.getOrPut(taskId) { java.util.concurrent.CopyOnWriteArrayList<String>() }.add(checkpointId)

        trimCheckpointsForTask(taskId)
        cleanExpiredCheckpoints()

        Log.i(TAG, "检查点已保存: $checkpointId (任务: $taskId, 迭代: $iteration, 状态: $state)")

        return checkpoint
    }

    /**
     * 获取任务最新的检查点
     */
    fun getLatestCheckpoint(taskId: String): SubAgentCheckpoint? {
        val checkpointIds = taskIndex[taskId] ?: return null
        if (checkpointIds.isEmpty()) return null
        val latestId = checkpointIds.last()
        return checkpoints[latestId]
    }

    // === 私有方法 ===

    private fun generateCheckpointId(taskId: String): String {
        return "ckpt_${taskId}_${System.currentTimeMillis()}"
    }

    private fun isExpired(checkpoint: SubAgentCheckpoint): Boolean {
        val elapsed = System.currentTimeMillis() - checkpoint.createdAt
        return elapsed > checkpointExpiryMs
    }

    private fun deleteCheckpoint(checkpointId: String): Boolean {
        val checkpoint = checkpoints.remove(checkpointId)
        if (checkpoint != null) {
            taskIndex[checkpoint.taskId]?.remove(checkpointId)
            Log.d(TAG, "检查点已删除: $checkpointId")
            return true
        }
        return false
    }

    private fun trimCheckpointsForTask(taskId: String) {
        val checkpointIds = taskIndex[taskId] ?: return
        if (checkpointIds.size > maxCheckpointsPerTask) {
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
