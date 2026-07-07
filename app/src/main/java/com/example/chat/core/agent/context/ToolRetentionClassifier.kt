package com.example.chat.core.agent.context

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具保留策略分类器（对齐 Claude Code 最佳实践）
 *
 * 根据工具名判定其可逆性、可重获性、TTL 和保留优先级。
 *
 * ✅ v5 重构：**所有工具都统一 30 分钟 TTL 过期**（包括 IRREVERSIBLE 工具、错误记录）。
 * 对齐 Claude Code 工具结果缓存策略——过期的工具调用历史视为"无需追溯"，从 context 彻底失效。
 *
 * 分类原则：
 * - **所有工具（包括 IRREVERSIBLE 与错误）**：30 分钟 TTL 过期后
 *   [com.example.chat.core.agent.react.ReactContextManager.evictExpiredToolRecords]
 *   整条删除 messages 中对应的 `assistant(tool_calls)` 消息与 `tool` 消息，不留占位文本。
 * - 压缩阶段仍按 priority / reversibility 决定是否替换 observation（与 TTL 无关）。
 *
 * ✅ P1 修复：v3 之前默认分类与 READ_ONLY 分类设置 ttlMs=0L（永不过期），
 * 导致几乎所有工具的执行历史永不触发 TTL 驱逐。
 *
 * ✅ v4 修复：v3 按短/中/长分级 TTL，未修复跨重启失效（toolCallHistory 跨重启丢失）。
 *
 * ✅ v5 修复：
 * 1. 所有工具统一 TTL_DEFAULT_MS=30min（含 IRREVERSIBLE / 错误）；
 * 2. evictExpiredToolRecords 移除 `recomputable` 限制，整条删除 assistant+tool 消息，不留占位符。
 */
@Singleton
class ToolRetentionClassifier @Inject constructor() {

    companion object {
        /**
         * 统一 TTL：30 分钟。
         *
         * 对齐 Claude Code 工具结果缓存策略。
         * 所有工具（包括 IRREVERSIBLE / 错误记录）均使用此值。
         */
        const val TTL_DEFAULT_MS = 30 * 60 * 1000L
    }

    /**
     * 工具分类结果
     */
    data class Classification(
        val reversibility: ToolReversibility,
        val recomputable: Boolean,
        val ttlMs: Long,
        val priority: ToolRetentionPriority
    ) {
        /** 永不过期的判断 */
        val neverExpires: Boolean get() = ttlMs <= 0

        /**
         * 是否豁免压缩（只读/不可逆/Critical）。
         */
        val exemptFromCompression: Boolean
            get() = reversibility != ToolReversibility.REVERSIBLE || priority == ToolRetentionPriority.CRITICAL
    }

    /**
     * 对工具调用记录进行分类
     */
    fun classify(
        toolName: String,
        success: Boolean,
        isError: Boolean
    ): Classification {
        return when {
            // ─── 不可逆工具：可重获（recomputable=true）以便 TTL 驱逐，
            //    priority=CRITICAL 仍让压缩阶段豁免；reversibility=IRREVERSIBLE 保留供其他模块使用 ───
            toolName in IRREVERSIBLE_TOOLS -> Classification(
                reversibility = ToolReversibility.IRREVERSIBLE,
                recomputable = true,
                ttlMs = TTL_DEFAULT_MS,
                priority = ToolRetentionPriority.CRITICAL
            )

            // ─── 其他（含 READ_ONLY / 默认 / web / UI / 错误）：统一 30 分钟 TTL ───
            else -> Classification(
                reversibility = ToolReversibility.REVERSIBLE,
                recomputable = true,
                ttlMs = TTL_DEFAULT_MS,
                priority = ToolRetentionPriority.MEDIUM
            )
        }
    }

    /**
     * 快速判断：工具是否豁免压缩
     */
    fun isExempt(toolName: String, isError: Boolean): Boolean {
        if (isError) return true
        if (toolName in READ_ONLY_TOOLS) return true
        if (toolName in IRREVERSIBLE_TOOLS) return true
        return false
    }

    /**
     * 只读工具集：observation 永不截断（防 read→truncate→read 死循环）
     */
    private val READ_ONLY_TOOLS = setOf(
        "readFile",
        "cat",
        "getUITree",
        "getScreenContent",
        "screenshot_analyze",
        "analyzeImage",
        "listFiles",
        "listDirectory",
        "searchFiles",
        "searchContent",
        "gitStatus",
        "gitDiff",
        "gitLog",
        "adb_shell"  // 视作只读（实际可能是 mutation，归到 IRREVERSIBLE 更安全；此处按查询为主）
    )

    /**
     * 不可逆工具集：操作有副作用，observation 永不截断
     */
    private val IRREVERSIBLE_TOOLS = setOf(
        "writeFile",
        "createFile",
        "editFile",
        "patchFile",
        "deleteFile",
        "executeScript",
        "executeCommand",
        "runCommand",
        "sendMessage",
        "sendNotification",
        "generateImage",
        "createCalendarEvent"
    )
}