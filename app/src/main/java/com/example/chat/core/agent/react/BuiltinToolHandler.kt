package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.agent.skill.SkillInjector
import com.example.chat.core.agent.skill.SkillRegistry
import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.response.ResponseGenerator
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 内建工具处理器（Hermes 风格拆分）。
 *
 * 处理被 [ToolDispatcher] 拦截的内建元工具：
 * - `finish`：终止循环，返回 finalAnswer
 * - `ask_user`：向用户请求澄清
 * - `delegate_tasks`：并行/依赖编排子任务
 * - `load_skill`：激活 skill 并注入 body + tools
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 * 处理结果通过 [BuiltinHandleResult] 返回给调用方，由调用方决定循环走向。
 */
@Singleton
class BuiltinToolHandler @Inject constructor(
    private val skillRegistry: SkillRegistry,
    private val delegateTaskExecutor: DelegateTaskExecutor,
    private val observationSanitizer: ObservationSanitizer,
    private val loopGuardrail: LoopGuardrail,
    private val agentConfigLoader: AgentConfigLoader,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        private const val FLOW_TAG = "AgentFlow"
    }

    /** SkillInjector 无状态，直接实例化（与旧 ReactRunner 一致） */
    private val skillInjector = SkillInjector()

    /**
     * 内建工具处理结果。
     *
     * [finishedAnswer] 非 null 时表示循环应终止并返回该答案。
     * [pendingSkillInjection] 非 null 时表示需要延迟注入 skill body 消息。
     */
    data class BuiltinHandleResult(
        val finishedAnswer: String? = null,
        val pendingSkillInjection: APIMessage? = null,
        val shouldRebuildTools: Boolean = false
    )

    /**
     * 处理单个内建工具调用。
     *
     * @param builtinName 内建工具名称
     * @param argumentsJson 工具参数 JSON
     * @param toolCall 原始 ToolCall（用于 appendToolResponse）
     * @param state 当前循环状态
     * @param input 当前 AgentInput
     * @param config 当前 AgentConfig
     * @param messageId 当前消息 ID
     * @param skillScope 当前 skill 可见范围
     * @param snapshot 当前上下文快照
     * @param allToolNames 全量工具名集合
     * @param skills 全量 skill 列表
     * @param toolExecutionCallback UI 进度回调
     * @param runnerRun ReactRunner.run 方法引用（delegate_tasks 需要）
     */
    suspend fun handle(
        builtinName: String,
        argumentsJson: String,
        toolCall: ToolCall,
        state: ReactLoopState,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        skillScope: com.example.chat.core.agent.skill.SkillScope,
        snapshot: ContextSnapshot,
        allToolNames: Set<String>,
        skills: List<SkillDefinition>,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        depth: Int = 0,
        runnerRun: suspend (AgentInput, AgentConfig, String?, com.example.chat.core.agent.skill.SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> com.example.chat.core.agent.model.AgentOutput
    ): BuiltinHandleResult {
        return when (builtinName) {
            BuiltinToolNames.FINISH -> handleFinish(argumentsJson, toolCall, state)
            BuiltinToolNames.ASK_USER -> handleAskUser(argumentsJson, toolCall, state, input, toolExecutionCallback)
            BuiltinToolNames.DELEGATE_TASKS -> handleDelegateTasks(
                argumentsJson, toolCall, state, input, config, messageId,
                skillScope, snapshot, toolExecutionCallback, depth, runnerRun
            )
            BuiltinToolNames.LOAD_SKILL -> handleLoadSkill(
                argumentsJson, toolCall, state, allToolNames, skills, toolExecutionCallback
            )
            else -> BuiltinHandleResult()
        }
    }

    // ─── finish ───

    /**
     * 处理 finish 工具调用。
     *
     * ✅ P0 修复：不再调用 [appendToolResponse]，避免在 state.messages 中添加
     * `tool(content="ok")` 消息。原因：
     * 1. short_term_memory 中已持久化 bot 回复（即 finalAnswer 文本）
     * 2. 下次会话 [com.example.chat.core.agent.react.ReactContextManager.buildHistoryMessages]
     *    会从 slidingWindowMemory 注入历史 assistant 消息
     * 3. 若 state.messages 中还保留 `assistant(tool_calls=[finish(answer=xxx)])` +
     *    `tool(content="ok")`，LLM 上下文会出现 finalAnswer 文本的多次重复注入。
     *
     * 真正的清理（删除 assistant(tool_calls) 消息 + 跳过 JSONL 持久化）由
     * [com.example.chat.core.agent.react.ReactRunner] 在 `finishedAnswer != null`
     * 时统一执行，避免破坏 LLM 协议（assistant(tool_calls) 后面必须跟 tool 消息）。
     */
    private fun handleFinish(
        argumentsJson: String,
        toolCall: ToolCall,
        state: ReactLoopState
    ): BuiltinHandleResult {
        val finishedAnswer = loopGuardrail.parseFinishAnswer(argumentsJson)
        return BuiltinHandleResult(finishedAnswer = finishedAnswer)
    }

    // ─── ask_user ───

    private suspend fun handleAskUser(
        argumentsJson: String,
        toolCall: ToolCall,
        state: ReactLoopState,
        input: AgentInput,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): BuiltinHandleResult {
        val question = loopGuardrail.parseAskUserQuestion(argumentsJson)
        if (question.isNotBlank()) {
            // 超时从 AgentConfigLoader.effectiveAskUserTimeoutMs 动态获取，用户设置页修改后立即生效
            val timeoutMs = agentConfigLoader.effectiveAskUserTimeoutMs(preferencesStorage)
            val userReply = HumanAssistManager.askUser(
                sessionId = input.sessionId,
                reason = AskUserReason.AGENT_ASK,
                question = question,
                timeoutMs = timeoutMs
            )
            if (userReply != null) {
                appendToolResponse(state, toolCall, "用户回复：$userReply")
                toolExecutionCallback?.onToolResult(
                    toolCall.id, BuiltinToolNames.ASK_USER, userReply,
                    isError = false, serverId = null, invokeResult = null
                )
            } else {
                appendToolResponse(state, toolCall, "（等待用户回复超时）")
                return BuiltinHandleResult(finishedAnswer = "等待用户回复超时，任务已暂停。")
            }
        } else {
            appendToolResponse(state, toolCall, "（问题为空）")
            return BuiltinHandleResult(finishedAnswer = "（问题为空）")
        }
        return BuiltinHandleResult()
    }

    // ─── delegate_tasks ───

    private suspend fun handleDelegateTasks(
        argumentsJson: String,
        toolCall: ToolCall,
        state: ReactLoopState,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        skillScope: com.example.chat.core.agent.skill.SkillScope,
        snapshot: ContextSnapshot,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        depth: Int,
        runnerRun: suspend (AgentInput, AgentConfig, String?, com.example.chat.core.agent.skill.SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> com.example.chat.core.agent.model.AgentOutput
    ): BuiltinHandleResult {
        val summary = delegateTaskExecutor.execute(
            argsJson = argumentsJson,
            input = input,
            config = config,
            messageId = messageId,
            parentSkillScope = skillScope,
            parentSnapshot = snapshot,
            state = state,
            parentDepth = depth,
            runnerRun = runnerRun,
            toolExecutionCallback = toolExecutionCallback
        )
        val sanitizedSummary = observationSanitizer.sanitize(BuiltinToolNames.DELEGATE_TASKS, summary)
        appendToolResponse(state, toolCall, sanitizedSummary)
        val hasError = summary.contains("失败") || summary.contains("✗")
        toolExecutionCallback?.onToolResult(
            toolCall.id, BuiltinToolNames.DELEGATE_TASKS, summary,
            isError = hasError, serverId = null, invokeResult = null
        )
        return BuiltinHandleResult()
    }

    // ─── load_skill ───

    private fun handleLoadSkill(
        argumentsJson: String,
        toolCall: ToolCall,
        state: ReactLoopState,
        allToolNames: Set<String>,
        skills: List<SkillDefinition>,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): BuiltinHandleResult {
        val skillId = loopGuardrail.parseLoadSkillId(argumentsJson)
        val skillDef = skillRegistry.findById(skillId, allToolNames)
        if (skillDef != null) {
            val isNew = state.activateSkill(skillId, skillDef.scripts)
            // FIFO 驱逐旧 + 注入新 tools
            state.activeSkillTools.addAll(skillDef.tools)
            val msg = if (isNew) "已加载技能「${skillDef.name}」" else "已激活技能「${skillDef.name}」"
            appendToolResponse(state, toolCall, msg)
            toolExecutionCallback?.onToolResult(
                toolCall.id, BuiltinToolNames.LOAD_SKILL, msg,
                isError = false, serverId = null, invokeResult = null
            )
            // 新 skill 需要注入 body（延迟到所有 tool result 之后）
            val pendingInjection = if (isNew) {
                buildSkillBodyInjection(skillDef)
            } else null
            return BuiltinHandleResult(
                pendingSkillInjection = pendingInjection,
                shouldRebuildTools = true
            )
        } else {
            val err = "技能「$skillId」不存在或已被禁用"
            appendToolResponse(state, toolCall, err)
            toolExecutionCallback?.onToolResult(
                toolCall.id, BuiltinToolNames.LOAD_SKILL, err,
                isError = true, serverId = null, invokeResult = null
            )
            return BuiltinHandleResult()
        }
    }

    /**
     * 构建 skill body 注入消息（P0 协议安全：必须延迟注入，不能直接 add）。
     *
     * 为什么不能直接 add：MiniMax / OpenAI 协议要求 assistant(tool_calls=...) 之后
     * 必须紧邻对应 toolCallId 的 tool 消息，中间不能有 user/system。
     * 违反会触发 HTTP 400: tool call result does not follow tool call (2013)。
     */
    private fun buildSkillBodyInjection(skillDef: SkillDefinition): APIMessage? {
        return skillInjector.buildInjectionMessage(
            skill = skillDef,
            maxSkillBodyChars = agentConfigLoader.effectiveReflectorConfig(preferencesStorage).maxSkillBodyChars,
        )
    }

    /**
     * 追加 tool 响应消息到 state。
     */
    private fun appendToolResponse(state: ReactLoopState, toolCall: ToolCall, text: String) {
        state.messages.add(APIMessage(
            role = "tool",
            content = text,
            toolCallId = toolCall.id
        ))
    }
}
