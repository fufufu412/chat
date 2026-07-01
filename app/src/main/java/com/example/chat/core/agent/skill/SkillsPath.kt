package com.example.chat.core.agent.skill

import android.content.Context
import java.io.File

/**
 * 统一动态 skill 文件路径解析器——类似 Windows %APPDATA% 环境变量。
 *
 * 所有涉及 skill 文件路径的组件必须通过此类解析路径，禁止各自独立构造。
 * 这是目录/文件名常量的**单一信源**，修改一处即可全局生效。
 *
 * 使用示例：
 * ```kotlin
 * // Android 侧文件路径
 * val mdFile = SkillsPath.skillMdFile(context, "github_stars")
 * val scriptFile = SkillsPath.scriptFile(context, "github_stars", "stars.py")
 *
 * // Assets API 字符串路径
 * context.assets.open(SkillsPath.assetLibPath(SkillsPath.OUTPUT_PY))
 * ```
 */
object SkillsPath {

    // ── 目录/文件名常量（单一信源） ──────────────────────────────

    /** 动态 skill 根目录名（相对 filesDir） */
    const val RELATIVE_ROOT = "skills"

    /** skill 定义文件 */
    const val SKILL_MD = "SKILL.md"

    /** 脚本子目录 */
    const val SCRIPTS = "scripts"

    /** 共享库子目录 */
    const val LIB = "lib"

    /** 共享库入口文件 */
    const val OUTPUT_PY = "output.py"

    // ── Android filesDir 路径解析 ────────────────────────────────

    /** {filesDir}/skills */
    fun rootDir(context: Context): File = File(context.filesDir, RELATIVE_ROOT)

    /** {filesDir}/skills/{skillId} */
    fun skillDir(context: Context, skillId: String): File = File(rootDir(context), skillId)

    /** {filesDir}/skills/{skillId}/SKILL.md */
    fun skillMdFile(context: Context, skillId: String): File =
        File(skillDir(context, skillId), SKILL_MD)

    /** {filesDir}/skills/{skillId}/scripts */
    fun scriptsDir(context: Context, skillId: String): File =
        File(skillDir(context, skillId), SCRIPTS)

    /** {filesDir}/skills/{skillId}/scripts/{scriptName} */
    fun scriptFile(context: Context, skillId: String, scriptName: String): File =
        File(scriptsDir(context, skillId), scriptName)

    /** {filesDir}/skills/lib */
    fun libDir(context: Context): File = File(rootDir(context), LIB)

    // ── Assets API 字符串路径 ────────────────────────────────────

    /** "skills/{skillId}"（目录自身，无尾部段） */
    fun assetSkillDir(skillId: String): String = "$RELATIVE_ROOT/$skillId"

    /** "skills/{skillId}/{relativePath}" */
    fun assetSkillPath(skillId: String, relativePath: String): String =
        "$RELATIVE_ROOT/$skillId/$relativePath"

    /** "skills/lib/{fileName}" */
    fun assetLibPath(fileName: String): String = "$RELATIVE_ROOT/$LIB/$fileName"
}
