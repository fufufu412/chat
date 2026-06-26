package com.example.chat.core.agent.react

import android.annotation.SuppressLint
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
 *
 * P1 修复：错误信息专用净化路径(sanitizeErrorText):
 *  - 移除 Android 绝对路径(防止泄漏包名/用户 ID)
 *  - 截断堆栈帧(保留首 5 帧,避免 context window 被堆栈占满)
 *  - 最终仍走 size 截断兜底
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
     *
     * @param isError 错误信息专用净化(默认 false)。true 时先剥离绝对路径/截断堆栈帧,再走常规截断。
     */
    fun sanitize(toolName: String, text: String, isError: Boolean = false): String {
        val preCleaned = if (isError) sanitizeErrorText(text) else text
        val stripped = ObservationUtils.stripInternalLabels(preCleaned)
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

    /**
     * 错误信息净化：
     * - 移除 Android 绝对路径(防泄漏包名/用户ID)
     * - 截断堆栈帧(保留首 5 帧)
     *
     * 不修改长度阈值,后续 sanitize 会继续按 maxChars 截断。
     */
    private fun sanitizeErrorText(text: String): String {
        var result = text
        // 移除 /data/user/{uid}/{packageName}/ 形式的私有数据目录
        result = ANDROID_PRIVATE_DATA_PATH.replace(result, "<app>/")
        // 移除 /storage/emulated/{N}/xxx 形式的用户存储路径
        result = ANDROID_PUBLIC_STORAGE_PATH.replace(result, "<storage>/")
        // 截断堆栈帧:保留首 5 帧(错误根因通常在前几帧)
        val lines = result.split("\n")
        if (lines.size > 10) {
            result = lines.take(5).joinToString("\n") + "\n...（堆栈已截断,省略 ${lines.size - 5} 帧）"
        }
        return result
    }

    companion object {
        /** Android 应用私有数据目录绝对路径 */
        @SuppressLint("SdCardPath")
        private val ANDROID_PRIVATE_DATA_PATH = Regex("""/data/user/\d+/[\w.]+/""")
        /** Android 公共存储绝对路径 */
        private val ANDROID_PUBLIC_STORAGE_PATH = Regex("""/storage/emulated/\d+/[^\s]+""")
    }
}
