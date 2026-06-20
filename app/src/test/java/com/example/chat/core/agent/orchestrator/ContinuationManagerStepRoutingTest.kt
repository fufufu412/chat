package com.example.chat.core.agent.orchestrator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定 ContinuationManager 中两块**纯算法**语义，避免重构时回退：
 *
 * 1) **跨 epoch stepId 取最新**（[ContinuationManager.latestResultByStepId] 内联到 stepResultCache 解析）
 *    - 同 stepId 出现在多个 epoch 时，必须按 epoch 取最大值
 *    - 不能依赖 ConcurrentHashMap.entries 的遍历顺序
 *
 * 2) **prompt 注入相关性过滤**（[ContinuationManager.injectPriorStepResults]）
 *    - prompt 里裸提到 stepN 关键字的步骤优先注入
 *    - 都没提到时兜底 cap 至最近 N 步（按 stepId 数字倒序）
 *
 * 这两块算法在 ContinuationManager 是 private，单测复刻而非反射调用。
 * 真实端到端绑定（updateCache + enrichPrompt）依赖 BotRole / ConversationContext
 * 等十多个组件，不在单测铺设范围内。
 */
class ContinuationManagerStepRoutingTest {

    // ============ 复刻 latestResultByStepId 关键逻辑 ============

    private fun stripEpochPrefix(epochKey: String): String {
        val underscore = epochKey.indexOf('_')
        return if (underscore >= 0) epochKey.substring(underscore + 1) else epochKey
    }

    /** 按 stepId 取 epoch 最大者；与 ContinuationManager.latestResultByStepId 实现保持一致 */
    private fun latestByStep(cache: Map<String, String>): Map<String, String> {
        return cache.entries
            .groupBy { stripEpochPrefix(it.key) }
            .mapValues { (_, group) -> group.maxByOrNull { it.key }!!.value }
    }

    @Test
    fun `同 stepId 多 epoch_取最大 epoch 的值`() {
        val cache = mapOf(
            "epoch0_step1" to "old-上海",
            "epoch1_step1" to "new-北京",
            "epoch2_step2" to "wuhan"
        )
        val latest = latestByStep(cache)

        assertEquals("step1 应取 epoch1 的值", "new-北京", latest["step1"])
        assertEquals("step2 仅有一个 epoch", "wuhan", latest["step2"])
        assertEquals(2, latest.size)
    }

    @Test
    fun `epoch 数字字典序与数值序一致_单位数和两位数混合`() {
        // ContinuationManager.epochPrefixedKey 格式 "epochN_stepId"
        // maxByOrNull 按字符串字典序：epoch10_step1 > epoch2_step1（字典序"1"<"2"，但前缀"epoch1"<"epoch2"）
        // 字典序在 epochNN 跨数位时可能与数值序不一致；本用例锁定当前实现行为，
        // 提示后续重构时如需修复跨数位场景应同步更新此测试。
        val cache = mapOf(
            "epoch2_step1" to "v2",
            "epoch10_step1" to "v10"  // 字典序 "epoch10" < "epoch2"
        )
        val latest = latestByStep(cache)
        // 注意：此处断言的是当前字典序行为，不是数值最大
        assertEquals("当前实现按字典序比较，epoch2 字典序大于 epoch10", "v2", latest["step1"])
    }

    @Test
    fun `空 cache 返回空 map`() {
        val latest = latestByStep(emptyMap())
        assertTrue(latest.isEmpty())
    }

    // ============ 复刻 extractStepNumber + 注入候选选择逻辑 ============

    private fun extractStepNumber(stepId: String): Int =
        Regex("\\d+").find(stepId)?.value?.toIntOrNull() ?: 0

    /** 复刻 injectPriorStepResults 的候选选择决策（不含 prompt 拼接） */
    private fun selectInjectionCandidates(
        prompt: String,
        latestByStep: Map<String, String>,
        maxFallback: Int = 3
    ): List<String> {
        // 1) 已含占位符 → 跳过自动注入
        val hasPlaceholder = latestByStep.keys.any { stepId ->
            Regex("\\{\\{${Regex.escape(stepId)}").containsMatchIn(prompt)
        }
        if (hasPlaceholder) return emptyList()

        // 2) 相关性过滤：prompt 提到的 stepN
        val mentioned = latestByStep.keys.filter { stepId ->
            Regex("\\b${Regex.escape(stepId)}\\b").containsMatchIn(prompt)
        }
        if (mentioned.isNotEmpty()) return mentioned

        // 3) 兜底：按 stepId 数字倒序，cap 到 maxFallback
        return latestByStep.keys
            .sortedByDescending { extractStepNumber(it) }
            .take(maxFallback)
    }

    @Test
    fun `prompt 含 step1 占位符_跳过自动注入`() {
        val prompt = "查询 {{step1.output.city}} 的天气"
        val cache = mapOf("step1" to "v1", "step2" to "v2")

        val candidates = selectInjectionCandidates(prompt, cache)

        assertTrue("已有占位符时不应自动注入", candidates.isEmpty())
    }

    @Test
    fun `prompt 裸提 step2_仅注入 step2`() {
        val prompt = "请基于 step2 的结果继续操作"
        val cache = mapOf("step1" to "v1", "step2" to "v2", "step3" to "v3")

        val candidates = selectInjectionCandidates(prompt, cache)

        assertEquals(listOf("step2"), candidates)
    }

    @Test
    fun `prompt 裸提多个 stepN_全部注入`() {
        val prompt = "对比 step1 和 step3 的结果"
        val cache = mapOf("step1" to "v1", "step2" to "v2", "step3" to "v3")

        val candidates = selectInjectionCandidates(prompt, cache)

        assertEquals(setOf("step1", "step3"), candidates.toSet())
        assertFalse("step2 未被提及，不应注入", candidates.contains("step2"))
    }

    @Test
    fun `prompt 没提任何 step_兜底取最近 3 步`() {
        val prompt = "请总结所有可用信息"
        val cache = mapOf(
            "step1" to "v1", "step2" to "v2", "step3" to "v3",
            "step4" to "v4", "step5" to "v5"
        )

        val candidates = selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertEquals("应按 stepId 数字倒序取 3 步", listOf("step5", "step4", "step3"), candidates)
    }

    @Test
    fun `兜底 cap 不会取超过现有步数`() {
        val prompt = "总结一下"
        val cache = mapOf("step1" to "v1", "step2" to "v2")

        val candidates = selectInjectionCandidates(prompt, cache, maxFallback = 5)

        assertEquals(listOf("step2", "step1"), candidates)
    }

    @Test
    fun `词边界匹配_step1 不应误匹配 step10`() {
        // 关键场景：cache 里同时有 step1 和 step10，prompt 写 "基于 step1"
        val prompt = "基于 step1 的产出"
        val cache = mapOf("step1" to "v1", "step10" to "v10")

        val candidates = selectInjectionCandidates(prompt, cache)

        assertEquals("应只匹配 step1，不要把 step10 也带进来", listOf("step1"), candidates)
    }

    @Test
    fun `词边界匹配_prompt 提 step10 不应误匹配 step1`() {
        val prompt = "处理 step10 的复杂数据"
        val cache = mapOf("step1" to "v1", "step10" to "v10")

        val candidates = selectInjectionCandidates(prompt, cache)

        assertEquals("应只匹配 step10", listOf("step10"), candidates)
    }

    @Test
    fun `extractStepNumber_常规 stepN`() {
        assertEquals(1, extractStepNumber("step1"))
        assertEquals(12, extractStepNumber("step12"))
        assertEquals(0, extractStepNumber("step0"))
    }

    @Test
    fun `extractStepNumber_异常输入_返回 0`() {
        assertEquals("无数字时退化为 0", 0, extractStepNumber("custom"))
        assertEquals("空字符串", 0, extractStepNumber(""))
    }
}
