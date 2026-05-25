package com.example.chat.core.prompt

import android.util.Log
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 专用 Prompt 运行时
 *
 * 负责渲染 ReAct 流程中的两类模板：
 * 1. react_system - ReAct 推理循环的系统 Prompt（注入世界知识，不注入行为方式）
 * 2. react_summarize - ReAct 结果归纳 Prompt（注入角色行为方式，润色最终回复）
 */
@Singleton
class ReActPromptRuntime @Inject constructor(
    private val promptRuntime: PromptRuntime,
    private val variableResolver: PromptVariableResolver
) {
    companion object {
        private const val TAG = "ReActPromptRuntime"
        const val REACT_SYSTEM = "react_system"
        const val REACT_SUMMARIZE = "react_summarize"
        const val ORCHESTRATOR_SYSTEM = "orchestrator_system"
    }

    /**
     * 渲染 ReAct 结果归纳模板
     *
     * 注入角色行为方式和对话风格，将 ReAct 的 finalAnswer 润色为符合角色设定的自然回复
     */
    fun renderSummarizePrompt(
        role: BotRole,
        reactResult: String,
        conversationContext: String = "",
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap()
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

        // 5. ReAct 结果
        sections["reactResult"] = reactResult

        // 6. 对话上下文
        sections["conversationContext"] = conversationContext

        if (errors.isNotEmpty()) {
            Log.w(TAG, "ReAct summarize prompt render errors: $errors")
        }

        // 渲染主模板
        val result = promptRuntime.render(REACT_SUMMARIZE, sections)
        if (result.success) {
            return result.result
        }

        // 降级：使用简单 fallback
        Log.w(TAG, "ReAct summarize template render failed, using fallback")
        return buildFallbackSummarizePrompt(role, reactResult)
    }

    /**
     * 降级：简单的归纳 Prompt
     */
    private fun buildFallbackSummarizePrompt(role: BotRole, reactResult: String): String {
        return """你是${role.name}，${role.description}

以下是 AI 助手通过工具调用获取到的结果，请根据你的角色设定和对话风格，将其转化为自然、亲切的回复。

## 工具调用结果
$reactResult"""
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
        toolRecords: List<Map<String, String>> = emptyList()
    ): String {
        val sections = mutableMapOf<String, Any>()
        val errors = mutableListOf<String>()

        // 0. 核心身份部分（角色人格、说话风格）
        val identityContext = variableResolver.resolveRoleContext(role)
        val identityResult = promptRuntime.render(PromptRuntime.CHAT_CORE_IDENTITY, identityContext)
        if (identityResult.success) {
            sections["coreIdentitySection"] = identityResult.result
        } else {
            errors.addAll(identityResult.errors)
        }

        // 1. 位置时间部分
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
        sections["maxSteps"] = maxSteps.toString()

        if (errors.isNotEmpty()) {
            Log.w(TAG, "Orchestrator system prompt render errors: $errors")
        }

        val result = promptRuntime.render(ORCHESTRATOR_SYSTEM, sections)
        if (result.success) {
            return result.result
        }

        // 降级 fallback
        Log.w(TAG, "Orchestrator system template render failed, using fallback")
        return buildFallbackOrchestratorPrompt(capabilityDescriptions, maxSteps)
    }

    private fun buildFallbackOrchestratorPrompt(capabilityDescriptions: String, maxSteps: Int): String {
        return """你是一个任务编排器。你的职责是理解用户需求，将任务分解并委派给子 agent 执行。

## 可用能力域
$capabilityDescriptions

## 你的行动方式
每步输出 JSON，支持 spawn_agent / spawn_parallel / finish。
最多执行 $maxSteps 步。简单问题直接 finish。"""
    }
}