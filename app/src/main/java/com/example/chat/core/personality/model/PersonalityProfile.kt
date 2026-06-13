package com.example.chat.core.personality.model

/**
 * 动态人物画像
 *
 * 融合多源数据构建的人物画像：
 * 1. 静态配置 - 用户设定的基础人格
 * 2. 对话记忆 - 与用户的互动经历
 * 3. 行为模式 - 从对话中提取的行为特征
 * 4. 关系状态 - 与用户的关系演变
 */
data class PersonalityProfile(
    // === 基础人格（静态配置） ===
    val basePersonality: Personality = Personality.default(),

    // === 动态人格（从对话中学习） ===
    val learnedTraits: List<LearnedTrait> = emptyList(),
    val behavioralPatterns: List<BehavioralPattern> = emptyList(),
    val relationshipHistory: List<RelationshipEvent> = emptyList(),

    // === 当前状态 ===
    val currentRelationship: RelationshipState = RelationshipState(),
    val recentInteractions: List<InteractionSummary> = emptyList(),

    // === 用户偏好（从互动中学习） ===
    val userPreferences: UserPreferences = UserPreferences(),

    // === 人物成长记录 ===
    val growthMilestones: List<GrowthMilestone> = emptyList()
) {
    /**
     * 是否有动态数据
     */
    fun hasDynamicData(): Boolean {
        return learnedTraits.isNotEmpty() ||
                behavioralPatterns.isNotEmpty() ||
                relationshipHistory.isNotEmpty() ||
                recentInteractions.isNotEmpty()
    }

    /**
     * 合并静态配置和动态数据，生成完整画像
     */
    fun mergeToPrompt(): String {
        return buildString {
            // 基础人格
            if (basePersonality.hasFullConfig()) {
                appendLine(basePersonality.toPromptSection())
            }

            // 学习到的特质
            if (learnedTraits.isNotEmpty()) {
                appendLine()
                appendLine("【从互动中学到的】")
                learnedTraits.take(3).forEach { trait ->
                    appendLine("・${trait.description}")
                }
            }

            // 行为模式
            if (behavioralPatterns.isNotEmpty()) {
                appendLine()
                appendLine("【你的行为习惯】")
                behavioralPatterns.take(2).forEach { pattern ->
                    appendLine("・${pattern.description}")
                }
            }

            // 关系状态
            if (currentRelationship.hasSignificantState()) {
                appendLine()
                appendLine("【你们的关系】")
                appendLine(currentRelationship.toDescription())
            }

            // 用户偏好
            if (userPreferences.hasPreferences()) {
                appendLine()
                appendLine("【你了解的用户】")
                appendLine(userPreferences.toDescription())
            }
        }
    }
}

/**
 * 学习到的特质（从对话中提取）
 */
data class LearnedTrait(
    val trait: String,              // 特质名称
    val description: String,        // 描述
    val evidence: String,           // 证据（从哪段对话学到的）
    val confidence: Float,          // 置信度 0-1
    val learnedAt: Long             // 学习时间
)

/**
 * 行为模式（重复出现的行为）
 */
data class BehavioralPattern(
    val trigger: String,            // 触发条件
    val behavior: String,           // 行为表现
    val frequency: Int,             // 出现次数
    val lastOccurred: Long          // 最后出现时间
) {
    val description: String
        get() = "当${trigger}时，你通常会${behavior}"
}

/**
 * 关系事件（关系演变的关键节点）
 */
data class RelationshipEvent(
    val type: RelationshipEventType,
    val description: String,
    val timestamp: Long
)

enum class RelationshipEventType {
    FIRST_MEETING,      // 初次见面
    TRUST_BUILT,        // 建立信任
    CONFLICT_OCCURRED,  // 发生冲突
    RECONCILED,         // 和解
    DEEP_TALK,          // 深度对话
    SHARED_JOY,         // 共享快乐
    COMFORTED,          // 安慰
    MILESTONE           // 里程碑
}

/**
 * 关系状态（当前与用户的关系）
 */
data class RelationshipState(
    val intimacy: Float = 0f,           // 亲密度 0-1
    val trust: Float = 0f,              // 信任度 0-1
    val interactionCount: Int = 0,      // 互动次数
    val firstMetAt: Long? = null,       // 初次见面时间
    val lastInteractionAt: Long? = null,// 最后互动时间
    val relationshipStage: RelationshipStage = RelationshipStage.STRANGER,
    val notes: List<String> = emptyList() // 关系备注
) {
    fun hasSignificantState(): Boolean {
        return interactionCount > 5 || intimacy > 0.3f || trust > 0.3f
    }

    fun toDescription(): String {
        return buildString {
            append("你们已经互动了${interactionCount}次")
            if (intimacy > 0.7f) {
                append("，关系很亲密")
            } else if (intimacy > 0.4f) {
                append("，关系不错")
            }
            append("。")
            if (notes.isNotEmpty()) {
                append(notes.first())
            }
        }
    }
}

enum class RelationshipStage {
    STRANGER,       // 陌生人
    ACQUAINTANCE,   // 熟人
    FRIEND,         // 朋友
    CLOSE_FRIEND,   // 密友
    CONFIDANT;      // 知己

    fun toChinese(): String = when (this) {
        STRANGER -> "陌生人"
        ACQUAINTANCE -> "熟人"
        FRIEND -> "朋友"
        CLOSE_FRIEND -> "密友"
        CONFIDANT -> "知己"
    }
}

/**
 * 互动摘要
 */
data class InteractionSummary(
    val sessionId: String,
    val topic: String,              // 主要话题
    val emotion: String,            // 情感基调
    val keyEvents: List<String>,    // 关键事件
    val timestamp: Long
)

/**
 * 用户偏好（从互动中学习）
 */
data class UserPreferences(
    val interests: List<String> = emptyList(),     // 用户兴趣
    val communicationStyle: String? = null,        // 沟通风格偏好
    val topicsToAvoid: List<String> = emptyList(), // 避免的话题
    val preferredResponseLength: String? = null,   // 偏好的回复长度
    val emotionalNeeds: List<String> = emptyList(),// 情感需求
    val petNames: List<String> = emptyList()       // 用户喜欢的称呼
) {
    fun hasPreferences(): Boolean {
        return interests.isNotEmpty() ||
                communicationStyle != null ||
                emotionalNeeds.isNotEmpty()
    }

    fun toDescription(): String {
        return buildString {
            if (interests.isNotEmpty()) {
                append("用户喜欢：${interests.take(3).joinToString("、")}")
            }
            if (communicationStyle != null) {
                append("，偏好${communicationStyle}的沟通方式")
            }
        }
    }
}

/**
 * 成长里程碑
 */
data class GrowthMilestone(
    val type: MilestoneType,
    val description: String,
    val timestamp: Long
)

enum class MilestoneType {
    PERSONALITY_SHIFT,  // 性格转变
    SKILL_LEARNED,      // 学会新技能
    RELATIONSHIP_UPGRADE,// 关系升级
    BEHAVIOR_CHANGE     // 行为改变
}
