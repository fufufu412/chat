package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.subagent.SubAgentResult

/**
 * ContinuationManager 的纯算法 helper，与可变状态解耦后单测可直接调用，
 * 避免「测试侧复刻一份算法」造成实现/测试漂移。
 *
 * 仅放置纯函数；任何依赖 [ContinuationManager] 实例字段（如 stepResultCache、
 * executionEpoch）的逻辑应留在 ContinuationManager 内，由 ContinuationManager
 * 把数据传进来。
 *
 * 可见性 [internal]：不对外暴露，仅本模块内（含同模块单测）可调。
 */
internal object ContinuationRouting {

    /** epoch 前缀 key 格式：epoch{N}_{stepId}；正则只取头部数字 */
    private val EPOCH_NUMBER_REGEX = Regex("^epoch(\\d+)_")

    // ============ epoch / stepId 工具 ============

    /** 生成带 epoch 前缀的 key */
    fun epochPrefixedKey(epoch: Int, stepId: String): String = "epoch${epoch}_$stepId"

    /** 从 epoch 前缀 key 中提取原始 stepId（无前缀时原样返回） */
    fun stripEpochPrefix(epochKey: String): String {
        val underscore = epochKey.indexOf('_')
        return if (underscore >= 0) epochKey.substring(underscore + 1) else epochKey
    }

    /**
     * 从 "epochN_xxx" 形式的 key 中提取 epoch 数值；非该格式返回 0。
     *
     * 用于 [latestByStep] 的数字序比较，避免字典序在跨数位时取错值
     * （字典序 "epoch10" < "epoch2" 但数值序 10 > 2）。
     */
    fun extractEpochNumber(epochKey: String): Int =
        EPOCH_NUMBER_REGEX.find(epochKey)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** 从 stepId（如 "step12"）提取数字用于排序；非数字时返回 0 */
    fun extractStepNumber(stepId: String): Int =
        Regex("\\d+").find(stepId)?.value?.toIntOrNull() ?: 0

    // ============ 路由决策 ============

    /**
     * 按 stepId 分组，对每组按 epoch **数值**取最大者。
     *
     * 修正字典序隐患：以前用 maxByOrNull { it.key } 比较字符串，
     * "epoch10_step1" 字典序小于 "epoch2_step1"，跨数位 replan 后取错值。
     */
    fun <V> latestByStep(cache: Map<String, V>): Map<String, V> {
        if (cache.isEmpty()) return emptyMap()
        return cache.entries
            .groupBy { stripEpochPrefix(it.key) }
            .mapValues { (_, group) ->
                group.maxByOrNull { extractEpochNumber(it.key) }!!.value
            }
    }

    /**
     * 选出需要自动注入到 prompt 的步骤候选列表。
     *
     * 决策顺序：
     * 1) prompt 已含 {{stepN...}} 占位符 → 跳过自动注入（返回空）
     * 2) prompt 文本里裸提到 stepN → 仅注入这些（相关性过滤，词边界匹配）
     * 3) 都没提及 → 兜底注入最近 [maxFallback] 步（按 stepId 数字倒序）
     *
     * 函数纯：仅依赖入参。
     */
    fun selectInjectionCandidates(
        prompt: String,
        latestByStep: Map<String, SubAgentResult>,
        maxFallback: Int
    ): List<String> {
        if (latestByStep.isEmpty()) return emptyList()

        val hasPlaceholder = latestByStep.keys.any { stepId ->
            Regex("\\{\\{${Regex.escape(stepId)}").containsMatchIn(prompt)
        }
        if (hasPlaceholder) return emptyList()

        val mentioned = latestByStep.keys.filter { stepId ->
            Regex("\\b${Regex.escape(stepId)}\\b").containsMatchIn(prompt)
        }
        if (mentioned.isNotEmpty()) return mentioned

        return latestByStep.keys
            .sortedByDescending { extractStepNumber(it) }
            .take(maxFallback)
    }
}
