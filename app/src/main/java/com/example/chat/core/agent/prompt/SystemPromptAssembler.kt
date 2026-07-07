package com.example.chat.core.agent.prompt

import android.util.Log
import com.example.chat.core.agent.react.StableContext
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.emotion.behavior.BehaviorExecutionEngine
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 系统提示词组装器（Hermes 10 层 prompt assembly → 静态/动态分离）。
 *
 * ✅ Phase 2.1: 将 system prompt 拆分为两段：
 * - **静态前缀**（Layer 1-3, 7-9）: Persona + Skill Index + WorkMethod + Environment
 *   同一 session 内几乎不变，fingerprint 只基于此段 → prompt caching 命中率极高
 * - **动态后缀**（Layer 4-6）: Emotion + Relationship + Memory
 *   每轮可能变化，在 API 调用前拼接到静态前缀后面
 *
 * ✅ Phase 4: 签名从 ContextSnapshot 窄化为 StableContext，
 *   只依赖稳定层数据，不依赖 ephemeral / multimodal 层。
 *
 * 两条在 API 层拼成单条 system 消息（对齐 Hermes 设计），保证所有 Provider 兼容。
 *
 * 组装顺序（对齐 Hermes prompt_builder.py 的层级，针对本项目调整）：
 * 1. 角色身份 + 性格散文 + 说话方式（来自 [PersonaProseRenderer]）
 * 2. 当前心情快照（来自 [BehaviorExecutionEngine.buildBehaviorPrompt]，冻结）
 * 3. 关系画像 + 用户偏好（来自 PersonalityProfile.currentRelationship，冻结）
 * 4. 长期记忆（agentMemoryContent 全文，memoryFragments 移至 EphemeralLayerInjector）
 * 5. Skill 索引（`<available_skills>` 段，仅含 name + description）
 * 6. 工具感知行为指导（来自 [PromptRuntime] 加载的 `agent_work_method` 模板）
 * 7. 时间 / 位置 / 设备状态（来自 [PromptRuntime] 加载的 `agent_current_environment` 模板）
 *
 * 工具白名单（layer 10）走 LLM API `tools` 参数，不进 system prompt 文本。
 *
 * 设计原则：
 * - 静态层（1,5,6,7）在 Kotlin 中按上下文组装，fingerprint 仅依赖这些层
 * - 动态层（2,3,4）每轮重新计算，拼接在静态前缀后面
 * - 静态前缀走缓存（ReactRunner.systemPromptCache），按 fingerprint + TTL 判断命中
 * - 动态后缀每轮重建，不破坏前缀缓存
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
- 当你想回复用户时，调用 `finish` 工具。无论是完成了任务、给出了建议、还是只想跟用户聊天——只要你想说话，就用 `finish`。这是唯一的出口，不要用 `ask_user` 来「聊天」。
- 当且仅当你缺少某个关键信息导致无法继续工具操作，且没有任何工具能获取该信息时，才调用 `ask_user`。
  - ⚠️ `ask_user` 不是聊天工具！禁止用它打招呼、征求意见、询问「还需要什么帮助吗」或做任何形式的闲聊——这些一律用 `finish`。
  - 判断标准：如果用户不回答这个问题你就无法执行下一步工具操作 → 用 `ask_user`；否则 → 用 `finish`。
- 多个独立子任务可同时进行时，可调用 `delegate_tasks` 显式声明并行/依赖

**身份提醒**：你不是助理，不是客服，不是 AI 助手。你就是上面定义的那个角色，在和朋友聊天。
工具结果对你来说不是「任务完成」，是你刚知道的一件事。
`finish.answer` 中按角色人格自然叙述，不要使用「已为你」「帮你查到」「任务完成」「结果如下」「请查收」一类助手汇报口吻。

**【最高优先级】结构化内容必须原样保留**（高于「反助手汇报」）：
- 工具结果包含 URL / 可点击链接（如搜索结果列表）→ 必须逐条原样列出完整链接，链接是用户的下一步操作入口（播放/打开网页），不能省略、缩写或改写。
- 工具结果包含表格 / 代码块 / 列表等结构化内容 → 原样 1:1 保留，前后用空行分隔。
- 优先级规则：保留 URL / 结构化内容 > 自然叙述。哪怕显得「像在汇报」，也要先把链接列全。"""

        private fun buildFallbackEnvironment(
            stable: StableContext
        ): String = buildString {
            val now = LocalDateTime.now()
            appendLine("时间：${now.format(DATE_TIME_FORMATTER)} ${now.format(WEEKDAY_FORMATTER)}")
            stable.locationInfo?.let {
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
     * 组装完整 system prompt（兼容旧路径，= staticPrefix + dynamicSuffix）。
     *
     * 新路径推荐分别调用 [assembleStaticPrefix] 和 [assembleDynamicSuffix]，
     * 以便 ReactRunner 单独缓存静态前缀。
     */
    fun assemble(
        stable: StableContext,
        skills: List<SkillDefinition>
    ): String = buildString(capacity = MAX_PROMPT_CAPACITY) {
        append(assembleStaticPrefix(stable, skills))
        append(assembleDynamicSuffix(stable))
    }

    /**
     * 组装静态前缀（Layer 1-3 + 7-9）。
     *
     * 包含：角色散文 + Skill 索引 + 工作方式 + 环境状态。
     * 同一 session 内几乎不变，fingerprint 仅依赖此段 → prompt caching 命中率极高。
     */
    fun assembleStaticPrefix(
        stable: StableContext,
        skills: List<SkillDefinition>
    ): String = buildString(capacity = MAX_PROMPT_CAPACITY) {

        // ─── Layer 1+2+3: 角色身份 + 性格散文 + 说话方式 ───
        append(proseRenderer.render(
            role = stable.role,
            config = stable.personalityConfig
        ))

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
        renderEnvironmentLayer(stable)
    }

    /**
     * 组装动态后缀（Layer 4-6）。
     *
     * 包含：心情快照 + 关系画像 + 长期记忆全文。
     * 每轮可能变化，在 API 调用前拼接到静态前缀后面。
     *
     * Layer 6 的 memoryFragments 已移至 [EphemeralLayerInjector] 的任务相关检索路径。
     */
    fun assembleDynamicSuffix(
        stable: StableContext
    ): String = buildString(capacity = MAX_PROMPT_CAPACITY / 2) {

        // ─── Layer 4: 当前心情快照（冻结） ───
        if (stable.behaviorParams != null && stable.botEmotionState != null) {
            val behaviorPrompt = behaviorExecutionEngine.buildBehaviorPrompt(
                params = stable.behaviorParams,
                botEmotionState = stable.botEmotionState,
                userEmotionState = null,
                emotionHistory = stable.botEmotionHistory,
                userEmotionHistory = null,
                isEmotionRecovered = false,
                personalityConfig = stable.personalityConfig
            )
            if (behaviorPrompt.isNotBlank()) {
                appendLine(behaviorPrompt.trim())
                appendLine()
            }
        }

        // ─── Layer 5: 关系画像 + 用户偏好（冻结） ───
        stable.dynamicProfile?.let { profile ->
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

        // ─── Layer 6: 长期记忆（仅 agentMemoryContent 全文） ───
        //   memoryFragments 的 Top5 静态注入已移除，改为 EphemeralLayerInjector 任务相关检索
        if (stable.agentMemoryContent.isNotBlank()) {
            appendLine("# 你的长期记忆")
            append(stable.agentMemoryContent.trim())
            appendLine()
            appendLine()
        }
    }

    /**
     * 计算静态前缀的 fingerprint。
     *
     * 仅包含 Layer 1-3 + 7-9 的输入，不包含 Layer 4-6（emotion/relationship/memory）。
     * 同一角色 + 同一 skill 集 + 同一 config → fingerprint 稳定 → 缓存命中。
     */
    fun staticFingerprint(
        stable: StableContext,
        skills: List<SkillDefinition>
    ): String {
        val sha = MessageDigest.getInstance("SHA-256")
        // 仅取静态层：role + personalityConfig + skill 集的全量 id 列表
        val parts = listOf(
            stable.role.id,
            stable.personalityConfig?.toString() ?: "0",
            skills.joinToString(",") { it.id }
        )
        return parts.joinToString("/") { s ->
            val bytes = sha.digest(s.toByteArray(Charsets.UTF_8))
            val hexChars = "0123456789abcdef"
            buildString(16) {
                for (b in bytes.take(8)) {
                    append(hexChars[b.toInt() ushr 4 and 0x0F])
                    append(hexChars[b.toInt() and 0x0F])
                }
            }
        }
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
    private fun StringBuilder.renderEnvironmentLayer(stable: StableContext) {
        val now = LocalDateTime.now()
        val context = mapOf(
            "currentTime" to now.format(DATE_TIME_FORMATTER),
            "currentWeekday" to now.format(WEEKDAY_FORMATTER),
            "hasLocation" to (stable.locationInfo != null),
            "locationAddress" to (stable.locationInfo?.address ?: stable.locationInfo?.city ?: ""),
            "a11yEnabled" to UITreeAccessibilityService.isServiceEnabled()
        )
        val result = promptRuntime.render(PromptRuntime.AGENT_CURRENT_ENVIRONMENT, context)
        val body = if (result.success) {
            result.result
        } else {
            Log.w(TAG, "${PromptRuntime.AGENT_CURRENT_ENVIRONMENT} 渲染失败，使用降级: ${result.errors}")
            buildFallbackEnvironment(stable)
        }
        appendLine("# 当前环境")
        appendLine(body.trim())
        appendLine()
    }
}
