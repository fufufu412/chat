package com.example.chat.core.agent.skill

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 从 assets/skills/ 目录加载 Agent 的 Skill 指导文件（.md）
 *
 * 文件命名规则：{agentId}.md，如 react_agent.md、local_agent.md
 */
@Singleton
class AgentSkillLoader @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "AgentSkillLoader"
        private const val SKILLS_DIR = "skills"
    }

    private val cache = mutableMapOf<String, String>()

    /**
     * 根据 agentId 加载对应的 skill 文件内容
     * @return skill 文件内容，不存在则返回 null
     */
    fun loadSkill(agentId: String): String? {
        cache[agentId]?.let { return it }

        return try {
            val filePath = "$SKILLS_DIR/$agentId.md"
            val content = context.assets.open(filePath).bufferedReader().use { it.readText() }
            cache[agentId] = content
            Log.d(TAG, "Loaded skill for agent: $agentId (${content.length} chars)")
            content
        } catch (e: Exception) {
            Log.d(TAG, "No skill file for agent: $agentId")
            null
        }
    }

    /**
     * 加载所有可用的 skill 文件
     * @return agentId -> skill内容 的映射
     */
    fun loadAllSkills(): Map<String, String> {
        return try {
            val files = context.assets.list(SKILLS_DIR) ?: emptyArray()
            files.filter { it.endsWith(".md") }
                .associate { fileName ->
                    val agentId = fileName.removeSuffix(".md")
                    agentId to (loadSkill(agentId) ?: "")
                }
                .filterValues { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to list skills directory: ${e.message}")
            emptyMap()
        }
    }

    fun clearCache() {
        cache.clear()
    }
}
