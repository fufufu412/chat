package com.example.chat.ui.chat.widget

import org.junit.Assert.*
import org.junit.Test

class TaskStateManagerTest {

    @Test
    fun `onNewSession clears previous tasks`() {
        val manager = TaskStateManager()
        val taskId = TaskStateManager.TaskId("session_1", "agent_0")
        manager.updateTask(TaskStateManager.TaskState.Loading(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "test task"
        ))
        assertEquals(1, manager.getDisplayTasks().size)

        manager.onNewSession("session_2")
        assertEquals(0, manager.getDisplayTasks().size)
    }

    @Test
    fun `updateTask adds new task`() {
        val manager = TaskStateManager()
        val taskId = TaskStateManager.TaskId("session_1", "agent_0")
        val state = TaskStateManager.TaskState.Loading(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "test task"
        )
        manager.onNewSession("session_1")
        manager.updateTask(state)
        val tasks = manager.getDisplayTasks()
        assertEquals(1, tasks.size)
        assertEquals("agent_0", (tasks[0] as TaskStateManager.TaskState.Loading).taskId.agentId)
    }

    @Test
    fun `updateTask replaces existing task with same taskId`() {
        val manager = TaskStateManager()
        val taskId = TaskStateManager.TaskId("session_1", "agent_0")
        manager.onNewSession("session_1")
        manager.updateTask(TaskStateManager.TaskState.Loading(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "loading"
        ))
        manager.updateTask(TaskStateManager.TaskState.Success(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "loading",
            summary = "done"
        ))
        val tasks = manager.getDisplayTasks()
        assertEquals(1, tasks.size)
        assertTrue(tasks[0] is TaskStateManager.TaskState.Success)
    }

    @Test
    fun `max active tasks limit is 4`() {
        val manager = TaskStateManager()
        manager.onNewSession("session_1")
        for (i in 0..5) {
            manager.updateTask(TaskStateManager.TaskState.Loading(
                taskId = TaskStateManager.TaskId("session_1", "agent_$i"),
                skillId = "skill_$i",
                promptPreview = "task_$i"
            ))
        }
        val tasks = manager.getDisplayTasks()
        assertEquals(4, tasks.size)
    }
}
