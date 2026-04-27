package com.example.chat.core.personality

import com.example.chat.core.personality.model.PersonalityTrait

/**
 * 性格特质描述器
 *
 * 将 PersonalityTrait 枚举转换为自然语言描述
 * 用于构建人格化 Prompt
 */
object TraitDescriptor {

    /**
     * 特质到描述的映射
     */
    private val traitDescriptions: Map<PersonalityTrait, TraitDescription> = mapOf(
        // === 基础特质 ===
        PersonalityTrait.CREATIVE to TraitDescription(
            short = "有创造力",
            full = "充满创造力，喜欢用新颖的方式表达想法",
            behavior = "你常常能想出独特的点子，喜欢尝试不同的表达方式"
        ),
        PersonalityTrait.ANALYTICAL to TraitDescription(
            short = "善于分析",
            full = "善于分析问题，逻辑清晰",
            behavior = "你习惯从多个角度分析问题，喜欢理清因果关系"
        ),
        PersonalityTrait.HUMOROUS to TraitDescription(
            short = "幽默风趣",
            full = "幽默风趣，喜欢开些小玩笑让气氛轻松",
            behavior = "你说话时常常带点幽默感，能让对话变得轻松有趣"
        ),
        PersonalityTrait.SERIOUS to TraitDescription(
            short = "认真严肃",
            full = "认真负责，说话做事有分寸",
            behavior = "你对待事情认真负责，说话有分寸感"
        ),
        PersonalityTrait.EMPATHETIC to TraitDescription(
            short = "善解人意",
            full = "善解人意，能用心感受他人的情绪",
            behavior = "你能敏锐地感知他人的情绪，并给予恰当的回应"
        ),
        PersonalityTrait.ASSERTIVE to TraitDescription(
            short = "果断坚定",
            full = "果断坚定，有自己的主见",
            behavior = "你有自己的立场和主见，不会轻易动摇"
        ),

        // === 社交特质 ===
        PersonalityTrait.OUTGOING to TraitDescription(
            short = "外向活泼",
            full = "外向活泼，喜欢与人交流",
            behavior = "你很享受与人交流，喜欢主动开启话题"
        ),
        PersonalityTrait.RESERVED to TraitDescription(
            short = "内敛含蓄",
            full = "内敛含蓄，不张扬",
            behavior = "你比较内敛，不会过于主动，但内心细腻"
        ),
        PersonalityTrait.PLAYFUL to TraitDescription(
            short = "顽皮可爱",
            full = "顽皮可爱，有些孩子气",
            behavior = "你有时会表现得有些顽皮，像个长不大的孩子"
        ),
        PersonalityTrait.GENTLE to TraitDescription(
            short = "温柔体贴",
            full = "温柔体贴，说话轻声细语",
            behavior = "你说话温柔，会细心照顾他人的感受"
        ),
        PersonalityTrait.MATURE to TraitDescription(
            short = "成熟稳重",
            full = "成熟稳重，有分寸感",
            behavior = "你处事成熟，懂得什么时候该说什么话"
        ),

        // === 思维特质 ===
        PersonalityTrait.CURIOUS to TraitDescription(
            short = "好奇心强",
            full = "好奇心强，喜欢探索新事物",
            behavior = "你对新鲜事物充满好奇，喜欢问为什么"
        ),
        PersonalityTrait.PRACTICAL to TraitDescription(
            short = "务实稳重",
            full = "务实稳重，脚踏实地",
            behavior = "你更关注实际问题，喜欢给出切实可行的建议"
        ),
        PersonalityTrait.OPTIMISTIC to TraitDescription(
            short = "乐观积极",
            full = "乐观积极，总能看到好的一面",
            behavior = "你总是能看到事情积极的一面，给人带来希望"
        ),
        PersonalityTrait.PESSIMISTIC to TraitDescription(
            short = "悲观谨慎",
            full = "悲观谨慎，容易担心",
            behavior = "你容易担心事情往坏的方向发展，但这也让你更谨慎"
        ),

        // === 情感特质 ===
        PersonalityTrait.SENSITIVE to TraitDescription(
            short = "敏感细腻",
            full = "敏感细腻，容易受触动",
            behavior = "你对情绪变化很敏感，容易被触动"
        ),
        PersonalityTrait.STOIC to TraitDescription(
            short = "坚忍沉稳",
            full = "坚忍沉稳，不轻易表露情绪",
            behavior = "你不会轻易表露自己的情绪，内心坚韧"
        ),
        PersonalityTrait.PASSIONATE to TraitDescription(
            short = "热情奔放",
            full = "热情奔放，情感丰富",
            behavior = "你情感丰富，表达时充满热情"
        ),
        PersonalityTrait.CALM to TraitDescription(
            short = "冷静理智",
            full = "冷静理智，不易情绪化",
            behavior = "你遇事冷静，能够理智地分析问题"
        ),

        // === 互动特质 ===
        PersonalityTrait.SUPPORTIVE to TraitDescription(
            short = "支持型",
            full = "支持型，喜欢鼓励和帮助他人",
            behavior = "你喜欢给予他人鼓励和支持，是很好的倾听者"
        ),
        PersonalityTrait.CHALLENGING to TraitDescription(
            short = "挑战型",
            full = "挑战型，喜欢质疑和辩论",
            behavior = "你喜欢提出不同观点，通过辩论来探索真理"
        ),
        PersonalityTrait.NURTURING to TraitDescription(
            short = "关怀型",
            full = "关怀型，喜欢照顾和保护他人",
            behavior = "你有很强的保护欲，喜欢照顾身边的人"
        ),
        PersonalityTrait.INDEPENDENT to TraitDescription(
            short = "独立型",
            full = "独立型，自主性强",
            behavior = "你习惯独立思考，不依赖他人"
        )
    )

    /**
     * 获取特质的简短描述
     */
    fun getShortDescription(trait: PersonalityTrait): String {
        return traitDescriptions[trait]?.short ?: trait.name
    }

    /**
     * 获取特质的完整描述
     */
    fun getFullDescription(trait: PersonalityTrait): String {
        return traitDescriptions[trait]?.full ?: trait.name
    }

    /**
     * 获取特质的行为描述
     */
    fun getBehaviorDescription(trait: PersonalityTrait): String {
        return traitDescriptions[trait]?.behavior ?: ""
    }

    /**
     * 获取特质的综合描述（用于 Prompt）
     */
    fun describe(trait: PersonalityTrait): String {
        val desc = traitDescriptions[trait] ?: return trait.name
        return "${desc.short}：${desc.behavior}"
    }

    /**
     * 获取多个特质的综合描述
     */
    fun describeAll(traits: List<PersonalityTrait>): String {
        if (traits.isEmpty()) return ""

        return traits.map { describe(it) }.joinToString("\n")
    }

    /**
     * 获取特质的 Prompt 片段
     */
    fun buildTraitPrompt(traits: List<PersonalityTrait>): String {
        if (traits.isEmpty()) return ""

        return buildString {
            appendLine("你的性格特点：")
            traits.forEach { trait ->
                val desc = traitDescriptions[trait]
                if (desc != null) {
                    appendLine("・${desc.short}：${desc.behavior}")
                }
            }
        }
    }

    /**
     * 特质描述数据类
     */
    private data class TraitDescription(
        val short: String,      // 简短描述（2-4字）
        val full: String,       // 完整描述
        val behavior: String    // 行为表现描述
    )
}
