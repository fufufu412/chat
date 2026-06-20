package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.subagent.SubAgentResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直接调用 [ContinuationRouting] 内的纯函数，避免「测试侧复刻一份算法」造成的
 * 实现/测试漂移问题。
 *
 * [ContinuationRouting] 是 internal object，仅本模块可见，单测在同模块内可直接 import。
 *
 * 覆盖三块：
 * 1) epoch / stepId 工具：epochPrefixedKey、stripEpochPrefix、extractEpochNumber、extractStepNumber
 * 2) latestByStep：跨 epoch 同 stepId 取数值最大者（**修了字典序 bug**：epoch10 > epoch2）
 * 3) selectInjectionCandidates：占位符 skip / 词边界相关性过滤 / 兜底 cap
 */
class ContinuationManagerStepRoutingTest {

    /** 制造一个最小可用的 SubAgentResult，仅区分 summary 用作断言锚点 */
    private fun result(tag: String): SubAgentResult =
        SubAgentResult(summary = tag)

    // ============ epoch / stepId 工具 ============

    @Test
    fun `epochPrefixedKey 格式固定为 epochN_stepId`() {
        assertEquals("epoch0_step1", ContinuationRouting.epochPrefixedKey(0, "step1"))
        assertEquals("epoch10_step3", ContinuationRouting.epochPrefixedKey(10, "step3"))
    }

    @Test
    fun `stripEpochPrefix 去掉 epoch 前缀`() {
        assertEquals("step1", ContinuationRouting.stripEpochPrefix("epoch0_step1"))
        assertEquals("step12", ContinuationRouting.stripEpochPrefix("epoch10_step12"))
    }

    @Test
    fun `stripEpochPrefix 无前缀时原样返回`() {
        assertEquals("custom", ContinuationRouting.stripEpochPrefix("custom"))
    }

    @Test
    fun `extractEpochNumber 解析 epochN 头部数字`() {
        assertEquals(0, ContinuationRouting.extractEpochNumber("epoch0_step1"))
        assertEquals(2, ContinuationRouting.extractEpochNumber("epoch2_step1"))
        assertEquals(10, ContinuationRouting.extractEpochNumber("epoch10_step1"))
        assertEquals(123, ContinuationRouting.extractEpochNumber("epoch123_anything"))
    }

    @Test
    fun `extractEpochNumber 非 epoch 格式返回 0`() {
        assertEquals(0, ContinuationRouting.extractEpochNumber("custom"))
        assertEquals(0, ContinuationRouting.extractEpochNumber(""))
        assertEquals("数字不在头部应不识别", 0, ContinuationRouting.extractEpochNumber("step10_x"))
    }

    @Test
    fun `extractStepNumber 常规 stepN`() {
        assertEquals(1, ContinuationRouting.extractStepNumber("step1"))
        assertEquals(12, ContinuationRouting.extractStepNumber("step12"))
        assertEquals(0, ContinuationRouting.extractStepNumber("step0"))
    }

    @Test
    fun `extractStepNumber 异常输入返回 0`() {
        assertEquals(0, ContinuationRouting.extractStepNumber("custom"))
        assertEquals(0, ContinuationRouting.extractStepNumber(""))
    }

    // ============ latestByStep（C1 字典序 bug 修复） ============

    @Test
    fun `latestByStep 同 stepId 多 epoch_取最大 epoch 的值`() {
        val cache = mapOf(
            "epoch0_step1" to result("old-上海"),
            "epoch1_step1" to result("new-北京"),
            "epoch2_step2" to result("wuhan")
        )
        val latest = ContinuationRouting.latestByStep(cache)

        assertEquals("step1 应取 epoch1 的值", "new-北京", latest["step1"]?.summary)
        assertEquals("step2 仅有一个 epoch", "wuhan", latest["step2"]?.summary)
        assertEquals(2, latest.size)
    }

    @Test
    fun `latestByStep 跨数位 epoch_按数值序而非字典序`() {
        // 之前用 maxByOrNull { it.key } 比较字符串，"epoch10" < "epoch2"（字典序）会取错。
        // 修复后 extractEpochNumber 取数字，10 > 2 才是正确结果。
        val cache = mapOf(
            "epoch2_step1" to result("v2"),
            "epoch10_step1" to result("v10")
        )
        val latest = ContinuationRouting.latestByStep(cache)

        assertEquals("跨数位时应按数值序取最新 epoch10", "v10", latest["step1"]?.summary)
    }

    @Test
    fun `latestByStep 三位数 epoch 也能正确比较`() {
        val cache = mapOf(
            "epoch9_step1" to result("v9"),
            "epoch99_step1" to result("v99"),
            "epoch100_step1" to result("v100")
        )
        val latest = ContinuationRouting.latestByStep(cache)

        assertEquals("v100", latest["step1"]?.summary)
    }

    @Test
    fun `latestByStep 空 cache 返回空 map`() {
        assertTrue(ContinuationRouting.latestByStep(emptyMap<String, SubAgentResult>()).isEmpty())
    }

    @Test
    fun `latestByStep 多 stepId 互不干扰`() {
        val cache = mapOf(
            "epoch0_step1" to result("s1-old"),
            "epoch1_step1" to result("s1-new"),
            "epoch0_step2" to result("s2-only"),
            "epoch5_step3" to result("s3-old"),
            "epoch10_step3" to result("s3-new")
        )
        val latest = ContinuationRouting.latestByStep(cache)

        assertEquals(3, latest.size)
        assertEquals("s1-new", latest["step1"]?.summary)
        assertEquals("s2-only", latest["step2"]?.summary)
        assertEquals("s3-new", latest["step3"]?.summary)
    }

    // ============ selectInjectionCandidates ============

    @Test
    fun `select 含 step1 占位符_跳过自动注入`() {
        val prompt = "查询 {{step1.output.city}} 的天气"
        val cache = mapOf("step1" to result("v1"), "step2" to result("v2"))

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertTrue("已有占位符时不应自动注入", candidates.isEmpty())
    }

    @Test
    fun `select 裸提 step2_仅注入 step2`() {
        val prompt = "请基于 step2 的结果继续操作"
        val cache = mapOf("step1" to result("v1"), "step2" to result("v2"), "step3" to result("v3"))

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertEquals(listOf("step2"), candidates)
    }

    @Test
    fun `select 裸提多个 stepN_全部注入`() {
        val prompt = "对比 step1 和 step3 的结果"
        val cache = mapOf("step1" to result("v1"), "step2" to result("v2"), "step3" to result("v3"))

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertEquals(setOf("step1", "step3"), candidates.toSet())
        assertFalse("step2 未被提及，不应注入", candidates.contains("step2"))
    }

    @Test
    fun `select 没提任何 step_兜底取最近 3 步`() {
        val prompt = "请总结所有可用信息"
        val cache = mapOf(
            "step1" to result("v1"), "step2" to result("v2"), "step3" to result("v3"),
            "step4" to result("v4"), "step5" to result("v5")
        )

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertEquals("应按 stepId 数字倒序取 3 步", listOf("step5", "step4", "step3"), candidates)
    }

    @Test
    fun `select 兜底 cap 不会取超过现有步数`() {
        val prompt = "总结一下"
        val cache = mapOf("step1" to result("v1"), "step2" to result("v2"))

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 5)

        assertEquals(listOf("step2", "step1"), candidates)
    }

    @Test
    fun `select 词边界匹配_step1 不应误匹配 step10`() {
        val prompt = "基于 step1 的产出"
        val cache = mapOf("step1" to result("v1"), "step10" to result("v10"))

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertEquals("应只匹配 step1，不要把 step10 也带进来", listOf("step1"), candidates)
    }

    @Test
    fun `select 词边界匹配_prompt 提 step10 不应误匹配 step1`() {
        val prompt = "处理 step10 的复杂数据"
        val cache = mapOf("step1" to result("v1"), "step10" to result("v10"))

        val candidates = ContinuationRouting.selectInjectionCandidates(prompt, cache, maxFallback = 3)

        assertEquals("应只匹配 step10", listOf("step10"), candidates)
    }

    @Test
    fun `select 空 cache 返回空候选`() {
        val candidates = ContinuationRouting.selectInjectionCandidates(
            prompt = "anything", latestByStep = emptyMap(), maxFallback = 3
        )
        assertTrue(candidates.isEmpty())
    }
}
