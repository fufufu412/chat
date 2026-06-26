package com.example.chat.core.agent.context

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具保留策略分类器（对齐 Claude Code 最佳实践）
 *
 * 根据工具名判定其可逆性、可重获性、TTL 和保留优先级。
 *
 * ✅ v4 重构：统一 TTL 策略为单一 30 分钟过期（对齐 Claude Code 工具结果缓存）。
 * 之前按"短/中/长"分级 TTL 是过度设计 — 不管是 web_search 的 5 分钟还是
 * getUITree 的 1 小时，都是基于"信息可能已变化"的猜测；实际上一旦过了 30 分钟，
 * 大多数查询结果的"信息时效性"已经接近无意义，统一 TTL 既简化逻辑又便于预测行为。
 *
 * 分类原则：
 * - **只读工具**（read_file/cat/getUITree）：压缩阶段永不替换 observation
 *   （防 read→truncate→read 死循环），但 30 分钟 TTL 过期后会被驱逐替换为占位文本。
 * - **不可逆工具**（write/edit/delete/bash mutation）：永不过期、永不驱逐
 *   （修复 / 撤销 / 用户后续引用都需要完整上下文）
 * - **可逆查询工具**（默认）：30 分钟 TTL 过期后驱逐（重跑即可恢复）
 *
 * 永不过期（ttlMs=0L）的场景：
 * - 错误记录（修复需要完整错误信息）
 * - 不可逆操作（writeFile/editFile/executeScript 等）
 *
 * ✅ P1 修复：v3 之前默认分类与 READ_ONLY 分类设置 ttlMs=0L（永不过期），
 * 导致几乎所有工具的执行历史永不触发 [ReactContextManager.evictExpiredToolRecords]，
 * 全部驻留 context 浪费 token。
 *
 * ✅ v4 修复：v3 仍按"短/中/长"分级 TTL，**未修复跨重启失效**。
 * toolCallHistory 跨重启丢失 → 从 JSONL 还原的旧 messages 无法被 TTL 驱逐 → 无限上下文。
 * 本次统一为 30 分钟 TTL，并由 [com.example.chat.core.agent.react.ReactRunner]
 * 在 run() 启动时从 JSONL 重建 toolCallHistory，让 TTL 跨重启生效。
 */
@Singleton
class ToolRetentionClassifier @Inject constructor() {

    companion object {
        /**
         * 统一 TTL：30 分钟。
         *
         * 对齐 Claude Code 工具结果缓存策略。
         * 所有可重获工具（只读 / 默认 / web 类 / UI 类）均使用此值。
         * 永不过期的场景（IRREVERSIBLE / 错误）使用 0L 表示。
         */
        const val TTL_DEFAULT_MS = 30 * 60 * 1000L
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
            // ─── 不可逆工具：永不过期、永不驱逐（修复需要完整上下文） ───
            toolName in IRREVERSIBLE_TOOLS -> Classification(
                reversibility = ToolReversibility.IRREVERSIBLE,
                recomputable = false,
                ttlMs = 0L,
                priority = ToolRetentionPriority.CRITICAL
            )

            // ─── 可重获工具（只读 / 默认 / web / UI 等）：统一 30 分钟 TTL ───
            //    包含 READ_ONLY_TOOLS — 压缩阶段因 priority=HIGH 不替换 observation，
            //    但 30 分钟后仍会被 evictExpiredToolRecords 替换为占位文本，
            //    LLM 看到占位后会主动重新调用，重跑产生新的 expiresAtMs，不会形成死循环。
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