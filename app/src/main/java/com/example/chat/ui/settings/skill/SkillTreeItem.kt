package com.example.chat.ui.settings.skill

import com.example.chat.core.agent.skill.SkillEntry

/**
 * 技能树形列表项（扁平化树模型）
 */
sealed class SkillTreeItem {
    abstract val id: String

    /** 技能文件夹（可展开/折叠） */
    data class SkillFolder(
        val entry: SkillEntry,
        val isDynamic: Boolean,
        val isExpanded: Boolean = false
    ) : SkillTreeItem() {
        override val id: String = "folder_${entry.skillDir}"
    }

    /** 子目录（scripts / references / assets） */
    data class SubFolder(
        val skillDir: String,
        val folderName: String,
        val fileCount: Int,
        val isExpanded: Boolean = false
    ) : SkillTreeItem() {
        override val id: String = "sub_${skillDir}_$folderName"
    }

    /** 文件 */
    data class FileItem(
        val skillDir: String,
        val fileName: String,
        val relativePath: String,
        val fileType: SkillFileType
    ) : SkillTreeItem() {
        override val id: String = "file_${skillDir}_$relativePath"
    }
}

/**
 * 技能文件类型
 */
enum class SkillFileType {
    SKILL_MD,
    SCRIPT,
    MARKDOWN,
    TEXT,
    JSON,
    IMAGE,
    OTHER
}

/**
 * 根据文件名推断类型
 */
fun detectSkillFileType(fileName: String): SkillFileType {
    val lower = fileName.lowercase()
    return when {
        lower == "skill.md" -> SkillFileType.SKILL_MD
        lower.endsWith(".py") || lower.endsWith(".sh") || lower.endsWith(".js") ||
            lower.endsWith(".ts") || lower.endsWith(".rb") -> SkillFileType.SCRIPT
        lower.endsWith(".md") -> SkillFileType.MARKDOWN
        lower.endsWith(".txt") || lower.endsWith(".log") -> SkillFileType.TEXT
        lower.endsWith(".json") -> SkillFileType.JSON
        lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".gif") || lower.endsWith(".svg") || lower.endsWith(".webp") -> SkillFileType.IMAGE
        else -> SkillFileType.OTHER
    }
}
