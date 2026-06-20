package com.example.chat.core.prompt

import android.util.Log
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 专用 Prompt 运行时
 *
 * 负责渲染 Agent 流程中的模板：
 * 1. orchestrator_system - 编排器系统 Prompt（能力域摘要 + 世界知识）
 * 2. agent_summarize - 结果归纳 Prompt（注入角色行为方式，润色最终回复）
 */
@Singleton
class AgentPromptRuntime @Inject constructor(
    private val promptRuntime: PromptRuntime,
    private val variableResolver: PromptVariableResolver
) {
    companion object {
        private const val TAG = "AgentPromptRuntime"
        const val AGENT_SUMMARIZE = "agent_summarize"
        const val ORCHESTRATOR_SYSTEM = "orchestrator_system"
    }

    /**
     * 渲染结果归纳模板
     *
     * 注入角色行为方式和对话风格，将 Agent 的 finalAnswer 润色为符合角色设定的自然回复
     *
     * @param skipStyleGuidance 工具结果场景下传 true：跳过 styleGuidanceSection（"按真实人聊天"
     *   一类的指令会推动模型把表格 / 代码块改写成段落，需要让位给「骨架冻结」硬约束）
     */
    fun renderSummarizePrompt(
        role: BotRole,
        reactResult: String,
        conversationContext: String = "",
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap(),
        skipStyleGuidance: Boolean = false
    ): String {
        val sections = mutableMapOf<String, Any>()
        val errors = mutableListOf<String>()

        // 1. 渲染核心身份部分
        val identityContext = variableResolver.resolveRoleContext(role)
        val identityResult = promptRuntime.render(PromptRuntime.CHAT_CORE_IDENTITY, identityContext)
        if (identityResult.success) {
            sections["coreIdentitySection"] = identityResult.result
        } else {
            errors.addAll(identityResult.errors)
        }

        // 2. 渲染行为参数部分（可选）
        if (behaviorParams.isNotEmpty()) {
            val behaviorResult = promptRuntime.render(PromptRuntime.CHAT_BEHAVIOR_PARAMS, behaviorParams)
            if (behaviorResult.success) {
                sections["behaviorParamsSection"] = behaviorResult.result
            }
        }

        // 3. 渲染位置时间部分
        val locationTimeContext = if (locationInfo != null) {
            variableResolver.resolveLocationContext(locationInfo)
        } else {
            variableResolver.resolveTimeContext()
        }
        val locationTimeResult = promptRuntime.render(PromptRuntime.CHAT_LOCATION_TIME, locationTimeContext)
        if (locationTimeResult.success) {
            sections["locationTimeSection"] = locationTimeResult.result
        } else {
            errors.addAll(locationTimeResult.errors)
        }

        // 4. 渲染记忆线索部分（可选）
        if (memoryFragments.isNotEmpty()) {
            val memoryContext = mapOf<String, Any>(
                "hasMemory" to true,
                "memoryFragments" to memoryFragments
            )
            val memoryResult = promptRuntime.render(PromptRuntime.CHAT_MEMORY_HINTS, memoryContext)
            if (memoryResult.success) {
                sections["memorySection"] = memoryResult.result
            }
        }

        // 5. 渲染代词语义说明部分（润色阶段必须注入，避免"我/你"指代混乱）
        val pronounContext = variableResolver.resolveRoleContext(role)
        val pronounResult = promptRuntime.render(PromptRuntime.CHAT_PRONOUN_GUIDANCE, pronounContext)
        if (pronounResult.success) {
            sections["pronounGuidanceSection"] = pronounResult.result
        }

        // 6. 渲染回复风格指导部分（润色阶段必须注入，避免过度追问、客服感）
        //    工具结果场景跳过：styleGuidance 中的"按真实人聊天 / 别复述动作"等指令在这里
        //    会和 ToolResultStrategy 的「骨架冻结」硬约束打架，反而推动模型重写表格/代码块。
        if (!skipStyleGuidance) {
            val styleResult = promptRuntime.render(PromptRuntime.CHAT_STYLE_GUIDANCE, emptyMap())
            if (styleResult.success) {
                sections["styleGuidanceSection"] = styleResult.result
            }
        }

        // 7. 跳过对话示例 — Summarizer 只做润色，不需要 few-shot 示例

        if (errors.isNotEmpty()) {
            Log.w(TAG, "Agent summarize prompt render errors: $errors")
        }

        // 渲染主模板
        val result = promptRuntime.render(AGENT_SUMMARIZE, sections)
        if (result.success) {
            return result.result
        }

        // 降级：使用简单 fallback
        Log.w(TAG, "Agent summarize template render failed, using fallback")
        return buildFallbackSummarizePrompt(role)
    }

    /**
     * 降级：简单的归纳 Prompt（仅角色身份）
     */
    private fun buildFallbackSummarizePrompt(role: BotRole): String {
        return "你是${role.name}，${role.description}"
    }

    /**
     * 渲染编排器系统模板
     *
     * 使用能力域摘要替代具体工具参数
     */
    fun renderOrchestratorPrompt(
        role: BotRole,
        capabilityDescriptions: String,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList(),
        outputFormatSection: String = ""
    ): String {
        val sections = mutableMapOf<String, Any>()
        val errors = mutableListOf<String>()

        // 0. 核心身份（仅名称，编排器不需要完整人设）
        sections["coreIdentitySection"] = "你的名字是${role.name}。"

        // 1. 时间部分（编排器只需时间，不需位置）
        val now = java.time.LocalDateTime.now()
        sections["locationTimeSection"] = "当前时间：${now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm EEEE", java.util.Locale.CHINESE))}"

        // 2. 记忆线索部分
        if (memoryFragments.isNotEmpty()) {
            val memoryContext = mapOf<String, Any>("hasMemory" to true, "memoryFragments" to memoryFragments)
            val memoryResult = promptRuntime.render(PromptRuntime.CHAT_MEMORY_HINTS, memoryContext)
            if (memoryResult.success) {
                sections["memorySection"] = memoryResult.result
            }
        }

        // 3. 工具执行记录部分
        if (toolRecords.isNotEmpty()) {
            val toolContext = mapOf<String, Any>("hasToolRecords" to true, "toolRecords" to toolRecords)
            val toolResult = promptRuntime.render(PromptRuntime.CHAT_TOOL_CONTEXT, toolContext)
            if (toolResult.success) {
                sections["toolContextSection"] = toolResult.result
            }
        }

        // 4. 能力域描述
        sections["capabilityDescriptions"] = capabilityDescriptions
        sections["outputFormatSection"] = outputFormatSection

        val result = promptRuntime.render(ORCHESTRATOR_SYSTEM, sections)
        if (result.success) {
            return result.result
        }

        // 降级 fallback
        Log.w(TAG, "Orchestrator system template render failed: errors=${result.errors}, sections=${sections.keys}")
        return buildFallbackOrchestratorPrompt(role, capabilityDescriptions, maxSteps)
    }

    private fun buildFallbackOrchestratorPrompt(
        role: BotRole,
        capabilityDescriptions: String,
        maxSteps: Int
    ): String {
        return """你的名字是${role.name}。

你是一个任务编排器。你的职责是理解用户需求，将任务分解并委派给子 agent 执行。

## 可用能力域
$capabilityDescriptions

## 你的行动方式
每步输出 JSON，支持 spawn_agent / spawn_parallel / finish。
最多执行 $maxSteps 步。简单问题直接 finish。"""
    }
}