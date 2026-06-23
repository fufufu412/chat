package com.example.chat.core.agent.tool.builtin

/**
 * Planner-First 架构中所有内建（元）工具的名称常量。
 *
 * 这些工具不走 [com.example.chat.core.agent.tool.ToolExecutor]，
 * 而是被 [com.example.chat.core.agent.tool.ToolDispatcher] 拦截后由
 * [com.example.chat.core.agent.planner.PlannerRunner] 自行处理。
 *
 * 与 Hermes 对齐：
 * - `finish` 是 ReAct 循环的终止信号
 * - `ask_user` 是 clarify 工具，向用户请求澄清
 * - `delegate_tasks` 是 hermes 的 `delegate_task` 多任务版本，用于并行/依赖编排
 */
object BuiltinToolNames {
    const val FINISH = "finish"
    const val ASK_USER = "ask_user"
    const val DELEGATE_TASKS = "delegate_tasks"
    const val LOAD_SKILL = "load_skill"

    val ALL: Set<String> = setOf(FINISH, ASK_USER, DELEGATE_TASKS, LOAD_SKILL)
}
