package com.example.chat.core.agent.context

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具保留策略分类器（对齐 Claude Code 最佳实践）
 *
 * 根据工具名判定其可逆性、可重获性、TTL 和保留优先级。
 *
 * 分类原则：
 * - **只读工具**（read_file/cat/getUITree）：永不截断（防 read→truncate→read 死循环）
 * - **不可逆工具**（write/edit/delete/bash mutation）：永不截断（修复需要完整上下文）
 * - **可逆查询工具**（ls/find/grep/web_search）：可压缩，重跑很快
 *
 * TTL 设计（基于"信息时效性"）：
 * - 5 分钟：web_search（搜索结果可能已变化）
 * - 30 分钟：web_fetch（网页内容可能已变化）
 * - 1 小时：getUITree（UI 可能已变化）
 * - 永不过期：read_file/write_file/edit/executeScript
 */
@Singleton
class ToolRetentionClassifier @Inject constructor() {

    companion object {
        /** 短 TTL：信息时效性极强（搜索结果、动态内容） */
        private const val TTL_SHORT_MS = 5 * 60 * 1000L

        /** 中 TTL：信息时效性中等（网页内容、UI 状态） */
        private const val TTL_MEDIUM_MS = 30 * 60 * 1000L

        /** 长 TTL：信息时效性较弱（缓存查询） */
        private const val TTL_LONG_MS = 60 * 60 * 1000L
    }

    /**
     * 工具分类结果
     */
    data class Classification(
        val reversibility: ToolReversibility,
        val recomputable: Boolean,
        val ttlMs: Long,             // 0L = 永不过期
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
        // 错误永远 CRITICAL：修复需要完整错误信息
        if (isError) {
            return Classification(
                reversibility = ToolReversibility.IRREVERSIBLE,
                recomputable = false,
                ttlMs = 0L,
                priority = ToolRetentionPriority.CRITICAL
            )
        }

        return when {
            // ─── 只读工具：永不截断 observation ───
            toolName in READ_ONLY_TOOLS -> Classification(
                reversibility = ToolReversibility.READ_ONLY,
                recomputable = true,
                ttlMs = 0L,
                priority = ToolRetentionPriority.HIGH
            )

            // ─── 不可逆工具：永不截断（修复需要完整上下文） ───
            toolName in IRREVERSIBLE_TOOLS -> Classification(
                reversibility = ToolReversibility.IRREVERSIBLE,
                recomputable = false,
                ttlMs = 0L,
                priority = ToolRetentionPriority.CRITICAL
            )

            // ─── 动态查询：短 TTL，可重获 ───
            toolName in SHORT_TTL_TOOLS -> Classification(
                reversibility = ToolReversibility.REVERSIBLE,
                recomputable = true,
                ttlMs = TTL_SHORT_MS,
                priority = ToolRetentionPriority.MEDIUM
            )

            // ─── 中等时效：中等 TTL ───
            toolName in MEDIUM_TTL_TOOLS -> Classification(
                reversibility = ToolReversibility.REVERSIBLE,
                recomputable = true,
                ttlMs = TTL_MEDIUM_MS,
                priority = ToolRetentionPriority.MEDIUM
            )

            // ─── UI 状态类：长 TTL ───
            toolName in LONG_TTL_TOOLS -> Classification(
                reversibility = ToolReversibility.REVERSIBLE,
                recomputable = true,
                ttlMs = TTL_LONG_MS,
                priority = ToolRetentionPriority.MEDIUM
            )

            // ─── 默认：可重获的查询类 ───
            else -> Classification(
                reversibility = ToolReversibility.REVERSIBLE,
                recomputable = true,
                ttlMs = 0L,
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

    /**
     * 短 TTL 工具：5 分钟过期
     */
    private val SHORT_TTL_TOOLS = setOf(
        "webSearch",
        "web_search",
        "searchWeb"
    )

    /**
     * 中 TTL 工具：30 分钟过期
     */
    private val MEDIUM_TTL_TOOLS = setOf(
        "webFetch",
        "web_fetch",
        "fetchUrl",
        "browseUrl"
    )

    /**
     * 长 TTL 工具：1 小时过期
     */
    private val LONG_TTL_TOOLS = setOf(
        "getCurrentLocation",
        "getWeather",
        "getStockPrice"
    )
}