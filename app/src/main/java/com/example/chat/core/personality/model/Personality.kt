package com.example.chat.core.personality.model

import com.example.chat.core.personality.TraitDescriptor
import com.example.chat.core.role.ResponseLength
import com.example.chat.core.role.SpeakingStyle

/**
 * 完整人格配置
 *
 * 设计理念：
 * - 分层结构：基础属性 + 核心人格要素
 * - 向后兼容：所有新增字段都有默认值
 * - 可扩展：支持未来添加更多人格维度
 *
 * 使用方式：
 * 1. 简单配置：只设置 traits、speakingStyle、responseLength
 * 2. 完整配置：设置所有字段，打造独特人格
 */
data class Personality(
    // === 基础属性（原有） ===
    /**
     * 性格特质列表
     */
    val traits: List<PersonalityTrait> = emptyList(),

    /**
     * 说话风格
     */
    val speakingStyle: SpeakingStyle = SpeakingStyle.FRIENDLY,

    /**
     * 回复长度偏好
     */
    val responseLength: ResponseLength = ResponseLength.MEDIUM,

    // === 核心人格要素（新增） ===
    /**
     * 背景故事
     * 定义角色的来源、身份和历史
     */
    val background: Background? = null,

    /**
     * 价值观列表
     * 定义角色看重的原则
     */
    val values: List<Value> = emptyList(),

    /**
     * 兴趣爱好列表
     * 定义角色的兴趣领域
     */
    val interests: List<Interest> = emptyList(),

    /**
     * 小习惯/怪癖列表
     * 定义角色的独特行为
     */
    val quirks: List<Quirk> = emptyList(),

    /**
     * 语言特征
     * 定义角色的说话习惯
     */
    val speechPatterns: SpeechPatterns? = null,

    /**
     * 情感特征
     * 定义角色的情感倾向
     */
    val emotionalProfile: EmotionalProfile? = null
) {
    companion object {
        /**
         * 创建默认人格配置
         */
        fun default() = Personality(
            traits = listOf(PersonalityTrait.EMPATHETIC),
            speakingStyle = SpeakingStyle.FRIENDLY,
            responseLength = ResponseLength.MEDIUM
        )

        /**
         * 创建简单人格配置（兼容旧版）
         */
        fun simple(
            traits: List<PersonalityTrait>,
            speakingStyle: SpeakingStyle = SpeakingStyle.FRIENDLY,
            responseLength: ResponseLength = ResponseLength.MEDIUM
        ) = Personality(
            traits = traits,
            speakingStyle = speakingStyle,
            responseLength = responseLength
        )
    }

    /**
     * 判断是否有完整人格配置
     */
    fun hasFullConfig(): Boolean {
        return background != null ||
                values.isNotEmpty() ||
                interests.isNotEmpty() ||
                quirks.isNotEmpty() ||
                speechPatterns != null ||
                emotionalProfile != null
    }

    /**
     * 转换为 Prompt 片段
     */
    fun toPromptSection(): String {
        return buildString {
            // 特质
            if (traits.isNotEmpty()) {
                appendLine("【你的性格】")
                traits.forEach { trait ->
                    appendLine("・${TraitDescriptor.describe(trait)}")
                }
            }

            // 价值观
            if (values.isNotEmpty()) {
                appendLine()
                appendLine("你看重：")
                values.sortedBy { it.priority }.take(3).forEach { value ->
                    appendLine("・${value.name}：${value.description}")
                }
            }

            // 兴趣爱好
            if (interests.isNotEmpty()) {
                appendLine()
                appendLine("你喜欢：")
                interests.take(3).forEach { interest ->
                    val items = interest.items.take(3).joinToString("、")
                    appendLine("・${interest.category}：$items")
                }
            }

            // 小习惯
            if (quirks.isNotEmpty()) {
                appendLine()
                appendLine("你的小习惯：")
                quirks.take(2).forEach { quirk ->
                    appendLine("・当${quirk.trigger}时，你会${quirk.behavior}")
                }
            }
        }
    }

    /**
     * 合并两个 Personality（用于覆盖/更新）
     */
    fun merge(other: Personality): Personality {
        return Personality(
            traits = other.traits.ifEmpty { this.traits },
            speakingStyle = other.speakingStyle,
            responseLength = other.responseLength,
            background = other.background ?: this.background,
            values = other.values.ifEmpty { this.values },
            interests = other.interests.ifEmpty { this.interests },
            quirks = other.quirks.ifEmpty { this.quirks },
            speechPatterns = other.speechPatterns ?: this.speechPatterns,
            emotionalProfile = other.emotionalProfile ?: this.emotionalProfile
        )
    }
}
