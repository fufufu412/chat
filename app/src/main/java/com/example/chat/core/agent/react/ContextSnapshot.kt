package com.example.chat.core.agent.react

import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.personality.model.PersonalityProfile
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import java.security.MessageDigest

/**
 * 上下文快照聚合体 — 一次对话的完整上下文（Hermes 风格 prompt assembly）。
 *
 * 该数据类把 Hermes 10 层的所有数据聚合为单一不可变对象，由
 * [com.example.chat.core.chat.AgentChatCoordinator] 在预处理后构造，
 * 作为 [ReactRunner.run] 的唯一上下文入口。
 *
 * 分层设计（接入隔离原则 ISP，避免 God Object）：
 * - [StableContext]：同一 session 内整轮不变的冻结快照 ≈ 6 个 Hermes 稳定层
 * - [EphemeralContext]：本轮 user message 才有的临时信号 ≈ 3 个 ephemeral 层
 * - [MultimodalContext]：用户附带的图片 / 文件资源
 *
 * 各模块只依赖自己需要的子上下文：
 * - [com.example.chat.core.agent.prompt.SystemPromptAssembler] → StableContext
 * - [com.example.chat.core.agent.prompt.EphemeralLayerInjector] → EphemeralContext + MultimodalContext
 * - [com.example.chat.core.agent.react.DelegateTaskExecutor] → 子任务隔离时替换 ephemeral + multimodal
 *
 * ## 迁移说明
 *
 * 旧版 ContextSnapshot 持 19 个扁平字段，拆分后字段按层归入子上下文。
 * 新增域（Calendar / Todo / Email 等）只需在对应子上下文扩展字段，
 * 不影响不依赖该域的其他模块。
 *
 * @param stable 稳定上下文（指纹缓存 + system prompt 静态层）
 * @param ephemeral 瞬时上下文（per-turn user message 信号）
 * @param multimodal 多模态附件（图片 / 文件）
 */
data class ContextSnapshot(
    val stable: StableContext,
    val ephemeral: EphemeralContext = EphemeralContext(),
    val multimodal: MultimodalContext = MultimodalContext()
) {
    /**
     * 全量指纹（包含所有层，向后兼容）。
     *
     * ✅ Phase 2.1: ReactRunner 已改用 [SystemPromptAssembler.staticFingerprint]
     * 仅含静态层。本方法保留供旧路径兼容，将在后续版本标记 @Deprecated。
     */
    fun systemPromptFingerprint(): String {
        val sha = requireNotNull(SHA256_CACHE.get()) { "SHA-256 unavailable" }
        fun hashStr(s: String?): String = s?.let { sha16(it, sha) } ?: "0"
        fun hashAny(obj: Any?): String = obj?.let { sha16(it.toString(), sha) } ?: "0"

        val parts = listOf(
            stable.role.id,
            hashAny(stable.personalityConfig),
            stable.botEmotionState?.let {
                "${it.angerLevel.roundDigit()}|${it.sadnessLevel.roundDigit()}|${it.joyLevel.roundDigit()}|" +
                    "${it.anxietyLevel.roundDigit()}|${it.lonelinessLevel.roundDigit()}"
            } ?: "neutral",
            stable.behaviorParams?.let {
                "${it.warmth.roundDigit()}|${it.coldness.roundDigit()}|${it.playfulness.roundDigit()}|" +
                    "${it.melancholy.roundDigit()}|${if (it.isProtectiveMode) 1 else 0}"
            } ?: "default",
            hashAny(stable.memoryFragments),
            hashStr(stable.agentMemoryContent),
            hashAny(stable.dynamicProfile),
            stable.botEmotionHistory?.let { history ->
                "${history.getUnresolvedNegativeEvents().size}|${history.generateHistorySummary().length}"
            } ?: "0"
        )
        return parts.joinToString("/")
    }

    /** 0.0~1.0 floats 量化到 0.1 步长，避免微小波动破坏 cache */
    private fun Float.roundDigit(): Int = (this * 10).toInt()

    companion object {
        /**
         * MessageDigest.getInstance 每次调用较慢(~0.5ms),
         * 用 ThreadLocal 复用 SHA-256 实例,主循环每轮省下数十次实例化。
         * ThreadLocal<MessageDigest> 是 JDK 标准用法,无需担心线程安全。
         */
        private val SHA256_CACHE = ThreadLocal.withInitial {
            MessageDigest.getInstance("SHA-256")
        }

        private fun sha16(s: String, sha: MessageDigest): String {
            val bytes = sha.digest(s.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(32)
            for (b in bytes) {
                sb.append(HEX_CHARS[(b.toInt() ushr 4) and 0x0F])
                sb.append(HEX_CHARS[b.toInt() and 0x0F])
            }
            return sb.toString().substring(0, 16)
        }

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
