package com.example.chat.core.prompt

import android.util.Log
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import com.google.gson.Gson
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
    private val variableResolver: PromptVariableResolver,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "ReActPromptRuntime"
        const val REACT_SYSTEM = "react_system"
        const val REACT_SUMMARIZE = "react_summarize"
    }

    /**
     * 渲染 ReAct 系统模板
     *
     * 注入世界知识（时间/位置/记忆/工具记录），不注入角色行为方式
     *
     * @param role 角色信息
     * @param tools 可用工具列表
     * @param maxSteps 最大执行步数
     * @param locationInfo 位置信息（可选）
     * @param memoryFragments 记忆片段（可选）
     * @param toolRecords 工具执行记录（可选）
     * @return 渲染后的系统 Prompt
     */
    fun renderSystemPrompt(
        role: BotRole,
        tools: List<ToolDefinition>,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList()
    ): String {
        val sections = mutableMapOf<String, Any>()
        val errors = mutableListOf<String>()

        // 1. 渲染位置时间部分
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

        // 2. 渲染核心身份部分
        val identityContext = variableResolver.resolveRoleContext(role)
        val identityResult = promptRuntime.render(PromptRuntime.CHAT_CORE_IDENTITY, identityContext)
        if (identityResult.success) {
            sections["coreIdentitySection"] = identityResult.result
        } else {
            errors.addAll(identityResult.errors)
        }

        // 3. 渲染记忆线索部分（可选）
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

        // 4. 渲染工具执行记录部分（可选）
        if (toolRecords.isNotEmpty()) {
            val toolContext = mapOf<String, Any>(
                "hasToolRecords" to true,
                "toolRecords" to toolRecords
            )
            val toolResult = promptRuntime.render(PromptRuntime.CHAT_TOOL_CONTEXT, toolContext)
            if (toolResult.success) {
                sections["toolContextSection"] = toolResult.result
            }
        }

        // 5. 工具描述
        sections["toolDescriptions"] = buildToolDescriptions(tools)

        // 6. 最大步数
        sections["maxSteps"] = maxSteps.toString()

        if (errors.isNotEmpty()) {
            Log.w(TAG, "ReAct system prompt render errors: $errors")
        }

        // 渲染主模板
        val result = promptRuntime.render(REACT_SYSTEM, sections)
        if (result.success) {
            return result.result
        }

        // 降级：使用硬编码 fallback
        Log.w(TAG, "ReAct system template render failed, using fallback")
        return buildFallbackSystemPrompt(role, tools, maxSteps)
    }

    /**
     * 渲染 ReAct 结果归纳模板
     *
     * 注入角色行为方式和对话风格，将 ReAct 的 finalAnswer 润色为符合角色设定的自然回复
     *
     * @param role 角色信息
     * @param reactResult ReAct 推理的最终结果
     * @param conversationContext 对话上下文（最近几轮对话）
     * @param locationInfo 位置信息（可选）
     * @param memoryFragments 记忆片段（可选）
     * @param behaviorParams 行为参数（情绪状态等，可选）
     * @return 渲染后的归纳 Prompt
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
     * 构建工具描述字符串
     */
    private fun buildToolDescriptions(tools: List<ToolDefinition>): String {
        if (tools.isEmpty()) return "无可用工具"
        return tools.joinToString("\n") { tool ->
            val params = gson.toJson(tool.function.parameters)
            "- ${tool.function.name}: ${tool.function.description}\n  参数: $params"
        }
    }

    /**
     * 降级：硬编码的 ReAct 系统 Prompt
     */
    private fun buildFallbackSystemPrompt(
        role: BotRole,
        tools: List<ToolDefinition>,
        maxSteps: Int
    ): String {
        val toolDescriptions = buildToolDescriptions(tools)
        return """你是一个智能助手，使用 ReAct（推理-行动-观察）模式来帮助用户。

## 角色
${role.name}: ${role.description}

## 可用工具
$toolDescriptions

## 执行规则
1. 每步输出一个 JSON，包含 thought 和 action
2. action.type 只有两种值：
   - "invoke_tool": 调用一个工具，必须提供 name 和 params
   - "finish": 任务完成，提供 answer（直接面向用户的最终回答）
3. 根据工具返回的 observation 决定下一步
4. 最多执行 $maxSteps 步，尽量少步完成
5. 如果第一步就能直接回答用户，直接 finish，不要多余调用工具
6. finish 时的 answer 必须是自然语言，直接给用户看

## 输出格式（严格 JSON，不要输出其他内容）
```json
{
  "thought": "我的推理过程...",
  "action": {
    "type": "invoke_tool",
    "name": "工具名称",
    "params": { "参数名": "参数值" }
  }
}
```

或者任务完成时：
```json
{
  "thought": "已经收集到足够信息...",
  "action": {
    "type": "finish",
    "answer": "面向用户的最终回答"
  }
}
```"""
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
}
