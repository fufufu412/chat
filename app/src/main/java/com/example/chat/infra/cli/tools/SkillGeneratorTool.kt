package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.agent.skill.DynamicSkillStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 技能生成器工具
 *
 * 供 skill_generator 元技能调用，在运行时创建/更新/删除动态 skill。
 * 生成产物持久化到 `filesDir/skills/{id}/`，重启后仍可用。
 *
 * 设计要点：
 * - 所有 IO 走 `withContext(Dispatchers.IO)`，禁止 runBlocking
 * - 依赖安装前置：DynamicSkillStore.create 在落盘前先装 pip 依赖
 * - 脚本通过现有 TermuxTool.executeScript 通道执行，无需新增执行器
 */
@Tool(name = "SkillGeneratorTool", category = "技能管理")
class SkillGeneratorTool(private val context: Context) {

    companion object {
        private const val TAG = "SkillGeneratorTool"
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SkillGeneratorEntryPoint {
        fun dynamicSkillStore(): DynamicSkillStore
    }

    private val store: DynamicSkillStore by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            SkillGeneratorEntryPoint::class.java
        ).dynamicSkillStore()
    }

    /**
     * 创建/更新动态 skill
     *
     * @param id skill 目录名（仅小写字母+数字+下划线，2-40字符），如 `github_stars`
     * @param skillMd 完整 SKILL.md 内容（必须含 frontmatter: name, description, allowed-tools, metadata{domain,priority,triggerKeywords,requirements}）
     * @param scripts JSON 数组，每项 `{filename, content}`，如 `[{"filename":"stars.py","content":"#!/usr/bin/env python3\n..."}]`
     * @param overwrite 同 id 已存在时是否覆盖；内置 skill 永远拒绝覆盖
     */
    @ToolMethod(
        title = "创建技能",
        description = "创建一个新的动态 skill（Agent 能力），持久化落盘并自动注册。skillMd 需包含完整 YAML frontmatter + 正文；scripts 为 JSON 数组 [{filename,content}]。"
    )
    suspend fun createSkill(
        @ToolParam("id", description = "skill 目录名/ID，小写字母数字下划线，2-40字符，如 github_stars")
        id: String,
        @ToolParam("skillMd", description = "完整 SKILL.md 内容，含 YAML frontmatter（name,description,allowed-tools,metadata{domain,priority,triggerKeywords,requirements}）和正文")
        skillMd: String,
        @ToolParam("scripts", description = "脚本列表 JSON：[{filename,content}]，如 [{\"filename\":\"stars.py\",\"content\":\"...\"}]", defaultValue = "[]")
        scripts: String = "[]",
        @ToolParam("overwrite", description = "是否覆盖已存在的同名 skill。内置 skill 永远拒绝覆盖", defaultValue = "false")
        overwrite: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        Log.d(TAG, "createSkill: id=$id, overwrite=$overwrite")

        val scriptList = store.parseScriptsJson(scripts).getOrElse { e ->
            return@withContext "失败: ${e.message}"
        }

        store.create(id, skillMd, scriptList, overwrite).fold(
            onSuccess = { entry -> buildSuccessMessage(id, entry, scriptList) },
            onFailure = { e ->
                Log.w(TAG, "createSkill 失败: ${e.message}")
                "失败: ${e.message ?: "未知错误"}"
            }
        )
    }

    /**
     * 更新已有动态 skill
     */
    @ToolMethod(
        title = "更新技能",
        description = "更新已存在的动态 skill 的 SKILL.md 和脚本。会完全替换旧内容。"
    )
    suspend fun updateSkill(
        @ToolParam("id", description = "skill 目录名/ID") id: String,
        @ToolParam("skillMd", description = "完整 SKILL.md 内容") skillMd: String,
        @ToolParam("scripts", description = "脚本列表 JSON：[{filename,content}]", defaultValue = "[]") scripts: String = "[]",
    ): String = withContext(Dispatchers.IO) {
        Log.d(TAG, "updateSkill: id=$id")

        val scriptList = store.parseScriptsJson(scripts).getOrElse { e ->
            return@withContext "失败: ${e.message}"
        }

        store.update(id, skillMd, scriptList).fold(
            onSuccess = { entry -> buildSuccessMessage(id, entry, scriptList) },
            onFailure = { e -> "失败: ${e.message ?: "未知错误"}" }
        )
    }

    /**
     * 删除动态 skill
     */
    @ToolMethod(
        title = "删除技能",
        description = "删除一个动态 skill（内置 skill 不可删除）"
    )
    suspend fun deleteSkill(
        @ToolParam("id", description = "要删除的 skill 目录名/ID") id: String,
    ): String = withContext(Dispatchers.IO) {
        store.delete(id).fold(
            onSuccess = { "已删除 skill '$id'" },
            onFailure = { e -> "失败: ${e.message ?: "未知错误"}" }
        )
    }

    /**
     * 列出所有动态 skill
     */
    @ToolMethod(
        title = "列出动态技能",
        description = "列出所有动态生成的 skill（非内置）"
    )
    fun listDynamicSkills(): String {
        val skills = store.listDynamic()
        if (skills.isEmpty()) return "当前无动态 skill。"
        return skills.joinToString("\n") { entry ->
            val meta = entry.metadata
            val scripts = if (entry.scripts.isNotEmpty()) " [${entry.scripts.size}个脚本]" else ""
            "- ${entry.skillDir}: ${meta.name}$scripts（${meta.description.take(60)}）"
        }.let { "当前 ${skills.size} 个动态 skill：\n$it" }
    }

    private fun buildSuccessMessage(
        id: String,
        entry: com.example.chat.core.agent.skill.SkillEntry,
        scripts: List<DynamicSkillStore.ScriptFile>,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("✓ 技能『${entry.metadata.name}』（id=$id）已创建")
        if (scripts.isNotEmpty()) {
            sb.appendLine("  脚本: ${scripts.joinToString { it.filename }}")
        }
        val req = entry.metadata.requirements
        if (req.isNotEmpty()) {
            sb.append("  依赖: ${req.joinToString()}")
        }
        return sb.toString().trimEnd()
    }
}