package com.example.chat.core.agent.prompt

import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 系统提示词组装器（Hermes 10 层 prompt assembly）。
 *
 * 组装顺序（对齐 Hermes prompt_builder.py 的层级，针对本项目调整）：
 * 1. 角色身份 + 性格散文 + 说话方式（来自 [PersonaProseRenderer]）
 * 2. 当前心情快照（来自 [BehaviorExecutionEngine.buildBehaviorPrompt]，冻结）
 * 3. 关系画像 + 用户偏好（来自 PersonalityProfile.currentRelationship，冻结）
 * 4. 长期记忆（memoryFragments + agentMemoryContent，冻结快照）
 * 5. Skill 索引（`<available_skills>` 段，仅含 name + description）
 * 6. 工具感知行为指导（统一身份重框，取代旧 ToolResultStrategy 的反 helper 腔）
 * 7. 时间 / 位置 / 设备状态（无障碍服务）
 *
 * 工具白名单（layer 10）走 LLM API `tools` 参数，不进 system prompt 文本。
 *
 * 设计原则：
 * - 整段 system prompt 在单次对话内**不变**，保证 prompt caching 命中
 * - BotEmotionState 用快照值；同轮内即使工具调用让心情更新也不重建 prompt
 * - 当轮即时信号（user emotion / crisis）走 [EphemeralLayerInjector] 注入到 user message
 */
@Singleton
class SystemPromptAssembler @Inject constructor(
    private val behaviorExecutionEngine: BehaviorExecutionEngine
) {
    companion object {
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")
        private val WEEKDAY_FORMATTER = DateTimeFormatter.ofPattern("EEEE")
        private const val MAX_PROMPT_CAPACITY = 16_384
    }

    private val proseRenderer = PersonaProseRenderer()

    /**
     * 组装 system prompt。
     *
     * @param snapshot 单轮对话的完整上下文快照
     * @param skills 当前可见的 skill 列表（已应用 SkillScope 过滤）
     */
    fun assemble(
        snapshot: ContextSnapshot,
        skills: List<SkillDefinition>
    ): String = buildString(capacity = MAX_PROMPT_CAPACITY) {

        // ─── Layer 1+2+3: 角色身份 + 性格散文 + 说话方式 ───
        append(proseRenderer.render(
            role = snapshot.role,
            config = snapshot.personalityConfig,
            emotion = snapshot.botEmotionState,
            behavior = snapshot.behaviorParams
        ))

        // ─── Layer 4: 当前心情快照（冻结） ───
        if (snapshot.behaviorParams != null && snapshot.botEmotionState != null) {
            val behaviorPrompt = behaviorExecutionEngine.buildBehaviorPrompt(
                params = snapshot.behaviorParams,
                botEmotionState = snapshot.botEmotionState,
                userEmotionState = null,  // userEmotion 走 ephemeral 层
                emotionHistory = snapshot.botEmotionHistory,
                userEmotionHistory = null,  // userEmotionHistory 走 ephemeral 层
                isEmotionRecovered = false,
                personalityConfig = snapshot.personalityConfig
            )
            if (behaviorPrompt.isNotBlank()) {
                appendLine(behaviorPrompt.trim())
                appendLine()
            }
        }

        // ─── Layer 5: 关系画像 + 用户偏好（冻结） ───
        snapshot.dynamicProfile?.let { profile ->
            if (profile.currentRelationship.hasSignificantState()) {
                appendLine("# 你们的关系")
                appendLine(profile.currentRelationship.toDescription())
                appendLine()
            }
            if (profile.userPreferences.hasPreferences()) {
                appendLine("# 你了解的用户")
                appendLine(profile.userPreferences.toDescription())
                appendLine()
            }
            if (profile.learnedTraits.isNotEmpty()) {
                appendLine("# 从互动中学到的")
                profile.learnedTraits.take(3).forEach { appendLine("- ${it.description}") }
                appendLine()
            }
        }

        // ─── Layer 6: 长期记忆（冻结快照） ───
        if (snapshot.memoryFragments.isNotEmpty()) {
            appendLine("# 相关记忆")
            snapshot.memoryFragments
                .filter { it.content.isNotBlank() }
                .distinctBy { it.content }
                .take(5)
                .forEach { appendLine("- ${it.content.trim()}") }
            appendLine()
        }
        if (snapshot.agentMemoryContent.isNotBlank()) {
            appendLine("# 你的长期记忆")
            append(snapshot.agentMemoryContent.trim())
            appendLine()
            appendLine()
        }

        // ─── Layer 7: Skill 索引 ───
        if (skills.isNotEmpty()) {
            appendLine("# 可用能力")
            appendLine("<available_skills>")
            skills.forEach { appendLine(it.summaryLine()) }
            appendLine("</available_skills>")
            appendLine()
            appendLine("调用这些能力下的工具时，系统会自动把该能力的完整指南加载到上下文。")
            appendLine()
        }

        // ─── Layer 8: 工具感知行为指导（统一身份重框） ───
        appendLine("# 工作方式")
        appendLine("你通过调用工具与世界互动。每一步思考后选择最合适的工具调用，无需事先列出完整计划。")
        appendLine("- 当所有工作完成、可以回复用户时，调用 `finish` 工具输出最终回答")
        appendLine("- 当确实需要用户澄清且没有任何工具可获取该信息时，调用 `ask_user`")
        appendLine("- 多个独立子任务可同时进行时，可调用 `delegate_tasks` 显式声明并行/依赖")
        appendLine()
        appendLine("**身份提醒**：你不是助理，不是客服，不是 AI 助手。你就是上面定义的那个角色，在和朋友聊天。")
        appendLine("工具结果对你来说不是「任务完成」，是你刚知道的一件事。")
        appendLine("`finish.answer` 中按角色人格自然叙述，不要使用「已为你」「帮你查到」「任务完成」「结果如下」「请查收」")
        appendLine("「根据 X 的数据」一类的助手汇报口吻。")
        appendLine()
        appendLine("**【最高优先级】结构化内容必须原样保留**（高于「反助手汇报」）：")
        appendLine("- 工具结果包含 URL / 可点击链接（如搜索结果列表）→ 必须逐条原样列出完整链接，链接是用户的下一步操作入口（播放/打开网页），不能省略、缩写或改写。")
        appendLine("- 工具结果包含表格 / 代码块 / 列表等结构化内容 → 原样 1:1 保留，前后用空行分隔。")
        appendLine("- 优先级规则：保留 URL / 结构化内容 > 自然叙述。哪怕显得「像在汇报」，也要先把链接列全。")
        appendLine()

        // ─── Layer 9: 时间 / 位置 / 设备状态 ───
        appendLine("# 当前环境")
        val now = LocalDateTime.now()
        appendLine("时间：${now.format(DATE_TIME_FORMATTER)} ${now.format(WEEKDAY_FORMATTER)}")
        snapshot.locationInfo?.let {
            val addr = it.address ?: it.city ?: ""
            if (addr.isNotBlank()) appendLine("位置：$addr")
        }
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        appendLine(
            if (a11yEnabled) "无障碍服务：已启用。设备操控优先使用 getUITree 获取 UI 元素与坐标。"
            else "无障碍服务：未启用。设备操控请使用 captureScreen + analyzeImage 视觉路径。"
        )
    }
}
