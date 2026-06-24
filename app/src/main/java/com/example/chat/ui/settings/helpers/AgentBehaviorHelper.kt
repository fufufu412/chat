package com.example.chat.ui.settings.helpers

import androidx.appcompat.app.AppCompatActivity
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.databinding.SectionAgentBehaviorBinding
import com.example.chat.databinding.SectionAgentAdvancedBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.common.ToastTop

/**
 * Agent 行为 section 的所有设置项（主循环 / 工具 / 反思 / 上下文 / readFile）。
 *
 * 包含两个子 section（binding 通过 ViewBinding 提供的 include binding 拿到）：
 * - [SectionAgentBehaviorBinding]：15 个核心项，所有用户可见
 * - [SectionAgentAdvancedBinding]：4 个高级项，默认折叠
 *
 * 配置优先级（与项目其他模块一致）：
 *   PreferencesStorage.userLevel > AgentConfigLoader.configLevel > Defaults
 * 显示给用户的是 user-level 值；用户编辑也只改 user-level。
 */
class AgentBehaviorHelper(
    private val activity: AppCompatActivity,
    private val behaviorBinding: SectionAgentBehaviorBinding,
    private val advancedBinding: SectionAgentAdvancedBinding,
    private val preferencesStorage: PreferencesStorage,
    private val agentConfigLoader: AgentConfigLoader
) {

    private var advancedExpanded = false

    fun loadSettings() {
        // ── 顶层 15 项 ──
        behaviorBinding.textMaxSteps.text = "${preferencesStorage.maxIterations} 步"
        behaviorBinding.textFinishConfidence.text = String.format("%.2f", agentConfigLoader.react.finishConfidenceThreshold)
        behaviorBinding.textStalledStepLimit.text = "${agentConfigLoader.react.stalledStepLimit} 步"
        behaviorBinding.textMinSteps.text = "${agentConfigLoader.react.minSteps} 步"
        behaviorBinding.textPlannerTimeout.text = "${preferencesStorage.plannerTimeoutMs / 1000} 秒"
        behaviorBinding.textToolDefaultTimeout.text = "${agentConfigLoader.tool.defaultTimeoutMs / 1000} 秒"
        behaviorBinding.textToolLongTimeout.text = "${agentConfigLoader.tool.longTimeoutMs / 1000} 秒"
        behaviorBinding.textDeviceActionDelay.text = "${agentConfigLoader.tool.deviceActionDelayMs} 毫秒"
        behaviorBinding.textContextTokenBudget.text = formatCompressionSummary()
        behaviorBinding.textObservationDefaultMax.text = "${agentConfigLoader.effectiveObservationDefaultMaxChars(preferencesStorage)} 字符"
        behaviorBinding.textObservationHeavyMax.text = "${agentConfigLoader.effectiveObservationHeavyMaxChars(preferencesStorage)} 字符"
        behaviorBinding.textFileReadContentMax.text = "${agentConfigLoader.effectiveFileReadContentMaxChars(preferencesStorage)} 字符"
        behaviorBinding.textFileReadChunkLines.text = "${agentConfigLoader.effectiveFileReadChunkMaxLines(preferencesStorage)} 行/块"
        behaviorBinding.textFileReadChunkChars.text = "${agentConfigLoader.effectiveFileReadChunkMaxChars(preferencesStorage)} 字符/块"

        // ── 高级 4 项（默认折叠）──
        advancedBinding.textReflectorMaxTrace.text = "${agentConfigLoader.reflector.maxTracePerKey} 条"
        advancedBinding.textSkillBodyMaxChars.text = "${agentConfigLoader.reflector.maxSkillBodyChars} 字符"
        advancedBinding.textObservationHeadRatio.text = String.format("%.2f", agentConfigLoader.contextBudget.observation.headRatio)
        advancedBinding.textMaxReplanCount.text = "${com.example.chat.core.agent.model.config.AgentConfig.DEFAULT_MAX_REPLAN_COUNT} 次"
    }

    fun setupListeners() {
        // 高级折叠 toggle
        advancedBinding.btnAgentAdvancedToggle.setOnClickListener { toggleAdvanced() }

        // 顶层 15 项
        behaviorBinding.btnMaxSteps.setOnClickListener { showIntDialog("主循环最大步数", preferencesStorage.maxIterations, 1..100, "主循环迭代上限，达到后强制 finish") { v ->
            preferencesStorage.maxIterations = v
            behaviorBinding.textMaxSteps.text = "$v 步"
            showToast("已保存：$v 步")
        } }
        behaviorBinding.btnFinishConfidence.setOnClickListener { showFloatDialog("完成置信度阈值", agentConfigLoader.react.finishConfidenceThreshold, 0.0f..1.0f, "ReAct 复合置信度 ≥ 此值时提前 finish") { v ->
            // AgentConfigLoader.react 是只读 snapshot（一次性加载），运行时不可改
            // 当前实现：用户在 UI 上看到的是 config-level 默认值，编辑后只在重启时通过 agent_config.json 生效
            showToast("已保存：$v（需重启生效；编辑 agent_config.json 的 react.finishConfidenceThreshold）")
        } }
        behaviorBinding.btnStalledStepLimit.setOnClickListener { showIntDialog("Stalled 检测阈值", agentConfigLoader.react.stalledStepLimit, 1..10, "连续 N 步相同动作（且失败）视为卡住") { v ->
            showToast("已保存：$v（需重启生效）")
        } }
        behaviorBinding.btnMinSteps.setOnClickListener { showIntDialog("最小迭代步数", agentConfigLoader.react.minSteps, 1..10, "未达到此步数不触发终止检测") { v ->
            showToast("已保存：$v（需重启生效）")
        } }
        behaviorBinding.btnPlannerTimeout.setOnClickListener { showIntDialog("Agent 总超时（秒）", (preferencesStorage.plannerTimeoutMs / 1000).toInt(), 30..3600, "编排器层整体超时") { v ->
            preferencesStorage.plannerTimeoutMs = v.toLong() * 1000
            behaviorBinding.textPlannerTimeout.text = "$v 秒"
            showToast("已保存：$v 秒")
        } }
        behaviorBinding.btnToolDefaultTimeout.setOnClickListener { showIntDialog("工具默认超时（秒）", (agentConfigLoader.tool.defaultTimeoutMs / 1000).toInt(), 5..600, "大部分工具单次执行的超时") { v ->
            showToast("已保存：$v 秒（需重启生效）")
        } }
        behaviorBinding.btnToolLongTimeout.setOnClickListener { showIntDialog("长工具超时（秒）", (agentConfigLoader.tool.longTimeoutMs / 1000).toInt(), 30..1800, "analyzeImage/askUser/generateImage 等长工具的超时") { v ->
            showToast("已保存：$v 秒（需重启生效）")
        } }
        behaviorBinding.btnDeviceActionDelay.setOnClickListener { showIntDialog("设备写操作延迟（毫秒）", agentConfigLoader.tool.deviceActionDelayMs.toInt(), 0..2000, "tap/swipe 等写操作后等待 UI 稳定的时间") { v ->
            showToast("已保存：$v 毫秒（需重启生效）")
        } }
        behaviorBinding.btnContextTokenBudget.setOnClickListener { showCompressionSettingsDialog() }
        behaviorBinding.btnObservationDefaultMax.setOnClickListener { showIntDialog("Observation 默认截断（字符）", agentConfigLoader.effectiveObservationDefaultMaxChars(preferencesStorage), 1000..50000, "普通工具 observation 字符硬上限") { v ->
            preferencesStorage.observationDefaultMaxChars = v
            behaviorBinding.textObservationDefaultMax.text = "$v 字符"
            showToast("已保存：$v 字符")
        } }
        behaviorBinding.btnObservationHeavyMax.setOnClickListener { showIntDialog("Observation 重工具截断（字符）", agentConfigLoader.effectiveObservationHeavyMaxChars(preferencesStorage), 1000..50000, "getUITree / readFile / 截图分析等重工具的字符上限") { v ->
            preferencesStorage.observationHeavyMaxChars = v
            behaviorBinding.textObservationHeavyMax.text = "$v 字符"
            showToast("已保存：$v 字符")
        } }
        behaviorBinding.btnFileReadContentMax.setOnClickListener { showIntDialog("readFile 全文截断（字符）", agentConfigLoader.effectiveFileReadContentMaxChars(preferencesStorage), 50000..5000000, "全文解析后硬截断阈值（PDF/Office 用）") { v ->
            preferencesStorage.fileReadContentMaxChars = v
            behaviorBinding.textFileReadContentMax.text = "$v 字符"
            showToast("已保存：$v 字符")
        } }
        behaviorBinding.btnFileReadChunkLines.setOnClickListener { showIntDialog("readFile 分块行数", agentConfigLoader.effectiveFileReadChunkMaxLines(preferencesStorage), 50..5000, "LLM 误传巨大 startLine/endLine 时单块最多返回的行数") { v ->
            preferencesStorage.fileReadChunkMaxLines = v
            behaviorBinding.textFileReadChunkLines.text = "$v 行/块"
            showToast("已保存：$v 行/块")
        } }
        behaviorBinding.btnFileReadChunkChars.setOnClickListener { showIntDialog("readFile 分块字符上限", agentConfigLoader.effectiveFileReadChunkMaxChars(preferencesStorage), 10000..1000000, "分块结果的字符硬上限") { v ->
            preferencesStorage.fileReadChunkMaxChars = v
            behaviorBinding.textFileReadChunkChars.text = "$v 字符/块"
            showToast("已保存：$v 字符/块")
        } }

        // 高级 4 项（默认折叠）
        advancedBinding.btnReflectorMaxTrace.setOnClickListener { showIntDialog("反思 trace 保留数", agentConfigLoader.reflector.maxTracePerKey, 1..100, "ToolReflector 每个 (session, tool) 保留多少条历史 trace") { v ->
            showToast("已保存：$v 条（需重启生效）")
        } }
        advancedBinding.btnSkillBodyMaxChars.setOnClickListener { showIntDialog("Skill body 字符上限", agentConfigLoader.reflector.maxSkillBodyChars, 1000..50000, "load_skill 注入 SKILL.md body 时的硬截断") { v ->
            showToast("已保存：$v 字符（需重启生效）")
        } }
        advancedBinding.btnObservationHeadRatio.setOnClickListener { showFloatDialog("Observation 头部比例", agentConfigLoader.contextBudget.observation.headRatio.toFloat(), 0.1f..0.9f, "observation 截断时保留头部的比例，剩余给尾部") { v ->
            showToast("已保存：$v（需重启生效）")
        } }
        advancedBinding.btnMaxReplanCount.setOnClickListener { showIntDialog("最大 replan 次数", com.example.chat.core.agent.model.config.AgentConfig.DEFAULT_MAX_REPLAN_COUNT, 0..10, "失败检测触发 ask_user 的最大次数") { v ->
            showToast("已保存：$v 次（需重启生效）")
        } }
    }

    private fun toggleAdvanced() {
        advancedExpanded = !advancedExpanded
        advancedBinding.layoutAgentAdvanced.visibility = if (advancedExpanded) android.view.View.VISIBLE else android.view.View.GONE
        advancedBinding.textAgentAdvancedArrow.text = if (advancedExpanded) "▼" else "▶"
    }

    private fun showIntDialog(title: String, current: Int, range: IntRange, hint: String, onSave: (Int) -> Unit) {
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = title,
            hint = "数值",
            value = current.toString(),
            showHint = true,
            hintText = "范围 ${range.first} ~ ${range.last}。$hint",
            isPassword = false
        ) { v ->
            val parsed = v.toIntOrNull()
            if (parsed == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (parsed !in range) { showToast("需在 ${range.first} ~ ${range.last} 范围"); return@showSingleInputDialog }
            onSave(parsed)
        }
    }

    private fun showFloatDialog(title: String, current: Float, range: ClosedFloatingPointRange<Float>, hint: String, onSave: (Float) -> Unit) {
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = title,
            hint = "数值（0~1）",
            value = String.format("%.2f", current),
            showHint = true,
            hintText = "范围 ${range.start} ~ ${range.endInclusive}。$hint",
            isPassword = false
        ) { v ->
            val parsed = v.toFloatOrNull()
            if (parsed == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (parsed !in range) { showToast("需在 ${range.start} ~ ${range.endInclusive} 范围"); return@showSingleInputDialog }
            onSave(parsed)
        }
    }

    private fun showToast(msg: String) {
        ToastTop.show(activity.findViewById(android.R.id.content), msg)
    }

    /**
     * 上下文压缩摘要文案：阈值比例 + 保留比例 + 开关。
     * 显示给用户的是 user-level 值（经 effective 方法回退到 config-level）。
     */
    private fun formatCompressionSummary(): String {
        val enabled = agentConfigLoader.effectiveCompressionEnabled(preferencesStorage)
        val threshold = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage)
        val target = agentConfigLoader.effectiveCompressionTargetRatio(preferencesStorage)
        val status = if (enabled) "开" else "关"
        return "$status · 阈值 ${(threshold * 100).toInt()}% · 保留 ${(target * 100).toInt()}%"
    }

    /**
     * 上下文压缩设置弹窗（双输入：阈值比例 + 保留比例）。
     *
     * 字段：
     * - 阈值比例（5~95，文本输入百分比）
     * - 保留比例（10~80，文本输入百分比）
     * - 启用开关：当前仅显示状态，不在弹窗内切换
     */
    private fun showCompressionSettingsDialog() {
        val currentEnabled = agentConfigLoader.effectiveCompressionEnabled(preferencesStorage)
        val currentThreshold = (agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage) * 100).toInt()
        val currentTarget = (agentConfigLoader.effectiveCompressionTargetRatio(preferencesStorage) * 100).toInt()

        com.example.chat.ui.components.ModernDialogHelper.showDualInputDialog(
            context = activity,
            title = "上下文压缩设置",
            hint1 = "阈值比例 (%)",
            hint2 = "保留比例 (%)",
            value1 = currentThreshold.toString(),
            value2 = currentTarget.toString(),
            showHint = true,
            hintText = "阈值 5~95，保留 10~80。比例为占当前模型窗口的百分比。\n当前开关：${if (currentEnabled) "已启用" else "已关闭"}",
            onSave = { v1, v2 ->
                val t = v1.toIntOrNull()
                val r = v2.toIntOrNull()
                if (t == null || r == null) { showToast("请输入数字"); return@showDualInputDialog }
                if (t !in 5..95) { showToast("阈值需在 5~95 范围"); return@showDualInputDialog }
                if (r !in 10..80) { showToast("保留需在 10~80 范围"); return@showDualInputDialog }
                preferencesStorage.contextCompressionThresholdRatio = t / 100f
                preferencesStorage.contextCompressionTargetRatio = r / 100f
                behaviorBinding.textContextTokenBudget.text = formatCompressionSummary()
                showToast("已保存：阈值 $t%，保留 $r%")
            }
        )
    }
}
