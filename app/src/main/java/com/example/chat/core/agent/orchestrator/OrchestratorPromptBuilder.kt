package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.AttachedFileInfo
import com.google.gson.internal.LinkedTreeMap
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.infra.file.FileParser
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.prompt.AgentPromptRuntime
import com.example.chat.core.protocol.APIMessage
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
    private val agentPromptRuntime: AgentPromptRuntime,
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
     * 根据协议策略自动组装 skill 内容：
     * - 共享策略：orchestrator_agent.md（何时 finish/spawn/置信度等）
     * - 协议通过 [AgentProtocol] 统一提供格式内容和模板段落
     *
     * @param protocol 当前协议实例，提供 formatOutputSection / promptContribution
     */
    fun buildSystemPrompt(
        role: BotRole,
        maxSteps: Int,
        protocol: AgentProtocol,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList()
    ): String {
        val capabilityDescriptions = buildCapabilityDescriptions()
        val orchestratorSkill = agentSkillLoader.loadSkill("orchestrator_agent")

        // 协议决定模板的 outputFormatSection：
        // Markdown 模式：从 skill 文件动态加载完整格式说明
        // Tool Call 模式：返回空字符串，避免 Markdown 格式指令干扰 function calling
        val outputFormatSection = protocol.formatOutputSection(maxSteps)

        val systemPrompt = agentPromptRuntime.renderOrchestratorPrompt(
            role = role,
            capabilityDescriptions = capabilityDescriptions,
            maxSteps = maxSteps,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            toolRecords = toolRecords,
            outputFormatSection = outputFormatSection
        )

        // 组装：基础 prompt + 共享策略 + 协议格式
        // 情感/KG/长期记忆上下文由润色层（RolePersonalizerResponse）注入，Agent 不负责
        val sb = StringBuilder(systemPrompt)

        if (orchestratorSkill != null) {
            sb.append("\n\n").append(orchestratorSkill)
        }

        val promptContribution = protocol.promptContribution()
        if (promptContribution.isNotBlank()) {
            sb.append("\n\n").append(promptContribution)
        }

        return sb.toString()
    }

    /**
     * 构建能力域描述（渐进式披露）
     *
     * 编排器只看各 skill 的 description 摘要，不看具体工具列表和详细指南。
     * 具体工具参数和完整指南只在 SubAgent 的 prompt 中注入。
     */
    private fun buildCapabilityDescriptions(): String {
        val sb = StringBuilder()
        val localSkills = agentSkillLoader.findSkills("local")
        // 根据无障碍服务状态过滤设备操控 skill，只保留匹配当前状态的那个
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        val filteredSkills = localSkills.filter { skill ->
            when (skill.skillDir) {
                "device_control_a11y" -> a11yEnabled
                "device_control_vision" -> !a11yEnabled
                else -> true
            }
        }
        if (filteredSkills.isNotEmpty()) {
            sb.appendLine()
            for (skill in filteredSkills) {
                val summary = skill.metadata.description.ifEmpty { skill.metadata.name }
                sb.appendLine("- **${skill.metadata.name}** (skill_id: `${skill.skillDir}`)：$summary")
            }
        }
        val mcpSkills = agentSkillLoader.findSkills("mcp")
        if (mcpSkills.isNotEmpty()) {
            sb.appendLine()
            for (skill in mcpSkills) {
                val summary = skill.metadata.description.ifEmpty { skill.metadata.name }
                sb.appendLine("- **${skill.metadata.name}** (skill_id: `${skill.skillDir}`)：$summary")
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
        stepIndex: Int,
        imageFilePaths: List<String> = emptyList(),
        attachedFilePaths: List<AttachedFileInfo> = emptyList()
    ): String {
        val sb = StringBuilder()

        val recentMessages = conversationHistory.messages.takeLast(6)
        if (recentMessages.isNotEmpty()) {
            sb.appendLine("## 对话历史")
            for (msg in recentMessages) {
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                sb.appendLine("$sender: ${msg.content}")

                // 渲染用户消息中的图片信息
                if (msg.sender == Sender.USER) {
                    // 优先渲染表情包信息
                    val emojiStickerName = msg.metadata["emojiStickerName"] as? String
                    if (!emojiStickerName.isNullOrEmpty()) {
                        val emojiDesc = msg.metadata["emojiStickerDescription"] as? String ?: ""
                        @Suppress("UNCHECKED_CAST")
                        val emojiTags = msg.metadata["emojiEmotionTags"] as? List<String> ?: emptyList()
                        sb.appendLine("  [用户发送了表情包: $emojiStickerName - $emojiDesc 情绪标签: ${emojiTags.joinToString("、")}]")
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        val paths = msg.metadata["imageFilePaths"] as? List<String>
                        if (!paths.isNullOrEmpty()) {
                            sb.appendLine("  [用户附带了 ${paths.size} 张图片]")
                        }
                    }

                    val attachedFiles = safeGetAttachedFiles(msg.metadata)
                    if (attachedFiles.isNotEmpty()) {
                        val summary = attachedFiles.joinToString("; ") {
                            "${it.fileName}(${it.fileType.uppercase()}) @ ${it.filePath}"
                        }
                        sb.appendLine("  [用户附带了 ${attachedFiles.size} 个文件: $summary]")
                    }
                }

                // 渲染助手消息中保存的视觉分析结果
                if (msg.sender == Sender.BOT) {
                    @Suppress("UNCHECKED_CAST")
                    val visionResults = msg.metadata["visionAnalysis"] as? List<String>
                    if (!visionResults.isNullOrEmpty()) {
                        sb.appendLine("  [图片分析结果: ${visionResults.joinToString("; ") { it.take(500) }}]")
                    }
                }
            }
            sb.appendLine()
        }

        // 汇总本会话中所有出现过的文件（去重），便于 LLM 跨轮次使用 readFile
        val allHistoricalFiles = conversationHistory.messages
            .filter { it.sender == Sender.USER }
            .flatMap { safeGetAttachedFiles(it.metadata) }
        if (allHistoricalFiles.isNotEmpty()) {
            val deduped = allHistoricalFiles.distinctBy { it.filePath }
            sb.appendLine("## 本会话中已出现过的文件")
            sb.appendLine("以下文件路径在本会话历史上已被用户提供，可随时使用 readFile 工具读取：")
            deduped.forEachIndexed { index, file ->
                val sizeStr = FileParser.formatFileSize(file.fileSize)
                sb.appendLine("${index + 1}. ${file.fileName} (${file.fileType.uppercase()}, $sizeStr) - 路径: ${file.filePath}")
            }
            sb.appendLine()
        }

        // 注入用户附带的图片文件路径，引导 Planner 使用 analyzeImage 工具
        if (imageFilePaths.isNotEmpty()) {
            sb.appendLine("## 用户附带的图片")
            sb.appendLine("用户发送了 ${imageFilePaths.size} 张图片，文件路径如下：")
            imageFilePaths.forEachIndexed { index, path ->
                sb.appendLine("${index + 1}. $path")
            }
            sb.appendLine("请使用 analyzeImage 工具分析这些图片内容后再回答用户问题。")
            sb.appendLine()
        }

        if (attachedFilePaths.isNotEmpty()) {
            sb.appendLine("## 用户附带的文件")
            sb.appendLine("用户发送了 ${attachedFilePaths.size} 个文件，文件信息如下：")
            attachedFilePaths.forEachIndexed { index, file ->
                val sizeStr = FileParser.formatFileSize(file.fileSize)
                sb.appendLine("${index + 1}. ${file.fileName} (${file.fileType.uppercase()}, $sizeStr) - 路径: ${file.filePath}")
            }
            sb.appendLine("请使用 readFile 工具读取这些文件内容后再回答用户问题。")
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

    /**
     * 构建多轮对话的 messages 列表
     *
     * 将对话历史作为独立的 user/assistant message 对注入，
     * 而不是压缩到一个 user message 中。
     *
     * @return 包含 system、历史对话、当前用户消息的完整 messages 列表
     */
    fun buildMessages(
        systemPrompt: String,
        userMessage: String,
        conversationHistory: ConversationContext,
        compressedContext: CompressedContext,
        stepIndex: Int,
        imageFilePaths: List<String> = emptyList(),
        attachedFilePaths: List<AttachedFileInfo> = emptyList(),
        contextWindow: Int = 0,  // 0 表示不启用 token 感知裁剪，兼容旧调用方
        maxOutputTokens: Int = LLMCaller.ORCHESTRATOR_MAX_TOKENS  // 上下文裁剪时预留的输出 token
    ): List<APIMessage> {
        val messages = mutableListOf<APIMessage>()

        // 1. System message
        messages.add(APIMessage(role = "system", content = systemPrompt))

        // 2. 历史对话作为独立的 user/assistant message 对
        val recentMessages = if (contextWindow > 0) {
            ContextWindowGuard.trimToFit(
                messages = conversationHistory.messages,
                tokenEstimator = { ContextWindowGuard.estimateTextTokens(it.content) },
                contextWindow = contextWindow,
                systemPrompt = systemPrompt,
                maxOutputTokens = maxOutputTokens
            )
        } else {
            conversationHistory.messages.takeLast(6)
        }
        for (msg in recentMessages) {
            val role = if (msg.sender == Sender.USER) "user" else "assistant"
            val content = buildString {
                append(msg.content)

                // 渲染用户消息中的图片信息
                if (msg.sender == Sender.USER) {
                    // 优先渲染表情包信息
                    val emojiStickerName = msg.metadata["emojiStickerName"] as? String
                    if (!emojiStickerName.isNullOrEmpty()) {
                        val emojiDesc = msg.metadata["emojiStickerDescription"] as? String ?: ""
                        @Suppress("UNCHECKED_CAST")
                        val emojiTags = msg.metadata["emojiEmotionTags"] as? List<String> ?: emptyList()
                        appendLine()
                        append("[用户发送了表情包: $emojiStickerName - $emojiDesc 情绪标签: ${emojiTags.joinToString("、")}]")
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        val paths = msg.metadata["imageFilePaths"] as? List<String>
                        if (!paths.isNullOrEmpty()) {
                            appendLine()
                            append("[用户附带了 ${paths.size} 张图片]")
                        }
                    }

                    val attachedFiles = safeGetAttachedFiles(msg.metadata)
                    if (attachedFiles.isNotEmpty()) {
                        val summary = attachedFiles.joinToString("; ") {
                            "${it.fileName}(${it.fileType.uppercase()}) @ ${it.filePath}"
                        }
                        appendLine()
                        append("[用户附带了 ${attachedFiles.size} 个文件: $summary]")
                    }
                }

                // 渲染助手消息中保存的视觉分析结果
                if (msg.sender == Sender.BOT) {
                    @Suppress("UNCHECKED_CAST")
                    val visionResults = msg.metadata["visionAnalysis"] as? List<String>
                    if (!visionResults.isNullOrEmpty()) {
                        appendLine()
                        append("[图片分析结果: ${visionResults.joinToString("; ") { it.take(500) }}]")
                    }
                }
            }
            messages.add(APIMessage(role = role, content = content.trim()))
        }

        // 3. 当前用户消息（附带上下文信息）
        val currentUserContent = buildString {
            // 汇总本会话中所有出现过的文件（去重）
            val allHistoricalFiles = conversationHistory.messages
                .filter { it.sender == Sender.USER }
                .flatMap { safeGetAttachedFiles(it.metadata) }
            if (allHistoricalFiles.isNotEmpty()) {
                val deduped = allHistoricalFiles.distinctBy { it.filePath }
                appendLine("## 本会话中已出现过的文件")
                appendLine("以下文件路径在本会话历史上已被用户提供，可随时使用 readFile 工具读取：")
                deduped.forEachIndexed { index, file ->
                    val sizeStr = FileParser.formatFileSize(file.fileSize)
                    appendLine("${index + 1}. ${file.fileName} (${file.fileType.uppercase()}, $sizeStr) - 路径: ${file.filePath}")
                }
                appendLine()
            }

            // 注入用户附带的图片文件路径
            if (imageFilePaths.isNotEmpty()) {
                appendLine("## 用户附带的图片")
                appendLine("用户发送了 ${imageFilePaths.size} 张图片，文件路径如下：")
                imageFilePaths.forEachIndexed { index, path ->
                    appendLine("${index + 1}. $path")
                }
                appendLine("请使用 analyzeImage 工具分析这些图片内容后再回答用户问题。")
                appendLine()
            }

            // 注入用户附带的文件
            if (attachedFilePaths.isNotEmpty()) {
                appendLine("## 用户附带的文件")
                appendLine("用户发送了 ${attachedFilePaths.size} 个文件，文件信息如下：")
                attachedFilePaths.forEachIndexed { index, file ->
                    val sizeStr = FileParser.formatFileSize(file.fileSize)
                    appendLine("${index + 1}. ${file.fileName} (${file.fileType.uppercase()}, $sizeStr) - 路径: ${file.filePath}")
                }
                appendLine("请使用 readFile 工具读取这些文件内容后再回答用户问题。")
                appendLine()
            }

            // 渲染分层压缩的执行记录
            val hasSteps = compressedContext.summaryLine != null
                    || compressedContext.condensedSteps.isNotEmpty()
                    || compressedContext.recentSteps.isNotEmpty()

            if (hasSteps) {
                appendLine("## 已执行的步骤")

                compressedContext.summaryLine?.let {
                    appendLine("[早期摘要] $it")
                    appendLine()
                }

                for (step in compressedContext.condensedSteps) {
                    appendLine("### Step ${step.index}")
                    appendLine("Thought: ${step.thought}")
                    renderOrchestratorActionTo(this, step)
                    if (step.observation != null) {
                        appendLine("Observation: ${step.observation}")
                    }
                    appendLine()
                }

                for (step in compressedContext.recentSteps) {
                    appendLine("### Step ${step.index}")
                    appendLine("Thought: ${step.thought}")
                    renderOrchestratorActionTo(this, step)
                    if (step.observation != null) {
                        appendLine("Observation: ${step.observation.take(MAX_OBSERVATION_LENGTH)}")
                    }
                    appendLine()
                }
            }

            appendLine("## 用户消息")
            appendLine(userMessage)
            appendLine()
            appendLine("请输出第 $stepIndex 步：")
        }
        messages.add(APIMessage(role = "user", content = currentUserContent))

        return messages
    }

    /**
     * 渲染编排器动作到 StringBuilder（辅助方法）
     */
    private fun renderOrchestratorActionTo(sb: StringBuilder, step: ReActStep) {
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
     *
     * @param skipStyleGuidance 工具结果场景下传 true，避免"按真实人聊天"一类指令
     *   推动模型重写结构化块。详见 AgentPromptRuntime.renderSummarizePrompt。
     */
    fun buildSummarizePrompt(
        role: BotRole,
        reactResult: String,
        conversationContext: String = "",
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap(),
        skipStyleGuidance: Boolean = false
    ): String {
        return agentPromptRuntime.renderSummarizePrompt(
            role = role,
            reactResult = reactResult,
            conversationContext = conversationContext,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            behaviorParams = behaviorParams,
            skipStyleGuidance = skipStyleGuidance
        )
    }

    /**
     * 安全地从 metadata 中获取 AttachedFileInfo 列表
     *
     * Gson 反序列化 Map<String, Any> 时，嵌套对象会变成 LinkedTreeMap 而非原始类型。
     * 由于 Kotlin 泛型擦除，as? List<AttachedFileInfo> 运行时只检查 List<*>,
     * 不会检查元素类型，导致转换"成功"但实际元素是 LinkedTreeMap，
     * 后续访问属性时抛出 ClassCastException。
     */
    private fun safeGetAttachedFiles(metadata: Map<String, Any>, key: String = "attachedFilePaths"): List<AttachedFileInfo> {
        val raw = metadata[key] as? List<*> ?: return emptyList()
        return raw.mapNotNull { item ->
            when (item) {
                is AttachedFileInfo -> item
                is LinkedTreeMap<*, *> -> try {
                    AttachedFileInfo(
                        filePath = item["filePath"] as? String ?: return@mapNotNull null,
                        fileName = item["fileName"] as? String ?: return@mapNotNull null,
                        fileType = item["fileType"] as? String ?: return@mapNotNull null,
                        fileSize = (item["fileSize"] as? Number)?.toLong() ?: 0L
                    )
                } catch (_: Exception) { null }
                else -> null
            }
        }
    }
}
