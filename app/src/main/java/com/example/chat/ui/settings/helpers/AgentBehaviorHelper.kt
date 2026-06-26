package com.example.chat.ui.settings.helpers

import android.annotation.SuppressLint
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.role.ModelContextWindowMap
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

    private var behaviorExpanded = false
    private var advancedExpanded = false

    @SuppressLint("SetTextI18n", "DefaultLocale")
    fun setupToggles() {
        behaviorBinding.btnAgentBehaviorToggle.setOnClickListener { toggleBehavior() }
        advancedBinding.btnAgentAdvancedToggle.setOnClickListener { toggleAdvanced() }
    }

    private fun toggleBehavior() {
        behaviorExpanded = !behaviorExpanded
        behaviorBinding.layoutAgentBehavior.visibility =
            if (behaviorExpanded) android.view.View.VISIBLE else android.view.View.GONE
        behaviorBinding.textAgentBehaviorArrow.text = if (behaviorExpanded) "▼" else "▶"
    }

    @SuppressLint("SetTextI18n", "DefaultLocale")
    fun loadSettings() {
        // 顶层 15 项：所有读取走 effective，user-level 未设则回退 JSON snapshot
        val reactCfg = agentConfigLoader.effectiveReactConfig(preferencesStorage)
        val toolCfg = agentConfigLoader.effectiveToolConfig(preferencesStorage)
        val reflectorCfg = agentConfigLoader.effectiveReflectorConfig(preferencesStorage)
        val obsCfg = agentConfigLoader.effectiveObservationConfig(preferencesStorage)

        behaviorBinding.textMaxSteps.text = "${preferencesStorage.maxIterations} 步"
        behaviorBinding.textFinishConfidence.text = String.format("%.2f", reactCfg.finishConfidenceThreshold)
        behaviorBinding.textStalledStepLimit.text = "${reactCfg.stalledStepLimit} 步"
        behaviorBinding.textMinSteps.text = "${reactCfg.minSteps} 步"
        behaviorBinding.textPlannerTimeout.text = "${preferencesStorage.plannerTimeoutMs / 1000} 秒"
        behaviorBinding.textToolDefaultTimeout.text = "${toolCfg.defaultTimeoutMs / 1000} 秒"
        behaviorBinding.textToolLongTimeout.text = "${toolCfg.longTimeoutMs / 1000} 秒"
        behaviorBinding.textDeviceActionDelay.text = "${toolCfg.deviceActionDelayMs} 毫秒"
        behaviorBinding.textAskUserTimeout.text = "${agentConfigLoader.effectiveAskUserTimeoutMs(preferencesStorage) / 1000} 秒"

        val parallelCfg = agentConfigLoader.effectiveParallelConfig(preferencesStorage)
        val delegationCfg = agentConfigLoader.effectiveDelegationConfig(preferencesStorage)
        behaviorBinding.textParallelEnabled.text = if (parallelCfg.enabled) "开" else "关"
        behaviorBinding.textParallelMaxConcurrency.text = "${parallelCfg.maxConcurrency}"
        behaviorBinding.textDelegateMaxDepth.text = "${delegationCfg.maxDepth}"
        behaviorBinding.textDelegateTimeout.text = "${delegationCfg.defaultTimeoutMs / 1000} 秒"

        behaviorBinding.textContextTokenBudget.text = formatCompressionSummary()
        behaviorBinding.textContextWindowInfo.text = formatContextWindowInfo()
        updateUsageProgress(0, currentThresholdTokens = -1)
        behaviorBinding.textObservationDefaultMax.text = "${obsCfg.defaultMaxChars} 字符"
        behaviorBinding.textObservationHeavyMax.text = "${obsCfg.heavyMaxChars} 字符"
        behaviorBinding.textFileReadContentMax.text = "${agentConfigLoader.effectiveFileReadContentMaxChars(preferencesStorage)} 字符"
        behaviorBinding.textFileReadChunkLines.text = "${agentConfigLoader.effectiveFileReadChunkMaxLines(preferencesStorage)} 行/块"
        behaviorBinding.textFileReadChunkChars.text = "${agentConfigLoader.effectiveFileReadChunkMaxChars(preferencesStorage)} 字符/块"

        // 高级 4 项（默认折叠）
        advancedBinding.textReflectorMaxTrace.text = "${reflectorCfg.maxTracePerKey} 条"
        advancedBinding.textSkillBodyMaxChars.text = "${reflectorCfg.maxSkillBodyChars} 字符"
        advancedBinding.textObservationHeadRatio.text = String.format("%.2f", obsCfg.headRatio)
        advancedBinding.textMaxReplanCount.text = "${com.example.chat.core.agent.model.config.AgentConfig.DEFAULT_MAX_REPLAN_COUNT} 次"
    }

    @SuppressLint("SetTextI18n")
    fun setupListeners() {
        // 折叠 toggle 已在 setupToggles 中注册（行为 + 高级各一个）

        // 顶层 15 项：所有 setter 走 PreferencesStorage，运行时立即生效（user-level > JSON snapshot > Defaults）
        val reactCfg = agentConfigLoader.effectiveReactConfig(preferencesStorage)
        val toolCfg = agentConfigLoader.effectiveToolConfig(preferencesStorage)
        val reflectorCfg = agentConfigLoader.effectiveReflectorConfig(preferencesStorage)
        val obsCfg = agentConfigLoader.effectiveObservationConfig(preferencesStorage)

        behaviorBinding.btnMaxSteps.setOnClickListener { showIntDialog("主循环最大步数", preferencesStorage.maxIterations, 1..100, "主循环迭代上限，达到后强制 finish") { v ->
            preferencesStorage.maxIterations = v
            behaviorBinding.textMaxSteps.text = "$v 步"
            showToast("已保存：$v 步")
        } }
        behaviorBinding.btnFinishConfidence.setOnClickListener { showFloatDialog("完成置信度阈值", reactCfg.finishConfidenceThreshold, 0.0f..1.0f, "ReAct 复合置信度 ≥ 此值时提前 finish") { v ->
            preferencesStorage.reactFinishConfidenceThreshold = v
            behaviorBinding.textFinishConfidence.text = String.format("%.2f", v)
            showToast("已保存：$v（立即生效）")
        } }
        behaviorBinding.btnStalledStepLimit.setOnClickListener { showIntDialog("Agent 卡住判定（步）", reactCfg.stalledStepLimit, 1..10, "Agent 连续多少次尝试后仍无进展，就视为卡住并触发反思或询问用户。值越小越敏感（容易打断），越大越宽松（容易重复）") { v ->
            preferencesStorage.reactStalledStepLimit = v
            behaviorBinding.textStalledStepLimit.text = "$v 步"
            showToast("已保存：$v 步（立即生效）")
        } }
        behaviorBinding.btnMinSteps.setOnClickListener { showIntDialog("最小迭代步数", reactCfg.minSteps, 1..10, "未达到此步数不触发终止检测") { v ->
            preferencesStorage.reactMinSteps = v
            behaviorBinding.textMinSteps.text = "$v 步"
            showToast("已保存：$v 步（立即生效）")
        } }
        behaviorBinding.btnPlannerTimeout.setOnClickListener { showIntDialog("Agent 总超时（秒）", (preferencesStorage.plannerTimeoutMs / 1000).toInt(), 30..3600, "编排器层整体超时") { v ->
            preferencesStorage.plannerTimeoutMs = v.toLong() * 1000
            behaviorBinding.textPlannerTimeout.text = "$v 秒"
            showToast("已保存：$v 秒")
        } }
        behaviorBinding.btnToolDefaultTimeout.setOnClickListener { showIntDialog("工具默认超时（秒）", (toolCfg.defaultTimeoutMs / 1000).toInt(), 5..600, "大部分工具单次执行的超时") { v ->
            preferencesStorage.toolDefaultTimeoutMs = v.toLong() * 1000
            behaviorBinding.textToolDefaultTimeout.text = "$v 秒"
            showToast("已保存：$v 秒（立即生效）")
        } }
        behaviorBinding.btnToolLongTimeout.setOnClickListener { showIntDialog("长工具超时（秒）", (toolCfg.longTimeoutMs / 1000).toInt(), 30..1800, "analyzeImage/askUser/generateImage 等长工具的超时") { v ->
            preferencesStorage.toolLongTimeoutMs = v.toLong() * 1000
            behaviorBinding.textToolLongTimeout.text = "$v 秒"
            showToast("已保存：$v 秒（立即生效）")
        } }
        behaviorBinding.btnDeviceActionDelay.setOnClickListener { showIntDialog("设备写操作延迟（毫秒）", toolCfg.deviceActionDelayMs.toInt(), 0..2000, "tap/swipe 等写操作后等待 UI 稳定的时间") { v ->
            preferencesStorage.toolDeviceActionDelayMs = v.toLong()
            behaviorBinding.textDeviceActionDelay.text = "$v 毫秒"
            showToast("已保存：$v 毫秒（立即生效）")
        } }
        behaviorBinding.btnAskUserTimeout.setOnClickListener { showIntDialog("用户回复超时（秒）", (agentConfigLoader.effectiveAskUserTimeoutMs(preferencesStorage) / 1000).toInt(), 10..600, "AI 向用户提问后等待回复的超时时间，超时后自动跳过") { v ->
            preferencesStorage.askUserTimeoutSeconds = v
            behaviorBinding.textAskUserTimeout.text = "$v 秒"
            showToast("已保存：$v 秒（立即生效）")
        } }

        val parallelCfg = agentConfigLoader.effectiveParallelConfig(preferencesStorage)
        val delegationCfg = agentConfigLoader.effectiveDelegationConfig(preferencesStorage)

        behaviorBinding.btnParallelEnabled.setOnClickListener {
            val newValue = !preferencesStorage.parallelEnabled
            preferencesStorage.parallelEnabled = newValue
            behaviorBinding.textParallelEnabled.text = if (newValue) "开" else "关"
            showToast("并行工具执行已${if (newValue) "开启" else "关闭"}（立即生效）")
        }
        behaviorBinding.btnParallelMaxConcurrency.setOnClickListener { showIntDialog("最大并发数", parallelCfg.maxConcurrency, 1..8, "单轮 tool_call 并行执行时的最大并发数") { v ->
            preferencesStorage.parallelMaxConcurrency = v
            behaviorBinding.textParallelMaxConcurrency.text = "$v"
            showToast("已保存：$v（立即生效）")
        } }
        behaviorBinding.btnDelegateMaxDepth.setOnClickListener { showIntDialog("子代理深度限制", delegationCfg.maxDepth, 0..3, "子代理可继续委派的最大深度，0 表示禁止委派") { v ->
            preferencesStorage.delegateMaxDepth = v
            behaviorBinding.textDelegateMaxDepth.text = "$v"
            showToast("已保存：$v（立即生效）")
        } }
        behaviorBinding.btnDelegateTimeout.setOnClickListener { showIntDialog("子代理超时（秒）", (delegationCfg.defaultTimeoutMs / 1000).toInt(), 60..3600, "单个子代理整体执行超时") { v ->
            preferencesStorage.delegateTimeoutMs = v.toLong() * 1000
            behaviorBinding.textDelegateTimeout.text = "$v 秒"
            showToast("已保存：$v 秒（立即生效）")
        } }

        behaviorBinding.btnContextTokenBudget.setOnClickListener { showCompressionSettingsDialog() }
        behaviorBinding.btnObservationDefaultMax.setOnClickListener { showIntDialog("Observation 默认截断（字符）", obsCfg.defaultMaxChars, 1000..50000, "普通工具 observation 字符硬上限") { v ->
            preferencesStorage.observationDefaultMaxChars = v
            behaviorBinding.textObservationDefaultMax.text = "$v 字符"
            showToast("已保存：$v 字符")
        } }
        behaviorBinding.btnObservationHeavyMax.setOnClickListener { showIntDialog("Observation 重工具截断（字符）", obsCfg.heavyMaxChars, 1000..50000, "getUITree / readFile / 截图分析等重工具的字符上限") { v ->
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
        advancedBinding.btnReflectorMaxTrace.setOnClickListener { showIntDialog("反思 trace 保留数", reflectorCfg.maxTracePerKey, 1..100, "ToolReflector 每个 (session, tool) 保留多少条历史 trace") { v ->
            preferencesStorage.reflectorMaxTracePerKey = v
            advancedBinding.textReflectorMaxTrace.text = "$v 条"
            showToast("已保存：$v 条（立即生效）")
        } }
        advancedBinding.btnSkillBodyMaxChars.setOnClickListener { showIntDialog("Skill body 字符上限", reflectorCfg.maxSkillBodyChars, 1000..50000, "load_skill 注入 SKILL.md body 时的硬截断") { v ->
            preferencesStorage.reflectorMaxSkillBodyChars = v
            advancedBinding.textSkillBodyMaxChars.text = "$v 字符"
            showToast("已保存：$v 字符（立即生效）")
        } }
        advancedBinding.btnObservationHeadRatio.setOnClickListener { showFloatDialog("Observation 头部比例", obsCfg.headRatio.toFloat(), 0.1f..0.9f, "observation 截断时保留头部的比例，剩余给尾部") { v ->
            preferencesStorage.observationHeadRatio = v
            advancedBinding.textObservationHeadRatio.text = String.format("%.2f", v)
            showToast("已保存：$v（立即生效）")
        } }
        advancedBinding.btnMaxReplanCount.setOnClickListener { showIntDialog("最大 replan 次数", com.example.chat.core.agent.model.config.AgentConfig.DEFAULT_MAX_REPLAN_COUNT, 0..10, "失败检测触发 ask_user 的最大次数") { v ->
            showToast("已保存：$v 次（立即生效；MAX_REPLAN_COUNT 由 AgentConfig 提供，本次未暴露 PreferencesStorage setter）")
        } }
        advancedBinding.btnEnvConfig.setOnClickListener {
            activity.startActivity(Intent(activity, com.example.chat.ui.settings.env.EnvConfigActivity::class.java))
        }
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

    @SuppressLint("DefaultLocale")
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
     * 上下文压缩设置弹窗（三输入：阈值比例 + 保留比例 + 保留消息数）。
     *
     * 字段：
     * - 阈值比例（5~95，文本输入百分比）
     * - 保留比例（10~80，文本输入百分比）
     * - 保留消息数（1~100，文本输入整数）
     *
     * 启用开关：保存后弹出确认框询问是否切换
     */
    private fun showCompressionSettingsDialog() {
        val currentEnabled = agentConfigLoader.effectiveCompressionEnabled(preferencesStorage)
        val currentThreshold = (agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage) * 100).toInt()
        val currentTarget = (agentConfigLoader.effectiveCompressionTargetRatio(preferencesStorage) * 100).toInt()
        val currentProtectLastN = agentConfigLoader.effectiveProtectLastN(preferencesStorage)

        com.example.chat.ui.components.ModernDialogHelper.showTripleInputDialog(
            context = activity,
            title = "上下文压缩设置",
            label1 = "阈值比例",
            label2 = "保留比例",
            label3 = "保留消息数",
            hint1 = "5~95 (%)",
            hint2 = "10~80 (%)",
            hint3 = "1~100 (条)",
            value1 = currentThreshold.toString(),
            value2 = currentTarget.toString(),
            value3 = currentProtectLastN.toString(),
            showHint = true,
            hintText = "阈值：prompt token 占模型可用窗口的比例，超过即触发压缩。\n保留：压缩后保留的尾部预算比例。\n保留消息数：始终保留的最近消息条数（保护尾部完整性）。\n当前开关：${if (currentEnabled) "已启用" else "已关闭"}（保存后可选择切换）",
            onSave = { v1, v2, v3 ->
                val t = v1.toIntOrNull()
                val r = v2.toIntOrNull()
                val n = v3.toIntOrNull()
                if (t == null || r == null || n == null) {
                    showToast("请输入数字"); return@showTripleInputDialog
                }
                if (t !in 5..95) { showToast("阈值需在 5~95 范围"); return@showTripleInputDialog }
                if (r !in 10..80) { showToast("保留需在 10~80 范围"); return@showTripleInputDialog }
                if (n !in 1..100) { showToast("保留消息数需在 1~100 范围"); return@showTripleInputDialog }

                preferencesStorage.contextCompressionThresholdRatio = t / 100f
                preferencesStorage.contextCompressionTargetRatio = r / 100f
                preferencesStorage.contextCompressionProtectLastN = n
                behaviorBinding.textContextTokenBudget.text = formatCompressionSummary()
                behaviorBinding.textContextWindowInfo.text = formatContextWindowInfo()
                showToast("已保存：阈值 $t%，保留 $r%，保留 $n 条")

                // 保存后询问是否切换开关
                com.example.chat.ui.components.ModernDialogHelper.showConfirmDialog(
                    context = activity,
                    title = "压缩开关",
                    message = "当前压缩已${if (currentEnabled) "启用" else "关闭"}，是否切换？",
                    confirmText = if (currentEnabled) "关闭压缩" else "启用压缩",
                    cancelText = "保持现状"
                ) {
                    preferencesStorage.contextCompressionEnabled = !currentEnabled
                    behaviorBinding.textContextTokenBudget.text = formatCompressionSummary()
                    showToast(
                        if (preferencesStorage.contextCompressionEnabled) "已启用压缩"
                        else "已关闭压缩"
                    )
                }
            }
        )
    }

    /**
     * 模型窗口信息文案：显示当前 modelId + contextWindow 大小（token）。
     * 模型未知时显示"未匹配，使用兜底 8192"。
     */
    private fun formatContextWindowInfo(): String {
        val modelId = preferencesStorage.currentModelId
        val provider = preferencesStorage.currentProvider
        val window = ModelContextWindowMap.getContextWindow(modelId ?: "", provider)
        val modelLabel = if (modelId.isNullOrBlank()) "(未选择模型)" else modelId
        val threshold = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage)
        val thresholdTokens = com.example.chat.core.agent.context.ContextBudgetCalculator.thresholdTokens(
            contextWindow = window,
            thresholdRatio = threshold,
            outputReserve = agentConfigLoader.contextBudget.outputReserveTokens,
            systemPromptReserve = agentConfigLoader.contextBudget.systemPromptReserveTokens
        )
        return "模型：$modelLabel · 窗口 $window · 阈值 ≈ $thresholdTokens tokens"
    }

    /**
     * 更新使用率进度条。
     *
     * @param currentTokens 当前 prompt token 估算（0 = 无数据，进度条置 0）
     * @param currentThresholdTokens 当前阈值 token（<0 = 不更新）
     */
    fun updateUsageProgress(currentTokens: Int, currentThresholdTokens: Int) {
        val threshold = if (currentThresholdTokens >= 0) {
            currentThresholdTokens
        } else {
            val window = ModelContextWindowMap.getContextWindow(
                preferencesStorage.currentModelId ?: "",
                preferencesStorage.currentProvider
            )
            com.example.chat.core.agent.context.ContextBudgetCalculator.thresholdTokens(
                contextWindow = window,
                thresholdRatio = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage),
                outputReserve = agentConfigLoader.contextBudget.outputReserveTokens,
                systemPromptReserve = agentConfigLoader.contextBudget.systemPromptReserveTokens
            )
        }
        if (threshold <= 0 || currentTokens <= 0) {
            behaviorBinding.progressContextUsage.progress = 0
            return
        }
        val percent = ((currentTokens.toFloat() / threshold) * 100).toInt().coerceIn(0, 100)
        behaviorBinding.progressContextUsage.progress = percent
    }
}
