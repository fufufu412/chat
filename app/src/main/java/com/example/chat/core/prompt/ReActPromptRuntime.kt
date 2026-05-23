package com.example.chat.core.prompt

import android.util.Log
import com.example.chat.core.agent.executor.ToolExecutorAgent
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
        const val ORCHESTRATOR_SYSTEM = "orchestrator_system"
    }

    /**
     * 渲染 ReAct 系统模板（Agent 派发模式）
     *
     * 注入世界知识（时间/位置/记忆/工具记录），不注入角色行为方式
     *
     * @param role 角色信息
     * @param agents 可用Agent列表
     * @param maxSteps 最大执行步数
     * @param locationInfo 位置信息（可选）
     * @param memoryFragments 记忆片段（可选）
     * @param toolRecords 工具执行记录（可选）
     * @return 渲染后的系统 Prompt
     */
    fun renderSystemPrompt(
        role: BotRole,
        agents: List<ToolExecutorAgent>,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList(),
        agentSkills: Map<String, String> = emptyMap()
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

        // 2. 记忆线索部分（可选）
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

        // 3. 工具执行记录部分（可选）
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

        // 4. Agent描述（含 skill 指导）
        sections["agentDescriptions"] = buildAgentDescriptions(agents, agentSkills)

        // 5. 最大步数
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
        return buildFallbackSystemPrompt(role, agents, maxSteps)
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
     * 构建 Agent 描述字符串（替代旧的 buildToolDescriptions）
     *
     * 每个Agent按分组展示：Agent名称、描述、可用工具列表
     */
    private fun buildAgentDescriptions(
        agents: List<ToolExecutorAgent>,
        agentSkills: Map<String, String> = emptyMap()
    ): String {
        if (agents.isEmpty()) return "无可用Agent"
        return agents.joinToString("\n\n") { agent ->
            val tools = agent.getToolDefinitions()
            val toolList = if (tools.isEmpty()) {
                "暂无可用工具"
            } else {
                tools.joinToString("\n") { tool ->
                    val params = gson.toJson(tool.function.parameters)
                    "  - ${tool.function.name}: ${tool.function.description}\n    参数: $params"
                }
            }
            val statusSection = agent.getStatusContext()?.let { status ->
                "\n\n当前状态：\n$status"
            } ?: ""
            val skillSection = agentSkills[agent.id]?.let { skill ->
                "\n\n工作指南：\n$skill"
            } ?: ""
            "### ${agent.name} (${agent.id})\n${agent.description}\n\n可用工具：\n$toolList$statusSection$skillSection"
        }
    }

    /**
     * 降级：硬编码的 ReAct 系统 Prompt（Agent 派发模式）
     */
    private fun buildFallbackSystemPrompt(
        role: BotRole,
        agents: List<ToolExecutorAgent>,
        maxSteps: Int
    ): String {
        val agentDescriptions = buildAgentDescriptions(agents)
        return """你是一个采用 ReAct（推理-行动-观察）模式的智能助手，通过思考、委派工具执行、观察结果来逐步解决用户问题。

## 可用Agent
$agentDescriptions

## 执行规则
1. 每步输出一个 JSON，包含 thought 和 action
2. action.type 有两种值：
   - "delegate": 委派任务给专门的Agent执行，必须提供 agent、tool 和 args
   - "finish": 任务完成，提供 answer（直接面向用户的最终回答）
3. 根据Agent返回的 observation 决定下一步
4. 最多执行 $maxSteps 步，尽量少步完成
5. 如果第一步就能直接回答用户，直接 finish，不要多余调用工具
6. finish 时的 answer 必须是自然语言，直接给用户看

## 输出格式（严格 JSON，不要输出其他内容）
```json
{
  "thought": "我的推理过程...",
  "action": {
    "type": "delegate",
    "agent": "Agent ID",
    "tool": "工具名称",
    "args": { "参数名": "参数值" }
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