package com.example.chat.ui.role.config.util

import com.example.chat.core.personality.PersonalityParser
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.role.BotRole
import com.google.gson.Gson
import kotlin.math.abs

/**
 * 检测当前配置是否匹配某个预设（容差 5）
 */
fun matchesPreset(config: RolePersonalityConfig, preset: RolePersonalityConfig): Boolean {
    return config.personalityType == preset.personalityType &&
            abs(config.warmthLevel - preset.warmthLevel) <= 5 &&
            abs(config.livelinessLevel - preset.livelinessLevel) <= 5 &&
            abs(config.maturityLevel - preset.maturityLevel) <= 5 &&
            abs(config.proactiveness - preset.proactiveness) <= 5
}

/**
 * 从 BotRole 的 promptTemplate 反向解析 RolePersonalityConfig
 */
fun parseFromPromptTemplate(role: BotRole, gson: Gson): RolePersonalityConfig {
    val parser = PersonalityParser()
    val parsedPersonality = parser.parse(role.promptTemplate)
    val existingConfig = if (!role.personalityConfigJson.isNullOrEmpty()) {
        try {
            gson.fromJson(role.personalityConfigJson, RolePersonalityConfig::class.java)
        } catch (_: Exception) {
            null
        }
    } else null

    return RolePersonalityConfig.fromParsedPersonality(
        name = role.name,
        description = role.description,
        promptTemplate = role.promptTemplate,
        parsed = parsedPersonality,
        existingConfig = existingConfig
    )
}
