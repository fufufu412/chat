package com.example.chat.core.agent.planner

import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.personality.model.PersonalityProfile
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole

/**
 * 一次对话的完整上下文快照（Hermes 风格 prompt assembly）。
 *
 * Hermes 把"会话开始时计算好后整轮不变"的状态作为冻结快照存入 system prompt；
 * 把"本轮 user message 才有的临时信号"作为 ephemeral 层注入到 user message。
 * 该数据类把这两层都聚合进单一不可变对象，由 [com.example.chat.core.chat.AgentChatCoordinator]
 * 在 [com.example.chat.core.chat.MessagePreprocessor.preprocess] 跑完后构造，作为
 * [PlannerRunner.run] 的唯一上下文入口。
 *
 * 冻结快照层（system prompt 缓存稳定段）：
 * - role / personalityConfig / dynamicProfile：角色身份 + 学习画像
 * - botEmotionState / botEmotionHistory / behaviorParams：心情快照（整轮不变）
 * - memoryFragments / agentMemoryContent：长期记忆
 * - locationInfo：当前地理位置
 *
 * Ephemeral 层（注入到当前 user message，不进入缓存）：
 * - userEmotionState / userEmotionHistory：用户即时情绪
 * - crisisDetected：危机标志
 * - kgEnhancedContext：知识图谱当轮检索
 * - conversationFocus：上一轮 bot 说什么 + 用户回什么（防接续断裂）
 *
 * 多模态附件：imageFilePaths / attachedFiles / quotedImageBase64，
 * 按现有路径通过 ephemeral 层提示 LLM 使用 analyzeImage / readFile 工具。
 */
data class ContextSnapshot(
    // ─── 稳定层（system prompt） ───
    val role: BotRole,
    val personalityConfig: RolePersonalityConfig? = null,
    val dynamicProfile: PersonalityProfile? = null,
    val botEmotionState: BotEmotionState? = null,
    val botEmotionHistory: BotEmotionHistory? = null,
    val behaviorParams: BehaviorParams? = null,
    val memoryFragments: List<MemoryFragment> = emptyList(),
    val agentMemoryContent: String = "",
    val locationInfo: LocationInfo? = null,

    // ─── Ephemeral 层（user message） ───
    val userEmotionState: UserEmotionState? = null,
    val userEmotionHistory: UserEmotionHistory? = null,
    val crisisDetected: Boolean = false,
    val kgEnhancedContext: String? = null,
    val conversationFocus: ConversationFocus? = null,

    // ─── 多模态 ───
    val imageFilePaths: List<String> = emptyList(),
    val attachedFiles: List<AttachedFileInfo> = emptyList(),
    val quotedImageBase64: String? = null
) {
    /**
     * 该快照的内容指纹（用于 prompt caching 失效判断）。
     *
     * 同一 role + personalityConfig + behavior + emotion 的组合应得到稳定指纹，
     * 让连续对话命中同一缓存断点。
     */
    fun systemPromptFingerprint(): String {
        val parts = listOf(
            role.id,
            personalityConfig?.hashCode()?.toString() ?: "0",
            botEmotionState?.let {
                "${it.angerLevel.roundDigit()}|${it.sadnessLevel.roundDigit()}|${it.joyLevel.roundDigit()}|" +
                    "${it.anxietyLevel.roundDigit()}|${it.lonelinessLevel.roundDigit()}"
            } ?: "neutral",
            behaviorParams?.let {
                "${it.warmth.roundDigit()}|${it.coldness.roundDigit()}|${it.playfulness.roundDigit()}|" +
                    "${it.melancholy.roundDigit()}|${if (it.isProtectiveMode) 1 else 0}"
            } ?: "default",
            memoryFragments.size.toString(),
            agentMemoryContent.length.toString()
        )
        return parts.joinToString("/")
    }

    /** 0.0~1.0 floats 量化到 0.1 步长，避免微小波动破坏 cache */
    private fun Float.roundDigit(): Int = (this * 10).toInt()
}

/**
 * 对话焦点：上一轮 bot 说了什么 + 用户当前回应。
 *
 * 用于在 ephemeral 层告诉 LLM「对方在接你的话」，防止长对话中误把用户回应当作新话题。
 * 由 AgentChatCoordinator 从 SlidingWindowMemory.getRecentMessages 中提取。
 */
data class ConversationFocus(
    val previousBotMessage: String?,
    val currentUserReply: String
)
