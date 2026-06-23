package com.example.chat.core.agent.planner

import android.util.Log
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.prompt.EphemeralLayerInjector
import com.example.chat.core.agent.prompt.SystemPromptAssembler
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.agent.skill.SkillInjector
import com.example.chat.core.agent.skill.SkillRegistry
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.tool.DelegateTasksScheduler
import com.example.chat.core.agent.tool.ToolDispatcher
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.agent.tool.artifact.ToolInterceptorChain
import com.example.chat.core.agent.tool.builtin.BuiltinToolDefinitions
import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Planner-First 单循环引擎（Hermes 风格 ReAct）。
 *
 * - **没有 plan-then-execute 两阶段**：每轮 LLM 自己决定下一步（finish / 工具 / delegate / ask_user）
 * - **没有 SubAgent 包装**：所有工具直接由 PlannerRunner 持有的 ToolDispatcher 执行
 * - **没有 submit_execution_plan 截断重试**：单工具调用截断 LLM 自然会重试
 *
 * 阶段 B.1（骨架版）：
 * - LLM ↔ tools 循环跑通，能完成「闲聊 / 单工具调用 / finish」三种基本场景
 * - 工具白名单 = 全量 LocalTool + MCP + 内建 (finish/ask_user/delegate_tasks)
 * - 暂不接入：lazy skill body 注入 / delegate_tasks / FailureDetector / HumanAssist / ContextSnapshot
 *
 * 后续阶段：
 * - C: lazy SKILL.md body + delegate_tasks
 * - D: FailureDetector + ContinuationManager + replan
 * - E: AgentChatCoordinator 接入（替换 OrchestratorAgent.run）
 * - G-I: ContextSnapshot + SystemPromptAssembler 取代 PlannerPromptBuilder
 */
@Singleton
class PlannerRunner @Inject constructor(
    private val llmCaller: LLMCaller,
    private val toolRegistry: ToolRegistry,
    private val skillRegistry: SkillRegistry,
    private val toolDispatcher: ToolDispatcher,
    private val toolInterceptorChain: ToolInterceptorChain,
    private val systemPromptAssembler: SystemPromptAssembler,
    private val ephemeralLayerInjector: EphemeralLayerInjector,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "PlannerRunner"
        private const val FLOW_TAG = "AgentFlow"

        /** 同一 finish call_id 的 placeholder（finish 不需要 tool_response 配对）*/
        private const val FINISH_FAKE_CALL_ID_PREFIX = "finish_"
    }

    private val promptBuilder = PlannerPromptBuilder()
    private val skillInjector = SkillInjector()
    private val delegateScheduler = DelegateTasksScheduler()

    /**
     * 单轮对话主入口。
     *
     * @param input 用户消息 + 角色 + 会话上下文（multimodal 等）
     * @param config 终止策略 / token 预算等
     * @param messageId 当前 LLM 调用关联的消息 ID（供 tracer / 日志）
     * @param skillScope 会话级 skill 可见范围，默认全开
     * @param snapshot 完整上下文快照；当非 null 时启用 Hermes 10 层 prompt assembly +
     *                ephemeral 层注入；为 null 时走最小骨架路径（PlannerPromptBuilder）
     * @return [AgentOutput] 含最终回复、工具调用记录、token 统计
     */
    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        messageId: String? = null,
        skillScope: SkillScope = SkillScope.ALL,
        snapshot: ContextSnapshot? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        val agentStartedAt = System.currentTimeMillis()
        val state = PlannerLoopState()
        val maxIterations = config.terminationPolicy.maxSteps

        // 1. 获取全量工具名（用于 skill body 扫描）
        val allToolNames = toolRegistry.getAllToolDefinitions().map { it.function.name }.toSet()

        // 2. 列出可见 skill（传入 allToolNames 以扫描 body 中的工具引用）
        val skills = skillRegistry.listActive(skillScope, allToolNames)

        // 3. 分层构建工具白名单（two-tier: always-inject + skill-scoped）
        var tools = buildToolDefinitions(skills, state)

        // 3. 构建 system prompt
        val systemPrompt = if (snapshot != null) {
            systemPromptAssembler.assemble(snapshot, skills)
        } else {
            promptBuilder.build(
                roleName = input.role.name,
                rolePromptTemplate = input.role.promptTemplate,
                skills = skills
            )
        }

        // 2. 构建 user message：ephemeral 层注入（如果有 snapshot）
        val userContent = if (snapshot != null) {
            ephemeralLayerInjector.inject(input.userMessage, snapshot)
        } else {
            input.userMessage
        }

        state.messages.add(APIMessage(role = "system", content = systemPrompt))
        state.messages.add(APIMessage(role = "user", content = userContent))

        Log.i(FLOW_TAG, "══════ PLANNER START ══════ session=${input.sessionId} maxIter=$maxIterations tools=${tools.size} skills=${skills.size}")

        // 3. 主循环
        while (state.iterationCount < maxIterations) {
            currentCoroutineContext().ensureActive()
            state.iterationCount++

            val llmResult = llmCaller.callWithMessages(
                messages = state.messages,
                tools = tools,
                maxTokens = LLMCaller.ORCHESTRATOR_MAX_TOKENS,
                callerTag = "planner",
                messageId = messageId
            )

            if (llmResult == null) {
                Log.w(FLOW_TAG, "planner.llm_null iter=${state.iterationCount}")
                return@withContext buildFallbackOutput(
                    state,
                    agentStartedAt,
                    "抱歉，模型暂时无响应，请稍后重试。",
                    input
                )
            }

            state.totalTokensUsed += llmResult.tokensUsed
            state.maxPromptTokens = maxOf(state.maxPromptTokens, llmResult.promptTokens)

            val toolCalls = llmResult.toolCalls
            // 情况 A：LLM 直接返回文本（无工具调用）→ 当作 finish 处理
            if (toolCalls.isNullOrEmpty()) {
                val answer = llmResult.content.trim().ifEmpty { "（无回复内容）" }
                Log.i(FLOW_TAG, "planner.text_finish iter=${state.iterationCount} len=${answer.length}")
                return@withContext buildOutput(state, agentStartedAt, answer, input, isFastPath = true)
            }

            // 情况 B：LLM 返回工具调用 → 逐个 dispatch
            state.messages.add(APIMessage(
                role = "assistant",
                content = llmResult.content,
                toolCalls = toolCalls
            ))

            var finishedAnswer: String? = null
            for (toolCall in toolCalls) {
                currentCoroutineContext().ensureActive()
                val toolName = toolCall.function.name
                val toolArgsJson = toolCall.function.arguments

                // === 灵动岛 / UI 进度通知：工具开始执行 ===
                toolExecutionCallback?.onToolStart(toolName, toolArgsJson, serverId = null)

                val dispatchStartMs = System.currentTimeMillis()
                val dispatchResult = toolDispatcher.dispatch(toolCall, input.sessionId)
                when (dispatchResult) {
                    is ToolDispatcher.DispatchResult.BuiltinIntercepted -> {
                        when (dispatchResult.name) {
                            BuiltinToolNames.FINISH -> {
                                finishedAnswer = parseFinishAnswer(dispatchResult.argumentsJson)
                                appendToolResponse(state, toolCall, "ok")
                                // === 灵动岛：finish 完成（不显示为工具卡片） ===
                            }
                            BuiltinToolNames.ASK_USER -> {
                                val question = parseAskUserQuestion(dispatchResult.argumentsJson)
                                finishedAnswer = question
                                appendToolResponse(state, toolCall, "（已向用户提问，等待回复）")
                                toolExecutionCallback?.onToolResult(BuiltinToolNames.ASK_USER, question, isError = false, serverId = null, invokeResult = null)
                            }
                            BuiltinToolNames.DELEGATE_TASKS -> {
                                val summary = executeDelegateTasks(
                                    argsJson = dispatchResult.argumentsJson,
                                    input = input,
                                    config = config,
                                    messageId = messageId,
                                    parentSkillScope = skillScope,
                                    state = state
                                )
                                appendToolResponse(state, toolCall, summary)
                                val hasError = summary.contains("失败")
                                toolExecutionCallback?.onToolResult(BuiltinToolNames.DELEGATE_TASKS, summary, isError = hasError, serverId = null, invokeResult = null)
                            }
                            BuiltinToolNames.LOAD_SKILL -> {
                                // Hermes skill_view 风格：LLM 显式调用 load_skill 激活一个 skill
                                // FIFO 策略：同一时刻只有一个 skill 的完整信息在上下文中
                                val skillId = parseLoadSkillId(dispatchResult.argumentsJson)
                                val skillDef = skillRegistry.findById(skillId, allToolNames)
                                if (skillDef != null) {
                                    val isNew = state.activateSkill(skillId)
                                    // 注入 SKILL.md body（新 skill 或切换 skill 时才注入）
                                    if (isNew) {
                                        skillInjector.buildInjectionMessage(skillDef)
                                            ?.let { state.messages.add(it) }
                                    }
                                    // FIFO 驱逐旧 + 注入新 tools
                                    state.activeSkillTools.addAll(skillDef.tools)
                                    tools = buildToolDefinitions(skills, state)
                                    val msg = if (isNew) "已加载技能「${skillDef.name}」" else "已激活技能「${skillDef.name}」"
                                    appendToolResponse(state, toolCall, msg)
                                    toolExecutionCallback?.onToolResult(BuiltinToolNames.LOAD_SKILL, msg, isError = false, serverId = null, invokeResult = null)
                                } else {
                                    val err = "技能「$skillId」不存在或已被禁用"
                                    appendToolResponse(state, toolCall, err)
                                    toolExecutionCallback?.onToolResult(BuiltinToolNames.LOAD_SKILL, err, isError = true, serverId = null, invokeResult = null)
                                }
                            }
                        }
                    }
                    is ToolDispatcher.DispatchResult.ToolResult -> {
                        val result = dispatchResult.result

                        val record = ToolCallRecord(
                            sequence = state.toolCallHistory.size + 1,
                            toolCallId = toolCall.id,
                            toolName = dispatchResult.toolName,
                            toolArgs = parseArgsForRecord(toolCall.function.arguments),
                            skillId = null,
                            thought = llmResult.content,
                            observation = result.text,
                            success = !result.isError,
                            durationMs = System.currentTimeMillis() - dispatchStartMs,
                            startedAt = dispatchStartMs,
                            partialOutputs = result.structured
                        )
                        state.toolCallHistory.add(record)
                        if (!result.isError) state.consecutiveFailureCount = 0
                        else state.consecutiveFailureCount++

                        appendToolResponse(state, toolCall, result.text)

                        // === 拦截器链：把 tool 结果转为 UI artifact（文件卡片 / MCP App / 图片）===
                        // 解耦自旧 AgentChatCoordinator 内嵌的 if-else 逻辑，新增 artifact 类型只需加一个拦截器
                        toolInterceptorChain.interceptAll(
                            toolName = dispatchResult.toolName,
                            args = parseArgsForRecord(toolCall.function.arguments),
                            result = result
                        )

                        // === 灵动岛 / UI 进度通知：工具执行结果 ===
                        val serverId = result.serverId
                        toolExecutionCallback?.onToolResult(
                            toolName = dispatchResult.toolName,
                            result = result.text,
                            isError = result.isError,
                            serverId = serverId,
                            invokeResult = result.invokeResult
                        )
                        // === 灵动岛 / UI 进度通知：文件创建等 extra 数据 ===
                        if (!result.extra.isNullOrEmpty()) {
                            toolExecutionCallback?.onToolExtra(dispatchResult.toolName, result.extra)
                        }
                    }
                }

                if (finishedAnswer != null) break
            }

            // 本轮加载了 skill body 后，把对应 extra tools 注入到下一轮的 tools 参数
            if (state.activeSkillTools.isNotEmpty()) {
                tools = buildToolDefinitions(skills, state)
            }

            if (finishedAnswer != null) {
                Log.i(FLOW_TAG, "planner.finish iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
                return@withContext buildOutput(state, agentStartedAt, finishedAnswer, input)
            }
        }

        // 达到最大迭代数 → fallback
        Log.w(FLOW_TAG, "planner.max_iter iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
        buildFallbackOutput(
            state,
            agentStartedAt,
            "任务执行步数超出限制，请缩小范围或分步进行。",
            input
        )
    }

    // ───────────────────────── helpers ─────────────────────────

    /**
     * 解析 delegate_tasks 元工具参数，按 Kahn 拓扑分层并行执行子任务，
     * 把所有子任务的 summary 聚合成单条 tool_response 返回给主循环。
     *
     * 每个子任务执行 = 嵌套一次 `run(...)`，共享 LLMCaller / ToolRegistry / SkillRegistry / Dispatcher。
     * 子任务的 ContextSnapshot 隔离（不复用父任务的 message history）。
     */
    private suspend fun executeDelegateTasks(
        argsJson: String,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope,
        state: PlannerLoopState
    ): String {
        val tasks = parseDelegateTasks(argsJson)
        if (tasks.isEmpty()) return "[delegate_tasks 调用为空，跳过执行]"

        Log.i(FLOW_TAG, "delegate.start count=${tasks.size}")
        val outcomes = try {
            delegateScheduler.execute(tasks) { task, upstreams ->
                executeSingleDelegated(
                    task = task,
                    upstreams = upstreams,
                    input = input,
                    config = config,
                    messageId = messageId,
                    parentSkillScope = parentSkillScope
                )
            }
        } catch (e: IllegalArgumentException) {
            Log.w(FLOW_TAG, "delegate.invalid_dag: ${e.message}")
            return "[delegate_tasks 拓扑错误：${e.message}]"
        }

        // 累加 tokens
        val tokensFromDelegates = outcomes.sumOf { it.tokensUsed }
        state.totalTokensUsed += tokensFromDelegates

        // 聚合 summary
        return buildString(capacity = 1024) {
            appendLine("delegate_tasks 执行结果：")
            outcomes.forEach { o ->
                val status = if (o.success) "✓" else "✗"
                appendLine("- [$status] ${o.id}: ${o.summary.take(400)}")
            }
        }
    }

    private suspend fun executeSingleDelegated(
        task: DelegateTasksScheduler.Task,
        upstreams: Map<String, DelegateTasksScheduler.TaskOutcome>,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope
    ): DelegateTasksScheduler.TaskOutcome {
        // 拼接 prompt：原始 prompt + 上游产出
        val effectivePrompt = if (upstreams.isEmpty()) {
            task.prompt
        } else buildString {
            appendLine("## 上游任务产出")
            upstreams.forEach { (id, o) -> appendLine("- $id: ${o.summary.take(500)}") }
            appendLine()
            appendLine("## 你的任务")
            append(task.prompt)
        }

        val subInput = input.copy(userMessage = effectivePrompt)
        val subScope = if (task.skillId != null) {
            SkillScope.only(task.skillId)
        } else parentSkillScope

        val output = run(subInput, config, messageId, subScope, snapshot = null)
        return DelegateTasksScheduler.TaskOutcome(
            id = task.id,
            summary = output.finalAnswer,
            success = true,
            tokensUsed = output.totalTokensUsed
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseDelegateTasks(argsJson: String): List<DelegateTasksScheduler.Task> {
        if (argsJson.isBlank()) return emptyList()
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            val rawArray = obj.getAsJsonArray("tasks") ?: return emptyList()
            rawArray.mapNotNull { el ->
                val o = el.asJsonObject
                val id = o.get("id")?.asString?.trim().orEmpty()
                val prompt = o.get("prompt")?.asString?.trim().orEmpty()
                if (id.isEmpty() || prompt.isEmpty()) return@mapNotNull null
                val skillId = o.get("skill_id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                val dependsOn = o.getAsJsonArray("depends_on")?.mapNotNull { it.asString } ?: emptyList()
                DelegateTasksScheduler.Task(
                    id = id,
                    prompt = prompt,
                    skillId = skillId,
                    dependsOn = dependsOn
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse delegate_tasks args: ${e.message}")
            emptyList()
        }
    }

    /**
     * 分层构建工具列表（two-tier injection）。
     *
     * Tier 1: always-inject 基础工具（[ToolRegistry.ALWAYS_INJECT_TOOLS]）。
     * Tier 2: skill-scoped 工具（从已激活 skill 的 [SkillDefinition.tools] 聚合）。
     * Tier 3: 内建元工具（finish / ask_user / delegate_tasks）。
     *
     * 在每轮 LLM 调用前调用，以保证新加载的 skill 的工具能被追加。
     */
    private fun buildToolDefinitions(
        skills: List<SkillDefinition>,
        state: PlannerLoopState
    ): List<ToolDefinition> {
        val base = toolRegistry.getBaseToolDefinitions()
        // 仅通过 load_skill 显式激活的 skill 才注入其 tools
        val skillTools = toolRegistry.getToolDefinitionsByNames(state.activeSkillTools)
        return (base + skillTools).distinctBy { it.function.name } + BuiltinToolDefinitions.all
    }

    private fun appendToolResponse(state: PlannerLoopState, toolCall: ToolCall, text: String) {
        state.messages.add(APIMessage(
            role = "tool",
            content = text,
            toolCallId = toolCall.id
        ))
    }

    private fun parseFinishAnswer(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("answer")?.asString?.trim().orEmpty().ifEmpty { "（任务完成）" }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse finish.answer: ${e.message}")
            "（任务完成）"
        }
    }

    private fun parseAskUserQuestion(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("question")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    private fun parseLoadSkillId(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("skill_id")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseArgsForRecord(argsJson: String): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()
        return try {
            gson.fromJson(argsJson, Map::class.java) as? Map<String, Any?> ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun buildOutput(
        state: PlannerLoopState,
        agentStartedAt: Long,
        answer: String,
        input: AgentInput,
        isFastPath: Boolean = false
    ): AgentOutput {
        val toolCalls = state.toolCallHistory.map { record ->
            ResponseToolCall(
                id = record.toolCallId,
                name = record.toolName,
                arguments = gson.toJson(record.toolArgs),
                result = record.observation,
                isSuccess = record.success
            )
        }
        return AgentOutput(
            finalAnswer = answer,
            toolCalls = toolCalls,
            totalTokensUsed = state.totalTokensUsed,
            plannerTokensUsed = state.totalTokensUsed,
            executorTokensUsed = 0,
            contextPromptTokens = state.maxPromptTokens,
            isFastPath = isFastPath,
            question = input.userMessage,
            startedAt = agentStartedAt
        )
    }

    private fun buildFallbackOutput(
        state: PlannerLoopState,
        agentStartedAt: Long,
        answer: String,
        input: AgentInput
    ): AgentOutput = buildOutput(state, agentStartedAt, answer, input)
}
