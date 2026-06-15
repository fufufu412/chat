package com.example.chat.core.chat

/**
 * Orchestrator 实时 token 增量事件
 *
 * OrchestratorAgent 在 planner / executor 累加 token 时回调，UI 层订阅此事件实时更新顶栏 token 占比。
 * 注意：plannerCumulative / executorCumulative 来自不同的回调点，订阅方需自行维护累加。
 */
data class OrchestratorTokenTick(
    /** 0 表示本次是 executor 回调；>0 表示本次是 planner 回调 */
    val plannerCumulative: Int,
    /** 0 表示本次是 planner 回调；>0 表示本次是 executor 回调 */
    val executorCumulative: Int
) {
    /** 本次增量事件贡献的 token 数（planner 或 executor 其中之一） */
    val deltaTokens: Int = plannerCumulative + executorCumulative
}
