package com.example.chat.core.agent.context

import com.example.chat.core.agent.tool.artifact.ToolArtifact

/**
 * 一次工具调用的不可变记录（Planner-First 架构）
 *
 * 设计目标：
 * - 替代 [com.example.chat.core.agent.model.action.ReActStep] 作为 FailureDetector / ContinuationManager
 *   等模块的"历史事件"输入。
 * - 与 LLM tool_call 协议天然对齐：每条记录对应一次 `assistant.tool_calls[i] + tool_result`。
 *
 * 与 ReActStep 的对照：
 * - `index`     → `sequence`：本会话内的全局顺序号（替代原 step index，跨 replan 不重置）
 * - `action`    → `toolName` + `toolArgs`：直接展开为工具名 + 参数 map，不再裹一层 Action sealed class
 * - `thought`   → `thought`：LLM 在该轮 tool_call 前的思考 / content 文本（可为空）
 * - `observation` → `observation`：工具执行后的可读输出（已过滤 emoji、敏感信息等）
 *
 * 新增字段：
 * - `toolCallId`：与 OpenAI / Anthropic tool_call ID 一致，作为 ContinuationManager 占位符 key（`{{tc_xxx.output.field}}`）
 * - `skillId`：该工具属于哪个 skill（由 [com.example.chat.core.agent.skill.SkillRegistry.mapToolsToSkills] 解析）
 * - `success`：是否成功（来自 ToolExecuteResult.isError 取反）
 * - `partialOutputs`：结构化输出片段，供后续步骤通过占位符引用
 * - `artifact`（P1）：工具产物（如 executeScript 落盘的 JSON 文件），供 UI 渲染产物卡片
 *
 * ✅ Phase 3.1 智能过期机制新增字段（对齐 Claude Code 最佳实践）：
 * - `reversibility`：操作可逆性，CONTEXT_COMPRESSOR 阶段 1 据此判断是否截断
 *   - IRREVERSIBLE（如 write_file/edit/bash）：永不截断
 *   - REVERSIBLE（如 ls/find/grep）：可截断，重跑很快
 *   - READ_ONLY（如 read_file/cat）：永不截断（防 read→truncate→read 死循环）
 * - `recomputable`：结果是否可重获。可重获的旧结果可安全压缩（重新调用即可恢复）
 * - `expiresAtMs`：基于时间的过期时间戳。短中期工具（web_search/grep）过期后可丢弃。
 *   0L 表示永不过期。
 * - `priority`：压缩优先级（CRITICAL/HIGH/MEDIUM/LOW），低优先级优先压缩
 *
 * @property sequence 本会话内顺序号（从 1 开始）
 * @property toolCallId 唯一调用 ID（对应 LLM 协议层 tool_call.id）
 * @property toolName 工具名（如 `executeScript` / `createFile`）
 * @property toolArgs 工具入参（已解析为 Map）
 * @property skillId 该工具归属的 skill id；裸工具调用（不归属任何 skill）为 null
 * @property thought LLM 在调用该工具前的思考文本（可为空）
 * @property observation 工具执行结果文本
 * @property success 是否执行成功
 * @property tokensUsed 该轮 LLM 调用消耗的 token 数（含 prompt+completion）
 * @property durationMs 工具执行耗时（毫秒）
 * @property startedAt 该轮开始执行的绝对时间戳（毫秒）
 * @property partialOutputs 结构化产出片段（key → value），供后续工具通过占位符引用
 * @property artifact P1 协议化重构:工具产物(若为 null 表示无产物 / 走 freeform 路径)
 * @property reversibility 操作可逆性，IRREVERSIBLE 永不截断
 * @property recomputable 结果是否可重获，true 时可安全压缩
 * @property expiresAtMs 过期时间戳（毫秒），0L 表示永不过期
 * @property priority 压缩优先级，LOW 优先压缩，CRITICAL 永不压缩
 */
data class ToolCallRecord(
    val sequence: Int,
    val toolCallId: String,
    val toolName: String,
    val toolArgs: Map<String, Any?> = emptyMap(),
    val skillId: String? = null,
    val thought: String = "",
    val observation: String = "",
    val success: Boolean = true,
    val tokensUsed: Int = 0,
    val durationMs: Long = 0L,
    val startedAt: Long = 0L,
    val partialOutputs: Map<String, Any?> = emptyMap(),
    val artifact: ToolArtifact? = null,
    val reversibility: ToolReversibility = ToolReversibility.REVERSIBLE,
    val recomputable: Boolean = true,
    val expiresAtMs: Long = 0L,
    val priority: ToolRetentionPriority = ToolRetentionPriority.MEDIUM
) {
    /**
     * 占位符 key：`tc_<short_id>`。
     * 用于跨步骤引用：`{{tc_abc123.output.city}}`。
     */
    val placeholderKey: String
        get() = "tc_${toolCallId.take(16)}"

    /**
     * 是否已过期（基于 expiresAtMs）。
     */
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtMs > 0 && nowMs >= expiresAtMs
}

/**
 * 操作可逆性分级（对齐 Claude Code 最佳实践）
 *
 * - [READ_ONLY]: 只读工具（read_file, cat, getUITree）
 *   → 永不截断 observation（防 read→truncate→read 死循环）
 * - [IRREVERSIBLE]: 不可逆副作用（write_file, edit, delete, bash mutation, adb_shell mutation）
 *   → 永不截断（修复需要完整上下文）
 * - [REVERSIBLE]: 可逆副作用（ls, find, grep, web_search, web_fetch）
 *   → 旧结果可安全压缩（重跑很快）
 */
enum class ToolReversibility {
    READ_ONLY,
    IRREVERSIBLE,
    REVERSIBLE
}

/**
 * 工具保留优先级（压缩时优先级低的先压缩）。
 *
 * - [CRITICAL]: 永不压缩（不可逆操作的完整记录、错误堆栈、URL 列表）
 * - [HIGH]: 最后压缩（关键决策、用户数据）
 * - [MEDIUM]: 正常压缩（工具 observation）
 * - [LOW]: 优先压缩（临时状态、可重获的查询结果）
 */
enum class ToolRetentionPriority {
    CRITICAL,
    HIGH,
    MEDIUM,
    LOW
}
