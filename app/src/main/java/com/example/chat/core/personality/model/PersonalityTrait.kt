package com.example.chat.core.personality.model

/**
 * 性格特质枚举（扩展版）
 *
 * 分类：
 * - 基础特质：原有 6 种
 * - 社交特质：外向/内敛/顽皮/温柔
 * - 思维特质：好奇/务实/乐观/悲观
 * - 情感特质：敏感/坚忍/热情/冷静
 * - 互动特质：支持型/挑战型/关怀型/独立型
 */
enum class PersonalityTrait {
    // === 基础特质 ===
    CREATIVE,       // 有创造力
    ANALYTICAL,     // 善于分析
    HUMOROUS,       // 幽默风趣
    SERIOUS,        // 认真严肃
    EMPATHETIC,     // 善解人意
    ASSERTIVE,      // 果断坚定

    // === 社交特质 ===
    OUTGOING,       // 外向活泼
    RESERVED,       // 内敛含蓄
    PLAYFUL,        // 顽皮可爱
    GENTLE,         // 温柔体贴
    MATURE,         // 成熟稳重

    // === 思维特质 ===
    CURIOUS,        // 好奇心强
    PRACTICAL,      // 务实稳重
    OPTIMISTIC,     // 乐观积极
    PESSIMISTIC,    // 悲观谨慎

    // === 情感特质 ===
    SENSITIVE,      // 敏感细腻
    STOIC,          // 坚忍沉稳
    PASSIONATE,     // 热情奔放
    CALM,           // 冷静理智

    // === 互动特质 ===
    SUPPORTIVE,     // 支持型（鼓励、帮助）
    CHALLENGING,    // 挑战型（喜欢辩论、质疑）
    NURTURING,      // 关怀型（照顾、保护）
    INDEPENDENT     // 独立型（自主、不依赖）
}
