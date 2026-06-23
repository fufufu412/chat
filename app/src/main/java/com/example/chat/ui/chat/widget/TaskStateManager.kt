package com.example.chat.ui.chat.widget

/**
 * 任务状态管理器
 *
 * 职责：
 * - 按 sessionId 分组管理任务状态
 * - 固定上限 4 个活跃任务
 * - 新 session 时即时清空旧状态
 */
class TaskStateManager {

    /** 任务唯一标识 */
    data class TaskId(val sessionId: String, val agentId: String)

    /** 任务状态 */
    sealed class TaskState {
        abstract val taskId: TaskId
        abstract val skillId: String?
        abstract val promptPreview: String

        data class Loading(
            override val taskId: TaskId,
            override val skillId: String?,
            override val promptPreview: String,
            val toolName: String? = null,
            val toolContext: String? = null,
            val paramLines: List<ToolCardRenderer.ParamLine> = emptyList()
        ) : TaskState()

        data class Success(
            override val taskId: TaskId,
            override val skillId: String?,
            override val promptPreview: String,
            val summary: String
        ) : TaskState()

        data class Error(
            override val taskId: TaskId,
            override val skillId: String?,
            override val promptPreview: String,
            val error: String
        ) : TaskState()
    }

    companion object {
        const val MAX_ACTIVE_TASKS = 4
    }

    private val tasks = mutableListOf<TaskState>()
    private var currentSessionId: String? = null

    /**
     * 新 session 开始时即时清空
     * 解决状态残留问题
     */
    fun onNewSession(sessionId: String) {
        if (sessionId != currentSessionId) {
            currentSessionId = sessionId
            tasks.clear()
        }
    }

    /**
     * 更新任务状态
     * - 同 taskId 的状态会被替换
     * - 超过上限时移除最旧的已完成任务
     */
    fun updateTask(state: TaskState) {
        val existingIndex = tasks.indexOfFirst { it.taskId == state.taskId }
        if (existingIndex >= 0) {
            tasks[existingIndex] = state
        } else {
            // 超过上限时移除最旧的已完成任务
            if (tasks.size >= MAX_ACTIVE_TASKS) {
                val completedIndex = tasks.indexOfFirst {
                    it is TaskState.Success || it is TaskState.Error
                }
                if (completedIndex >= 0) {
                    tasks.removeAt(completedIndex)
                } else {
                    // 没有已完成的任务，移除最旧的
                    tasks.removeAt(0)
                }
            }
            tasks.add(state)
        }
    }

    /**
     * 清空所有任务
     */
    fun clear() {
        tasks.clear()
    }

    /**
     * 获取显示列表
     */
    fun getDisplayTasks(): List<TaskState> = tasks.toList()

    /**
     * 当前 session ID
     */
    fun getCurrentSessionId(): String? = currentSessionId
}
