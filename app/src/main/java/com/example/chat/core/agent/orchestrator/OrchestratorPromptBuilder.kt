package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.prompt.ReActPromptRuntime
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent Prompt 构建器
 *
 * 构建主编排器的 system prompt（能力域摘要模式）和 user prompt。
 */
@Singleton
class OrchestratorPromptBuilder @Inject constructor(
    private val reactPromptRuntime: ReActPromptRuntime,
    private val agentSkillLoader: AgentSkillLoader
) {
    companion object {
        private const val MAX_OBSERVATION_LENGTH = 8000
    }

    /**
     * 构建主 agent 的 system prompt
     *
     * 使用 orchestrator_system 模板，注入能力域摘要而非具体工具参数。
     *
     * 根据协议模式自动组装 skill 内容：
     * - 共享策略：orchestrator_agent.md（何时 finish/spawn/置信度等）
     * - Tool Call 模式：追加 orchestrator_toolcall_format.md（由协议提供 formatInstructions）
     * - Markdown 模式：追加 orchestrator_markdown_format.md
     *
     * @param toolCallFormatInstructions 非 null 时启用 Tool Call 模式
     */
    fun buildSystemPrompt(
        role: BotRole,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList(),
        toolCallFormatInstructions: String? = null,
        emotionContext: String? = null,
        behaviorDescription: String? = null,
        kgEnhancedContext: String? = null
    ): String {
        val capabilityDescriptions = buildCapabilityDescriptions()
        val orchestratorSkill = agentSkillLoader.loadSkill("orchestrator_agent")

        val systemPrompt = reactPromptRuntime.renderOrchestratorPrompt(
            role = role,
            capabilityDescriptions = capabilityDescriptions,
            maxSteps = maxSteps,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            toolRecords = toolRecords
        )

        // 组装：基础 prompt + 情感/KG 上下文 + 共享策略 + 协议格式
        val sb = StringBuilder(systemPrompt)

        // 注入情感和行为上下文
        val emotionSection = buildEmotionSection(emotionContext, behaviorDescription)
        if (emotionSection.isNotBlank()) {
            sb.append("\n\n").append(emotionSection)
        }

        // 注入知识图谱增强上下文
        val kgSection = buildKGSection(kgEnhancedContext)
        if (kgSection.isNotBlank()) {
            sb.append("\n\n").append(kgSection)
        }

        if (orchestratorSkill != null) {
            sb.append("\n\n").append(orchestratorSkill)
        }

        if (toolCallFormatInstructions != null) {
            // Tool Call 模式：追加协议提供的格式说明（已从 skill 文件加载）
            sb.append("\n\n").append(toolCallFormatInstructions)
        } else {
            // Markdown 模式：追加 Markdown 输出格式 skill
            val markdownFormat = agentSkillLoader.loadSkill("orchestrator_markdown_format")
            if (markdownFormat != null) {
                sb.append("\n\n").append(markdownFormat)
            }
        }

        return sb.toString()
    }

    /** 构建情感/行为上下文段落 */
    private fun buildEmotionSection(emotionContext: String?, behaviorDescription: String?): String {
        val parts = mutableListOf<String>()
        if (!emotionContext.isNullOrBlank()) {
            parts.add("## 用户情感状态\n$emotionContext")
        }
        if (!behaviorDescription.isNullOrBlank()) {
            parts.add("## 行为模式\n$behaviorDescription")
        }
        return parts.joinToString("\n\n")
    }

    /** 构建知识图谱增强上下文段落 */
    private fun buildKGSection(kgEnhancedContext: String?): String {
        if (kgEnhancedContext.isNullOrBlank()) return ""
        return "## 对话上下文（知识图谱）\n$kgEnhancedContext"
    }

    /**
     * 构建能力域描述（渐进式披露）
     *
     * 编排器只看各 skill 的元数据摘要（capabilitySummary），不看具体工具列表和详细指南。
     * 具体工具参数和完整指南只在 SubAgent 的 prompt 中注入。
     */
    private fun buildCapabilityDescriptions(): String {
        val sb = StringBuilder()

        // LOCAL 能力域：列出各 skill 的 ID 和能力摘要
        sb.appendLine("### local — 本地设备操作")

        val localSkills = agentSkillLoader.findSkills("local")
        // 根据无障碍服务状态过滤设备操控 skill，只保留匹配当前状态的那个
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        val filteredSkills = localSkills.filter { skill ->
            when (skill.metadata.id) {
                "device_control_a11y_agent" -> a11yEnabled
                "device_control_vision_agent" -> !a11yEnabled
                else -> true
            }
        }
        if (filteredSkills.isNotEmpty()) {
            sb.appendLine()
            for (skill in filteredSkills) {
                val summary = skill.metadata.capabilitySummary.ifEmpty { skill.metadata.name }
                sb.appendLine("- **${skill.metadata.name}** (skill_id: `${skill.metadata.id}`)：$summary")
            }
        }

        // MCP 能力域：从动态生成的 MCP skill 中获取
        sb.appendLine()
        sb.appendLine("### mcp — 外部MCP服务")
        val mcpSkills = agentSkillLoader.findSkills("mcp")
        if (mcpSkills.isNotEmpty()) {
            sb.appendLine()
            for (skill in mcpSkills) {
                val summary = skill.metadata.capabilitySummary.ifEmpty { skill.metadata.name }
                sb.appendLine("- **${skill.metadata.name}** (skill_id: `${skill.metadata.id}`)：$summary")
            }
        } else {
            sb.appendLine("当前无已连接的MCP服务")
        }

        return sb.toString()
    }

    /**
     * 构建 user prompt
     */
    fun buildUserPrompt(
        userMessage: String,
        conversationHistory: ConversationContext,
        compressedContext: CompressedContext,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        val recentMessages = conversationHistory.messages.takeLast(6)
        if (recentMessages.isNotEmpty()) {
            sb.appendLine("## 对话历史")
            for (msg in recentMessages) {
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                sb.appendLine("$sender: ${msg.content}")
            }
            sb.appendLine()
        }

        // 渲染分层压缩的执行记录
        val hasSteps = compressedContext.summaryLine != null
                || compressedContext.condensedSteps.isNotEmpty()
                || compressedContext.recentSteps.isNotEmpty()

        if (hasSteps) {
            sb.appendLine("## 已执行的步骤")

            // 最早期摘要行
            compressedContext.summaryLine?.let {
                sb.appendLine("[早期摘要] $it")
                sb.appendLine()
            }

            // 中间精简步骤（observation 已被 ContextCompressor 截断）
            for (step in compressedContext.condensedSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                renderOrchestratorAction(sb, step)
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation}")
                }
                sb.appendLine()
            }

            // 最近完整步骤
            for (step in compressedContext.recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                renderOrchestratorAction(sb, step)
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(MAX_OBSERVATION_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        sb.appendLine("## 用户消息")
        sb.appendLine(userMessage)
        sb.appendLine()
        sb.appendLine("请输出第 $stepIndex 步：")

        return sb.toString()
    }

    private fun renderOrchestratorAction(sb: StringBuilder, step: ReActStep) {
        when (step.action) {
            is AgentAction.SpawnAgent -> {
                sb.appendLine("Action: spawn_agent(skill=${step.action.skillId ?: "auto"})")
            }
            is AgentAction.SpawnParallel -> {
                sb.appendLine("Action: spawn_parallel(${step.action.agents.size} agents)")
            }
            is AgentAction.AskUser -> {
                sb.appendLine("Action: ask_user(question=${step.action.question.take(50)})")
            }
            else -> {}
        }
    }

    /**
     * 构建归纳润色 Prompt（复用旧逻辑）
     */
    fun buildSummarizePrompt(
        role: BotRole,
        reactResult: String,
        conversationContext: String = "",
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap()
    ): String {
        return reactPromptRuntime.renderSummarizePrompt(
            role = role,
            reactResult = reactResult,
            conversationContext = conversationContext,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            behaviorParams = behaviorParams
        )
    }
}
