package com.example.chat.core.agent.infra

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.core.agent.tool.artifact.ToolArtifact
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具结果落盘 + 协议化。
 *
 * 对齐 Claude Code 的入口管控策略：
 * - 阈值提高到 50K（Claude Code 的 DEFAULT_MAX_RESULT_SIZE_CHARS）
 * - 大部分工具结果 < 50K → 免协议化，完整保留在上下文中
 * - 超限结果 → 落盘到磁盘 + 差异化摘要预览 + 文件路径
 * - 摘要预算 4000 字符（Claude Code 用 2000 字节 raw head，我们稍大以容纳结构信息）
 *
 * 调用时机:ToolExecutor 返回 ToolExecuteResult 之后,ReactRunner 调用 sanitizeObservation 之前。
 *
 * 职责:
 *  1. 若 text 已是 `<output>` 协议标签 → 信任,跳过
 *  2. 若 text 长度 < 阈值(默认 50000 字符) → 短文本免协议化
 *  3. 若 text 长度 ≥ 阈值 → 落盘到 filesDir/scripts-output + 协议化 + 构造 ScriptOutputArtifact
 *  4. 任何错误必须降级:不阻断原 result,只做"无产物"的 observation
 *
 * 失败容错:写盘失败 → 降级返回原 result,不抛异常
 */
@Singleton
class ObservationEnricher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val config: AgentConfigLoader,
    private val prefs: PreferencesStorage,
) {
    companion object {
        private const val TAG = "ObservationEnricher"

        /** 产物目录(相对 filesDir) */
        const val ARTIFACT_DIR = "scripts-output"

        /**
         * 单产物文件名前缀(便于 LRU 清理)。
         *
         * 历史说明:历史上只用 `script_` 一个前缀,导致 MCP / 内建 tool(readFile/getUITree 等)
         * 的产物也被命名为 `script_unknown_*`(skillId 缺失 → fallback "unknown"),
         * 语义错位。修复后区分两种前缀:
         *  - [ARTIFACT_PREFIX] 留给真正的 skill 脚本产物(executeScript 等,带 skillId)
         *  - [ARTIFACT_PREFIX_TOOL] 给普通 tool 的截断产物(无 skillId,使用 toolName)
         *
         * Python 端 `output.py` 自己写文件时仍用 `script_`(它自己约定,跟 Android 端解耦)。
         */
        const val ARTIFACT_PREFIX = "script_"
        const val ARTIFACT_PREFIX_TOOL = "tool_"

        /**
         * 默认摘要字符上限(可在调用处覆盖)。
         *
         * 对齐 Claude Code 入口管控策略：阈值提高到 50K(defaultMaxChars) 后，
         * 大部分工具结果不再触发协议化，完整保留在上下文中。
         * 仅真正超限的输出才做协议化+摘要，此时摘要预算需要足够大
         * 让 LLM 看到关键信息，避免 readFile 补全导致同一数据出现两次。
         */
        const val DEFAULT_SUMMARY_MAX_CHARS = 4000
    }

    /**
     * 富化工具结果。
     *
     * @param toolName 工具名(用于 ScriptOutputArtifact 标记,也作为非 skill tool 产物的命名 fallback)
     * @param skillId  skill id(优先从 result.extra[KEY_SKILL_ID] 读取,fallback toolName)
     * @param result  原始工具结果
     * @return 富化后的 ToolExecuteResult(若无需富化或富化失败,返回原 result)
     */
    fun enrich(
        toolName: String,
        skillId: String?,
        result: ToolExecuteResult
    ): ToolExecuteResult {
        // 错误不富化(LLM 必须看到原始错误)
        if (result.isError) return result

        val text = result.text
        if (text.isBlank()) return result

        // 已协议化:信任,跳过
        if (ObservationParser.looksStructured(text)) return result

        // 多模态 bypass:图片/截图类结果不能被字符协议化破坏
        if (result.outputArtifact is ToolArtifact.ImageArtifact) return result
        if (isMultimodalText(text)) return result

        // P1 接入:工具输出模式(用户偏好)
        val mode = config.effectiveToolOutputMode(prefs)
        if (mode == "RAW") {
            Log.d(TAG, "toolOutputMode=RAW, skip enrich tool=$toolName len=${text.length}")
            return result
        }

        // per-tool 阈值(readFile 返回 MAX_VALUE → 永不触发)
        val limit = config.effectiveToolOutputLimit(toolName)
        if (mode != "STRUCTURED" && text.length < limit) {
            // AUTO 模式:短文本免协议化(协议化收益 < 标签噪声)
            return result
        }

        return try {
            // 优先级:调用方传入 skillId → result.extra[skillId] → toolName
            // 历史修复:不再 fallback 到 "unknown",这样非脚本 tool 也能拿到有意义的 id
            val resolvedSkillId = skillId
                ?: result.extra["skillId"] as? String
                ?: toolName
            // 区分 skill 脚本 vs 普通 tool:有"真实 skillId"说明是 skill 脚本,用 script_ 前缀
            // 否则(只是 toolName 兜底)是普通 tool,用 tool_ 前缀
            val isSkillScript = (skillId != null) || (result.extra["skillId"] != null)

            // 推断扩展名:JSON 文本用 .json,其它用 .txt
            // 必须与 FileParser.isSupported 白名单对齐,否则 LLM 用 readFile(filse://...) 读回时会失败
            // 历史问题:曾用 "text" / "markdown",但 FileParser 白名单里是 "txt" / "md",
            //   导致 readFile 走"不支持的文件类型"分支
            val ext = if (text.trimStart().startsWith("{")) "json" else "txt"
            val (absolutePath, relativePath) = writeArtifact(
                toolName = toolName,
                resolvedId = resolvedSkillId,
                isSkillScript = isSkillScript,
                ext = ext,
                content = text,
            )
            val summaryMaxChars = config.effectiveObservationConfig(prefs).defaultMaxChars
                .coerceAtMost(DEFAULT_SUMMARY_MAX_CHARS)
            val (summary, truncated) = buildSummary(text, summaryMaxChars)

            val newText = buildString {
                append("<output status=\"ok\" truncate=\"$truncated\" ")
                append("total=\"${text.length}B\" ")
                append("path=\"files://$relativePath\" format=\"$ext\">\n")
                append(summary)
                if (truncated) {
                    // 明确声明摘要已包含关键信息，通常不需要 readFile
                    // 旧文本"完整数据见产物文件 path"诱导 LLM readFile → 同一份数据出现两次（token 浪费）
                    append("\n[摘要已包含关键信息。产物文件 path 仅在需要逐行细节时通过 readFile(path, startLine, maxLines) 分块读取。]")
                }
                append("\n</output>")
            }

            result.copy(
                text = newText,
                isStructured = true,
                outputArtifact = ToolArtifact.ScriptOutputArtifact(
                    toolName = toolName,
                    skillId = resolvedSkillId,
                    artifactPath = absolutePath,
                    summary = summary,
                    format = ext,
                    sizeBytes = text.length.toLong()
                )
            )
        } catch (e: Exception) {
            // 富化失败:降级,日志 warn,不影响主流程
            Log.w(TAG, "enrich 失败(skillId=$skillId, toolName=$toolName, textLen=${text.length}): ${e.message}", e)
            result
        }
    }

    /**
     * 识别多模态文本(base64 image / `<image ...>` 标签 / 已知多模态前缀)。
     * 此类内容不能被字符协议化破坏，必须原样塞回 LLM。
     */
    private fun isMultimodalText(text: String): Boolean {
        val head = text.take(256)
        return head.startsWith("data:image/") ||
            head.startsWith("<image ") ||
            head.startsWith("<screenshot ") ||
            head.startsWith("[multimodal]")
    }

    /**
     * 落盘产物到 `filesDir/scripts-output/{prefix}{id}_{ts}_{nano}.{ext}`
     *
     * @param toolName 工具名(用于日志/调试;不影响文件名)
     * @param resolvedId 已解析的 id(skillId 或 fallback 到 toolName)
     * @param isSkillScript true → 用 [ARTIFACT_PREFIX] (`script_`);false → 用 [ARTIFACT_PREFIX_TOOL] (`tool_`)
     * @param ext 文件后缀(`json` / `txt`)
     * @param content 落盘内容
     * @return Pair(absolutePath, relativePath)
     *  - absolutePath:用于 UI 直接 File() 打开(/data/data/.../files/scripts-output/script_xxx.json)
     *  - relativePath:用于协议层 files:// URI(便于迁移/跨设备)
     */
    private fun writeArtifact(
        toolName: String,
        resolvedId: String,
        isSkillScript: Boolean,
        ext: String,
        content: String,
    ): Pair<String, String> {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val nano = System.nanoTime().toString().takeLast(6)
        val safeId = resolvedId.replace(Regex("[^a-zA-Z0-9_]"), "_").take(32)
        val prefix = if (isSkillScript) ARTIFACT_PREFIX else ARTIFACT_PREFIX_TOOL
        val fileName = "${prefix}${safeId}_${ts}_${nano}.${ext}"

        val dir = File(context.filesDir, ARTIFACT_DIR)
        if (!dir.exists()) dir.mkdirs()

        val file = File(dir, fileName)
        // 防御性:确认路径仍在 filesDir/scripts-output 内,防 resolvedId 含 ../
        val canonical = file.canonicalPath
        val dirCanonical = dir.canonicalPath
        if (!canonical.startsWith(dirCanonical)) {
            throw SecurityException("artifact path escapes output dir: $canonical")
        }
        file.writeText(content, Charsets.UTF_8)
        Log.d(TAG, "writeArtifact: tool=$toolName prefix=${prefix}id=$safeId path=$canonical")

        return canonical to "$ARTIFACT_DIR/$fileName"
    }

    /**
     * 生成 summary：按内容类型做差异化摘要提取。
     *
     * 旧方案 text.take(maxChars) 硬截断质量差 → LLM readFile 补全 → 同一份数据出现两次（token 浪费）。
     * 新方案按内容类型（JSON/表格/代码/日志/通用）提取关键信息，让摘要本身包含足够信息，
     * LLM 通常不需要 readFile，从而省 token 避免双份注入。
     *
     * @return (summary, truncated)  truncated = 是否触发了截断
     */
    private fun buildSummary(text: String, maxChars: Int): Pair<String, Boolean> {
        if (text.length <= maxChars) return text to false
        val summary = ContentSummarizer.summarize(text, maxChars)
        return summary to true
    }
}
