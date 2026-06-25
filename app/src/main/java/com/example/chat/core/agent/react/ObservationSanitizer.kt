package com.example.chat.core.agent.react

import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.skill.SkillInjector
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具 Observation 净化器（Hermes 风格拆分）。
 *
 * 按工具类型截断/净化 observation，防止原始 UI 树、文件内容等污染上下文。
 * 截断时在顶部插入 `<observation truncated />` 标记，让 LLM 知道信息不完整。
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 */
@Singleton
class ObservationSanitizer @Inject constructor(
    private val agentConfigLoader: AgentConfigLoader,
    private val preferencesStorage: PreferencesStorage
) {
    /**
     * 净化工具 observation。
     *
     * 协议化重构：若 text 已是 `<output ...>...</output>` 协议标签，信任不切。
     * 协议化标签由 [com.example.chat.core.agent.infra.ObservationEnricher] 在 sanitize 之前生成，
     * 标签内 summary 已经被截断到合理大小。整段保留，避免破坏 `<output>` 标签的完整性。
     *
     * 阈值来源：[com.example.chat.core.agent.config.AgentConfigLoader.effectiveToolOutputLimit]
     *  - readFile 返回 Int.MAX_VALUE → 永不二次截断(防 read→truncate→read 死循环)
     *  - per-tool outputLimits[toolName] > heavyMax > defaultMax
     */
    fun sanitize(toolName: String, text: String): String {
        val stripped = ObservationUtils.stripInternalLabels(text)
        // 若已是协议化标签，信任不切
        if (ObservationUtils.isStructuredObservation(stripped)) {
            return stripped
        }
        // per-tool 字符上限(readFile pin = MAX_VALUE 时永不触发)
        val maxChars = agentConfigLoader.effectiveToolOutputLimit(toolName)
        if (maxChars == Int.MAX_VALUE) return stripped
        if (stripped.length <= maxChars) return stripped
        // 截断后保留头部 + 尾部更有价值(错误信息、最终状态通常在末尾)
        val obsCfg = agentConfigLoader.effectiveObservationConfig(preferencesStorage)
        val headChars = (maxChars * obsCfg.headRatio).toInt()
        val tailChars = maxChars - headChars - 200  // 200 留给两个标记
        return "${SkillInjector.TRUNCATED_MARKER}\n" +
            "原长度 ${stripped.length} 字符，已截断（保留头 ${headChars} + 尾 ${tailChars} 字符）。\n" +
            "---HEAD---\n${stripped.take(headChars)}\n---TAIL---\n${stripped.takeLast(tailChars)}"
    }
}
