package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.action.AgentAction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 回归测试：批量规划下 Planner 盲写的 finish.answer 不应覆盖成功子代理的真实结果。
 *
 * 复现 bug：天津/长沙并行天气查询，两个子代理均成功并返回真实天气，
 * 但 Planner 盲写的 finish.answer 是"暂时没有拿到...数据"，旧逻辑直接采用该答案，
 * 丢弃了真实 observation。
 */
class OrchestratorFinalAnswerTest {

    private val parallelAction = AgentAction.SpawnParallel(
        agents = listOf(
            AgentAction.SpawnAgent(prompt = "查询天津明天天气"),
            AgentAction.SpawnAgent(prompt = "查询长沙明天天气")
        )
    )

    @Test
    fun `成功并行执行后优先采用真实 observation 而非 Planner 盲写答案`() {
        val plannerAnswer = "暂时没有拿到明天天津和长沙的天气预报数据呢"
        // 使用协议实际输出格式：[成功 子agent xxx]；最终回复应剥离内部标签，保留真实内容。
        val observation = "[成功 子agent mcp_aaa] 天津明天晴，12~22℃\n[成功 子agent mcp_bbb] 长沙明天小雨，15~24℃"
        val expected = "天津明天晴，12~22℃\n长沙明天小雨，15~24℃"

        val result = OrchestratorAgent.selectFinalAnswer(
            plannerAnswer = plannerAnswer,
            isPlaceholder = false,
            lastAction = parallelAction,
            lastObservation = observation
        )

        assertEquals(expected, result)
        // 双重保险：最终回复中不应残留任何内部标签
        assertEquals(false, ObservationUtils.stripInternalLabels(result) != result)
    }

    @Test
    fun `子代理失败时不抢占 Planner 答案`() {
        val plannerAnswer = "抱歉，未能获取到天气数据，请稍后再试。"
        val observation = "[失败 子agent mcp_aaa] 天津天气查询失败\n[失败 子agent mcp_bbb] 长沙天气查询失败"

        val result = OrchestratorAgent.selectFinalAnswer(
            plannerAnswer = plannerAnswer,
            isPlaceholder = false,
            lastAction = parallelAction,
            lastObservation = observation
        )

        assertEquals(plannerAnswer, result)
    }

    @Test
    fun `非子代理步骤维持原有逻辑使用非占位答案`() {
        val plannerAnswer = "你好，很高兴见到你！"

        val result = OrchestratorAgent.selectFinalAnswer(
            plannerAnswer = plannerAnswer,
            isPlaceholder = false,
            lastAction = null,
            lastObservation = null
        )

        assertEquals(plannerAnswer, result)
    }

    @Test
    fun `占位答案仍回退到 observation`() {
        val plannerAnswer = "根据查询到的天气信息回答用户"
        val observation = "[成功 子agent mcp_aaa] 天津明天晴，12~22℃"
        val expected = "天津明天晴，12~22℃"

        val result = OrchestratorAgent.selectFinalAnswer(
            plannerAnswer = plannerAnswer,
            isPlaceholder = true,
            lastAction = parallelAction,
            lastObservation = observation
        )

        assertEquals(expected, result)
    }
}
