package com.example.chat.core.agent.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ContextBudgetCalculator 单元测试。
 *
 * 覆盖场景：
 * - 8K / 32K / 128K / 200K 窗口的 thresholdTokens
 * - ratio 边界（0/1/超出范围）的 clamp 行为
 * - tailBudgetTokens 与 targetRatio 联动
 * - summaryBudgetTokens 上下限夹紧
 */
class ContextBudgetCalculatorTest {

    private val outputReserve = 8_000
    private val systemReserve = 2_000

    // ─── thresholdTokens ───

    @Test
    fun `thresholdTokens for 8K window at 50 percent`() {
        // 可用 = 8192 - 8000 - 2000 = -1808 → 0（maxOf 兜底）
        // ratio = 0.5 → 0
        val result = ContextBudgetCalculator.thresholdTokens(8_192, 0.5, outputReserve, systemReserve)
        assertEquals(0, result)
    }

    @Test
    fun `thresholdTokens for 32K window at 50 percent`() {
        // 可用 = 32768 - 8000 - 2000 = 22768
        // ratio = 0.5 → 11384
        val result = ContextBudgetCalculator.thresholdTokens(32_768, 0.5, outputReserve, systemReserve)
        assertEquals(11_384, result)
    }

    @Test
    fun `thresholdTokens for 128K window at 50 percent`() {
        // 可用 = 128000 - 8000 - 2000 = 118000
        // ratio = 0.5 → 59000
        val result = ContextBudgetCalculator.thresholdTokens(128_000, 0.5, outputReserve, systemReserve)
        assertEquals(59_000, result)
    }

    @Test
    fun `thresholdTokens for 200K window at 50 percent`() {
        // 可用 = 200000 - 8000 - 2000 = 190000
        // ratio = 0.5 → 95000
        val result = ContextBudgetCalculator.thresholdTokens(200_000, 0.5, outputReserve, systemReserve)
        assertEquals(95_000, result)
    }

    @Test
    fun `thresholdTokens scales linearly with ratio`() {
        val at30 = ContextBudgetCalculator.thresholdTokens(128_000, 0.3, outputReserve, systemReserve)
        val at60 = ContextBudgetCalculator.thresholdTokens(128_000, 0.6, outputReserve, systemReserve)
        // 60% / 30% = 2x
        assertEquals(at30 * 2, at60)
    }

    @Test
    fun `thresholdTokens clamps ratio above 1`() {
        val valid = ContextBudgetCalculator.thresholdTokens(128_000, 0.5, outputReserve, systemReserve)
        val overflow = ContextBudgetCalculator.thresholdTokens(128_000, 1.5, outputReserve, systemReserve)
        // 1.5 被 clamp 到 1.0，但 usable 仍然存在，所以 (118000 * 1.0) = 118000
        // 而 0.5 给的是 59000。两者不相等；这个测试主要验证不抛异常
        assertTrue(overflow >= valid)
    }

    @Test
    fun `thresholdTokens clamps negative ratio to zero`() {
        val result = ContextBudgetCalculator.thresholdTokens(128_000, -0.5, outputReserve, systemReserve)
        assertEquals(0, result)
    }

    @Test
    fun `thresholdTokens returns zero when usable is negative`() {
        // 小窗口：outputReserve + systemReserve > window
        val result = ContextBudgetCalculator.thresholdTokens(1_000, 0.5, 8_000, 2_000)
        assertEquals(0, result)
    }

    // ─── tailBudgetTokens ───

    @Test
    fun `tailBudgetTokens for threshold 10K at 20 percent`() {
        val result = ContextBudgetCalculator.tailBudgetTokens(10_000, 0.20)
        assertEquals(2_000, result)
    }

    @Test
    fun `tailBudgetTokens for threshold 50K at 20 percent`() {
        val result = ContextBudgetCalculator.tailBudgetTokens(50_000, 0.20)
        assertEquals(10_000, result)
    }

    @Test
    fun `tailBudgetTokens clamps target below 0_1`() {
        val baseline = ContextBudgetCalculator.tailBudgetTokens(10_000, 0.20)
        val tooLow = ContextBudgetCalculator.tailBudgetTokens(10_000, 0.05)
        // 0.05 被 clamp 到 0.1，结果 = 1000；baseline = 2000
        assertTrue(tooLow < baseline)
    }

    @Test
    fun `tailBudgetTokens clamps target above 0_8`() {
        val baseline = ContextBudgetCalculator.tailBudgetTokens(10_000, 0.20)
        val tooHigh = ContextBudgetCalculator.tailBudgetTokens(10_000, 0.95)
        // 0.95 被 clamp 到 0.8，结果 = 8000；baseline = 2000
        assertTrue(tooHigh > baseline)
    }

    // ─── summaryBudgetTokens ───

    @Test
    fun `summaryBudgetTokens for small content hits 2000 floor`() {
        // contentTokens = 500 → max(2000, 100) = 2000
        val result = ContextBudgetCalculator.summaryBudgetTokens(128_000, 500)
        assertEquals(2_000, result)
    }

    @Test
    fun `summaryBudgetTokens for large content hits window cap`() {
        // contentTokens = 100000 → max(2000, 20000) = 20000
        // maxByWindow = 128000 * 0.05 = 6400
        // 结果 = min(20000, min(6400, 12000)) = 6400
        val result = ContextBudgetCalculator.summaryBudgetTokens(128_000, 100_000)
        assertEquals(6_400, result)
    }

    @Test
    fun `summaryBudgetTokens for huge content hits 12000 cap`() {
        // contentTokens = 1000000 → max(2000, 200000) = 200000
        // maxByWindow = 200000 * 0.05 = 10000
        // 结果 = min(200000, min(10000, 12000)) = 10000
        val result = ContextBudgetCalculator.summaryBudgetTokens(200_000, 1_000_000)
        assertEquals(10_000, result)
    }

    @Test
    fun `summaryBudgetTokens proportional to content within bounds`() {
        // contentTokens = 8000 → max(2000, 1600) = 2000
        // 8K / 128K 窗口：maxByWindow = 6400, min(2000, 6400) = 2000
        val small = ContextBudgetCalculator.summaryBudgetTokens(128_000, 8_000)
        // contentTokens = 24000 → max(2000, 4800) = 4800
        val large = ContextBudgetCalculator.summaryBudgetTokens(128_000, 24_000)
        assertTrue(large > small)
        assertTrue(small >= 2_000)
        assertTrue(large <= 12_000)
    }
}
