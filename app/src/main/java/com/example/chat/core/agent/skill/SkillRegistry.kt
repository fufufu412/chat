package com.example.chat.core.agent.skill

import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SkillRegistry @Inject constructor() {
    private val skills = mutableMapOf<String, Skill>()

    fun register(skill: Skill) {
        skills[skill.id] = skill
    }

    fun unregister(skillId: String) {
        skills.remove(skillId)
    }

    fun getSkill(skillId: String): Skill? = skills[skillId]

    fun getAllSkills(): List<Skill> = skills.values.toList()

    fun toToolDefinitions(): List<ToolDefinition> {
        return skills.values.map { skill ->
            ToolDefinition(
                type = "function",
                function = FunctionDefinition(
                    name = "skill_${skill.id}",
                    description = "[Skill] ${skill.description}",
                    parameters = mapOf(
                        "type" to "object",
                        "properties" to mapOf(
                            "input" to mapOf(
                                "type" to "string",
                                "description" to "传给技能的自然语言输入"
                            )
                        ),
                        "required" to listOf("input")
                    )
                )
            )
        }
    }
}
