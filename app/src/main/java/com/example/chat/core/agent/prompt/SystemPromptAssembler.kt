package com.example.chat.core.agent.prompt

import android.util.Log
import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.core.prompt.PromptRuntime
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
 * 6. 工具感知行为指导（来自 [PromptRuntime] 加载的 `agent_work_method` 模板）
 * 7. 时间 / 位置 / 设备状态（来自 [PromptRuntime] 加载的 `agent_current_environment` 模板）
 *
 * 工具白名单（layer 10）走 LLM API `tools` 参数，不进 system prompt 文本。
 *
 * 设计原则：
 * - 动态层（1-5）在 Kotlin 中按上下文组装，静态约束（6-7）走 PromptRuntime
 *   → 静态约束可通过 Nacos 热更，无需发版
 * - 整段 system prompt 在单次对话内**不变**，保证 prompt caching 命中
 * - BotEmotionState 用快照值；同轮内即使工具调用让心情更新也不重建 prompt
 * - 当轮即时信号（user emotion / crisis）走 [EphemeralLayerInjector] 注入到 user message
 */
@Singleton
class SystemPromptAssembler @Inject constructor(
    private val behaviorExecutionEngine: BehaviorExecutionEngine,
    private val promptRuntime: PromptRuntime
) {
    companion object {
        private const val TAG = "SystemPromptAssembler"
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")
        private val WEEKDAY_FORMATTER = DateTimeFormatter.ofPattern("EEEE")
        private const val MAX_PROMPT_CAPACITY = 16_384

        // 模板加载失败时的最小降级（保留硬编码版本，避免模板缺失导致 ReAct 循环无 system prompt）
        private const val FALLBACK_WORK_METHOD = """# 工作方式
你通过调用工具与世界互动。每一步思考后选择最合适的工具调用，无需事先列出完整计划。
- 当所有工作完成、可以回复用户时，调用 `finish` 工具输出最终回答
- 当确实需要用户澄清且没有任何工具可获取该信息时，调用 `ask_user`
- 多个独立子任务可同时进行时，可调用 `delegate_tasks` 显式声明并行/依赖

**身份提醒**：你不是助理，不是客服，不是 AI 助手。你就是上面定义的那个角色，在和朋友聊天。
工具结果对你来说不是「任务完成」，是你刚知道的一件事。
`finish.answer` 中按角色人格自然叙述，不要使用「已为你」「帮你查到」「任务完成」「结果如下」「请查收」一类助手汇报口吻。

**【最高优先级】结构化内容必须原样保留**（高于「反助手汇报」）：
- 工具结果包含 URL / 可点击链接（如搜索结果列表）→ 必须逐条原样列出完整链接，链接是用户的下一步操作入口（播放/打开网页），不能省略、缩写或改写。
- 工具结果包含表格 / 代码块 / 列表等结构化内容 → 原样 1:1 保留，前后用空行分隔。
- 优先级规则：保留 URL / 结构化内容 > 自然叙述。哪怕显得「像在汇报」，也要先把链接列全。"""

        private fun buildFallbackEnvironment(
            snapshot: ContextSnapshot
        ): String = buildString {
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
        //   静态人设走 PersonaProseRenderer；动态心情 + 行为参数走 Layer 4 的
        //   BehaviorExecutionEngine.buildBehaviorPrompt，不在 proseRenderer 作用域内
        append(proseRenderer.render(
            role = snapshot.role,
            config = snapshot.personalityConfig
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
            appendLine("## 能力调用规则（必须遵守）")
            appendLine()
            appendLine("1. 当你需要使用 <available_skills> 中某个能力下的具体工具时，**必须**先调用 `load_skill(skill_id=<id>)` 加载该能力的完整指南。")
            appendLine("   加载后系统会在下一轮把该能力的 instruction、scripts、references 注入上下文。")
            appendLine("2. **禁止**在未先调用 `load_skill` 的情况下，直接调用 skill 专属工具（如 `executeScript`、`getLocation`、`generateImage` 等）。")
            appendLine("3. 加载完成后，**严格按注入的 <instruction> 指引**调用工具，不要凭借 description 自行猜测参数。")
            appendLine("4. 普通工具（不在任何 skill 下的工具）和 MCP 工具可直接调用，无需先 `load_skill`。")
            appendLine()
        }

        // ─── Layer 8: 工具感知行为指导（PromptRuntime 静态模板，可热更） ───
        renderLayer("# 工作方式", PromptRuntime.AGENT_WORK_METHOD, FALLBACK_WORK_METHOD)

        // ─── Layer 9: 时间 / 位置 / 设备状态（PromptRuntime 静态模板，可热更） ───
        renderEnvironmentLayer(snapshot)
    }

    /**
     * 渲染静态文本层：优先用模板，模板缺失或渲染失败时回退到硬编码常量。
     */
    private fun StringBuilder.renderLayer(header: String, templateId: String, fallback: String) {
        val result = promptRuntime.render(templateId, emptyMap())
        val body = if (result.success) {
            result.result
        } else {
            Log.w(TAG, "$templateId 渲染失败，使用降级: ${result.errors}")
            fallback
        }
        appendLine(header)
        appendLine(body.trim())
        appendLine()
    }

    /**
     * 渲染"当前环境"层：把动态数据（时间/位置/无障碍）注入到模板变量。
     */
    private fun StringBuilder.renderEnvironmentLayer(snapshot: ContextSnapshot) {
        val now = LocalDateTime.now()
        val context = mapOf(
            "currentTime" to now.format(DATE_TIME_FORMATTER),
            "currentWeekday" to now.format(WEEKDAY_FORMATTER),
            "hasLocation" to (snapshot.locationInfo != null),
            "locationAddress" to (snapshot.locationInfo?.address ?: snapshot.locationInfo?.city ?: ""),
            "a11yEnabled" to UITreeAccessibilityService.isServiceEnabled()
        )
        val result = promptRuntime.render(PromptRuntime.AGENT_CURRENT_ENVIRONMENT, context)
        val body = if (result.success) {
            result.result
        } else {
            Log.w(TAG, "${PromptRuntime.AGENT_CURRENT_ENVIRONMENT} 渲染失败，使用降级: ${result.errors}")
            buildFallbackEnvironment(snapshot)
        }
        appendLine("# 当前环境")
        appendLine(body.trim())
        appendLine()
    }
}

