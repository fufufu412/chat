package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.action.PlannedStep

/**
 * 编排层步骤 DAG 调度器
 *
 * 用 Kahn 拓扑排序将 PlannedStep 按 dependsOn 分层，
 * 同层步骤可并行执行，层间设屏障同步。
 */
object StepDAGScheduler {

    private const val TAG = "StepDAGScheduler"

    /**
     * 将步骤列表按依赖关系分成拓扑层。
     *
     * - 同层步骤互不依赖，可安全并行执行
     * - 层间保持顺序（前一层全部完成后才执行下一层）
     * - Finish/AskUser 终止步骤强制放入最后一层单独执行
     * - 若所有步骤的 dependsOn 都为空，退化为每层一个步骤（保持串行兼容）
     *
     * @return 分层后的步骤列表，外层为层，内层为同层步骤
     */
    fun schedule(steps: List<PlannedStep>): List<List<PlannedStep>> {
        if (steps.isEmpty()) return emptyList()

        val terminalSteps = steps.filter { it.isTerminal() }
        val executableSteps = steps.filter { !it.isTerminal() }

        if (executableSteps.isEmpty()) {
            return terminalSteps.map { listOf(it) }
        }

        val hasDependencies = executableSteps.any { it.dependsOn.isNotEmpty() }
        if (!hasDependencies) {
            val tiers = executableSteps.map { listOf(it) }.toMutableList()
            if (terminalSteps.isNotEmpty()) {
                tiers.add(terminalSteps)
            }
            return tiers
        }

        val tiers = kahnLayeredSort(executableSteps)

        if (terminalSteps.isNotEmpty()) {
            tiers.add(terminalSteps)
        }

        Log.d(TAG, "分层结果: ${tiers.size} 层, " +
            tiers.mapIndexed { i, tier -> "层$i=[${tier.map { it.stepIndex }}]" }.joinToString(", "))
        return tiers
    }

    private fun kahnLayeredSort(steps: List<PlannedStep>): MutableList<List<PlannedStep>> {
        val indexToStep = steps.associateBy { it.stepIndex }
        val validIndices = indexToStep.keys

        val inDegree = mutableMapOf<Int, Int>()
        val dependents = mutableMapOf<Int, MutableList<Int>>()
        for (step in steps) {
            inDegree[step.stepIndex] = 0
            dependents[step.stepIndex] = mutableListOf()
        }
        for (step in steps) {
            for (dep in step.dependsOn) {
                if (dep in validIndices) {
                    inDegree[step.stepIndex] = (inDegree[step.stepIndex] ?: 0) + 1
                    dependents[dep]?.add(step.stepIndex)
                }
            }
        }

        val tiers = mutableListOf<List<PlannedStep>>()
        val processed = mutableSetOf<Int>()

        while (processed.size < steps.size) {
            val zeroInDegree = steps
                .filter { it.stepIndex !in processed && (inDegree[it.stepIndex] ?: 0) == 0 }
                .sortedBy { it.stepIndex }

            if (zeroInDegree.isEmpty()) {
                val remaining = steps.filter { it.stepIndex !in processed }
                val broken = breakCycleEdge(remaining, processed, inDegree, dependents)
                if (!broken) {
                    Log.w(TAG, "无法打破环，剩余步骤放入同一层: ${remaining.map { it.stepIndex }}")
                    tiers.add(remaining)
                    break
                }
                continue
            }

            tiers.add(zeroInDegree)
            for (step in zeroInDegree) {
                processed.add(step.stepIndex)
                for (dep in dependents[step.stepIndex] ?: emptyList()) {
                    inDegree[dep] = (inDegree[dep] ?: 1) - 1
                }
            }
        }

        return tiers
    }

    /**
     * 打破一条环边：在剩余节点中找入度最高的节点，移除它的一条环内依赖。
     */
    private fun breakCycleEdge(
        remaining: List<PlannedStep>,
        processed: Set<Int>,
        inDegree: MutableMap<Int, Int>,
        dependents: MutableMap<Int, MutableList<Int>>
    ): Boolean {
        val remainingIndices = remaining.map { it.stepIndex }.toSet()

        val target = remaining.maxByOrNull { step ->
            step.dependsOn.count { it in remainingIndices }
        } ?: return false

        val cycleEdge = target.dependsOn.firstOrNull { it in remainingIndices } ?: return false

        Log.w(TAG, "打破环边: step${target.stepIndex} 不再依赖 step$cycleEdge")
        inDegree[target.stepIndex] = (inDegree[target.stepIndex] ?: 1) - 1
        dependents[cycleEdge]?.remove(target.stepIndex)

        return true
    }
}
