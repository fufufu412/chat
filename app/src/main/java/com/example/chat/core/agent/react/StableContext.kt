package com.example.chat.core.agent.react

import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.personality.model.PersonalityProfile
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole

/**
 * 稳定上下文 — 同一 session 内整轮不变的冻结快照。
 *
 * 对应 Hermes prompt assembly 的稳定层（Layer 1-6, 9）：
 * - 角色身份 + 性格散文（Layer 1-3）
 * - 心情快照（Layer 4，冻结值，整轮不变）
 * - 关系画像（Layer 5，从 [PersonalityProfile] 提取）
 * - 长期记忆（Layer 6）
 * - 当前环境（Layer 9：地理位置）
 *
 * 设计原则：
 * - 该层的内容不随用户消息变化
 * - SystemPromptAssembler 基于此层计算 fingerprint → 缓存静态前缀
 * - 同一 session 内 StableContext 不变时直接复用缓存的 system prompt
 *
 * @param role 当前角色身份（BotRole）
 * @param personalityConfig 角色的性格配置（从 role.personalityConfigJson 解析）
 * @param dynamicProfile 动态画像（关系 + 用户偏好 + 学习到的特质，每轮可能重建但属于稳定层）
 * @param botEmotionState Bot 当前心情（冻结快照，整轮不变）
 * @param botEmotionHistory Bot 心情历史（用于趋势分析，冻结快照）
 * @param behaviorParams 行为参数（温暖/冷淡/俏皮/忧伤/保护模式）
 * @param memoryFragments 长期记忆片段（全量）
 * @param agentMemoryContent 长期记忆全文（memory.md 渲染结果）
 * @param locationInfo 当前地理位置（缓存值）
 */
data class StableContext(
    val role: BotRole,
    val personalityConfig: RolePersonalityConfig? = null,
    val dynamicProfile: PersonalityProfile? = null,
    val botEmotionState: BotEmotionState? = null,
    val botEmotionHistory: BotEmotionHistory? = null,
    val behaviorParams: BehaviorParams? = null,
    val memoryFragments: List<MemoryFragment> = emptyList(),
    val agentMemoryContent: String = "",
    val locationInfo: LocationInfo? = null
)
