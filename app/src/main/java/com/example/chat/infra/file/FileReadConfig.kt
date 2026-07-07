package com.example.chat.infra.file

import com.example.chat.core.agent.config.AgentConfigLoader
import javax.inject.Inject
import javax.inject.Singleton

/**
 * readFile 工具配置（用户可在 SettingsActivity 调整）。
 *
 * 集中管理：
 * - 全文解析截断字符数（防止超大文件一次吃光上下文）
 * - 分块读取每块最大行数（防止 LLM 误传巨大范围）
 * - 分块读取单块字符上限（保护 observation 截断链路）
 *
 * 默认值走 [AgentConfigLoader] 提供的 agent_config.json，
 * 这样既能 SettingsActivity 调（改 SharedPreferences），
 * 也能 agent_config.json 改（发布级调整）。
 */
@Singleton
class FileReadConfig @Inject constructor(
    private val agentConfigLoader: AgentConfigLoader,
    private val preferencesStorage: com.example.chat.infra.storage.PreferencesStorage
) {
    /** 全文解析字符上限（默认 500_000 ≈ 1MB UTF-8） */
    val contentTruncateChars: Int
        get() = agentConfigLoader.effectiveFileReadContentMaxChars(preferencesStorage)

    /** 分块读取每块最大行数 */
    val maxLinesPerChunk: Int
        get() = agentConfigLoader.effectiveFileReadChunkMaxLines(preferencesStorage)

    /** 分块读取单块字符上限（防止 observation 截断前失控） */
    val maxChunkChars: Int
        get() = agentConfigLoader.effectiveFileReadChunkMaxChars(preferencesStorage)
}
