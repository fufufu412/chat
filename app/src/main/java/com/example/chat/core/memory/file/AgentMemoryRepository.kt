package com.example.chat.core.memory.file

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于文件的持久化记忆仓库
 *
 * 每个角色一个 memory.md 文件，路径：filesDir/agent_memory/<roleId>/memory.md
 *
 * 特性：
 * - 内存缓存层：消除每次润色的文件 IO（v4 #1）
 * - 段落优先级截断：超预算时从尾部（最低优先级）整段丢弃（v4 #2）
 * - 轻量老化标记：appendBullet 自动加 ISO 日期前缀（v4 #3）
 * - 写入幂等验证：upsertSection case-insensitive 匹配，避免重复段落（v4 #4）
 * - 原子写入：tmp 文件 + rename 替换，.bak 备份
 * - 并发安全：每 roleId 一个 Mutex
 */
@Singleton
class AgentMemoryRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "AgentMemoryRepo"

        const val MEMORY_DIR = "agent_memory"
        const val FILE_NAME = "memory.md"
        const val BAK_NAME = "memory.md.bak"
        const val TMP_NAME = "memory.md.tmp"

        const val MAX_FILE_BYTES = 64 * 1024   // 64 KB 上限
        const val MAX_INJECTION_CHARS = 6000     // 注入 prompt 的最大字符数（~1500 tokens）

        /**
         * 段落优先级（数组头部 = 最高优先级）
         * 截断时从尾部（最低优先级）开始整段丢弃
         */
        val SECTION_PRIORITY = listOf(
            "User Profile",            // 最高优先级
            "Key Facts",
            "Preferences",
            "Conversation Anchors",
            "Open Threads"             // 最低优先级，最先被丢弃
        )

        /** 预定义段落（用于 UI 添加段落时的候选列表） */
        val PREDEFINED_SECTIONS = SECTION_PRIORITY

        /**
         * 段落标题中文显示名（仅用于 UI 展示，底层 markdown 仍存英文标题）
         *
         * key 用小写形式匹配（与 normalizeHeading 一致），UI 通过 displayNameOf(heading) 取中文标签。
         * 未知段落标题回退返回原值。
         */
        val SECTION_DISPLAY_NAMES: Map<String, String> = mapOf(
            "user profile" to "用户档案",
            "key facts" to "关键事实",
            "preferences" to "偏好习惯",
            "conversation anchors" to "共同话题",
            "open threads" to "待办跟进"
        )

        /**
         * 获取段落标题的中文显示名（仅 UI 用）
         *
         * @param heading 段落原始标题（任意大小写）
         * @return 中文显示名；若未匹配预定义段落，回退返回原标题
         */
        fun displayNameOf(heading: String): String {
            val normalized = normalizeHeading(heading)
            return SECTION_DISPLAY_NAMES[normalized] ?: heading
        }

        /**
         * 段落标题归一化：用于 case-insensitive 匹配
         */
        fun normalizeHeading(heading: String): String =
            heading.trim().lowercase()
    }

    // ============ 内存缓存层 ============
    private val cache = ConcurrentHashMap<String, AgentMemoryFile>()

    // 每 roleId 一个 Mutex，保证写入原子性
    private val mutexMap = ConcurrentHashMap<String, Mutex>()

    private fun mutexFor(roleId: String): Mutex =
        mutexMap.getOrPut(roleId) { Mutex() }

    /**
     * 获取 memory.md 文件路径
     */
    fun memoryFile(roleId: String): File {
        val dir = File(context.filesDir, MEMORY_DIR).resolve(roleId)
        if (!dir.exists()) dir.mkdirs()
        return dir.resolve(FILE_NAME)
    }

    private fun bakFile(roleId: String): File =
        memoryFile(roleId).resolveSibling(BAK_NAME)

    private fun tmpFile(roleId: String): File =
        memoryFile(roleId).resolveSibling(TMP_NAME)

    // ============ 读取 ============

    /**
     * 加载指定角色的记忆文件
     *
     * 先查缓存，未命中则读文件并回填。
     * 文件不存在或解析失败时返回空 AgentMemoryFile。
     */
    suspend fun load(roleId: String): AgentMemoryFile = withContext(Dispatchers.IO) {
        cache[roleId]?.let { return@withContext it }

        val file = memoryFile(roleId)
        val result = try {
            if (!file.exists() || file.length() == 0L) {
                // 文件不存在，返回空对象（不自动创建，写入时再创建）
                AgentMemoryFile.empty(roleId, file.absolutePath)
            } else {
                val content = file.readText(Charsets.UTF_8)
                AgentMemoryFile.fromMarkdown(roleId, file.absolutePath, content)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load memory for $roleId, trying .bak: ${e.message}")
            loadFromBackup(roleId)
        }

        // 回填缓存
        cache[roleId] = result
        result
    }

    /**
     * 尝试从 .bak 恢复
     */
    private fun loadFromBackup(roleId: String): AgentMemoryFile {
        val bak = bakFile(roleId)
        return try {
            if (bak.exists()) {
                val content = bak.readText(Charsets.UTF_8)
                AgentMemoryFile.fromMarkdown(roleId, bak.absolutePath, content)
            } else {
                AgentMemoryFile.empty(roleId, memoryFile(roleId).absolutePath)
            }
        } catch (e2: Exception) {
            Log.e(TAG, "Backup also failed for $roleId: ${e2.message}")
            AgentMemoryFile.empty(roleId, memoryFile(roleId).absolutePath)
        }
    }

    // ============ 写入 ============

    /**
     * 原子保存 AgentMemoryFile 到磁盘，并更新缓存
     *
     * 流程：写 tmp → 旧文件复制到 .bak → tmp rename 到主文件 → 更新缓存
     *
     * 注意：本方法**不持有 mutex**。调用方负责加锁（段落级 API 已在外层加锁）。
     * kotlinx.coroutines.sync.Mutex 不可重入，同一协程二次 lock 会死锁。
     */
    private suspend fun saveLocked(file: AgentMemoryFile): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val main = memoryFile(file.roleId)
            val tmp = tmpFile(file.roleId)
            val bak = bakFile(file.roleId)

            val markdown = file.toMarkdown()

            // 1. 写 tmp 文件
            tmp.writeText(markdown, Charsets.UTF_8)

            // 2. 旧文件备份到 .bak
            if (main.exists()) {
                main.copyTo(bak, overwrite = true)
            }

            // 3. 原子替换
            tmp.renameTo(main)

            // 4. 更新缓存
            cache[file.roleId] = file.copy(filePath = main.absolutePath)

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save memory for ${file.roleId}: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * 同 saveLocked，但自身负责加锁。供外部直接调用（如 UI 整批替换）。
     */
    suspend fun save(file: AgentMemoryFile): Result<Unit> {
        return mutexFor(file.roleId).withLock {
            saveLocked(file)
        }
    }

    /**
     * 加载文件但不查缓存。仅在已持锁的写入路径中使用，
     * 避免与 load() 内部的 cache 读取竞态。
     */
    private suspend fun loadLocked(roleId: String): AgentMemoryFile = withContext(Dispatchers.IO) {
        cache[roleId]?.let { return@withContext it }
        val file = memoryFile(roleId)
        val result = try {
            if (!file.exists() || file.length() == 0L) {
                AgentMemoryFile.empty(roleId, file.absolutePath)
            } else {
                val content = file.readText(Charsets.UTF_8)
                AgentMemoryFile.fromMarkdown(roleId, file.absolutePath, content)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load memory for $roleId, trying .bak: ${e.message}")
            loadFromBackup(roleId)
        }
        cache[roleId] = result
        result
    }

    // ============ 段落级操作 ============

    /**
     * 插入或替换段落
     *
     * case-insensitive 匹配标题，避免大小写差异导致重复段落（v4 #4）。
     */
    suspend fun upsertSection(roleId: String, heading: String, body: String): Result<Unit> {
        return mutexFor(roleId).withLock {
            val current = loadLocked(roleId)
            val updated = current.upsertSection(heading, body.trimEnd())
            saveLocked(updated)
        }
    }

    /**
     * 在段落末尾追加一条 bullet，自动加 ISO 日期前缀（v4 #3）
     */
    suspend fun appendBullet(roleId: String, heading: String, bullet: String): Result<Unit> {
        return mutexFor(roleId).withLock {
            val current = loadLocked(roleId)
            val updated = current.appendBullet(heading, bullet.trim())
            saveLocked(updated)
        }
    }

    /**
     * 删除整个段落
     */
    suspend fun deleteSection(roleId: String, heading: String): Result<Unit> {
        return mutexFor(roleId).withLock {
            val current = loadLocked(roleId)
            val updated = current.deleteSection(heading)
            if (updated === current) Result.success(Unit)
            else saveLocked(updated)
        }
    }

    /**
     * 从段落中移除指定索引的 bullet
     */
    suspend fun removeBulletAt(roleId: String, heading: String, bulletIndex: Int): Result<Unit> {
        return mutexFor(roleId).withLock {
            val current = loadLocked(roleId)
            val updated = current.removeBulletAt(heading, bulletIndex)
            if (updated === current) Result.success(Unit)
            else saveLocked(updated)
        }
    }

    // ============ Prompt 注入 ============

    /**
     * 获取用于注入润色器 prompt 的 memory 内容
     *
     * 走缓存，无文件 IO。
     * 按 SECTION_PRIORITY 从尾部开始整段丢弃，直到在字符预算内（v4 #2）。
     *
     * @param roleId 角色 ID
     * @param charBudget 字符预算，默认 MAX_INJECTION_CHARS
     * @return 格式化的 markdown 片段，为空则返回 ""
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    suspend fun loadForPrompt(roleId: String, charBudget: Int = MAX_INJECTION_CHARS): String {
        val file = load(roleId)
        if (file.isEmpty) return ""

        val sections = file.sections
        if (sections.isEmpty()) return ""

        // 按优先级排序（高优先级在前）
        val sortedByPriority = sections.sortedBy { section ->
            SECTION_PRIORITY.indexOfFirst {
                normalizeHeading(it) == normalizeHeading(section.heading)
            }.let { if (it < 0) SECTION_PRIORITY.size else it }
        }

        // 累加字符数，从尾部（最低优先级）开始丢弃
        var totalChars = sortedByPriority.sumOf { it.totalChars }
        val resultSections = sortedByPriority.toMutableList()

        while (totalChars > charBudget && resultSections.size > 1) {
            val removed = resultSections.removeLast()
            totalChars -= removed.totalChars
        }

        // 如果只剩一段仍超限，则截断该段 body
        if (resultSections.size == 1 && resultSections[0].totalChars > charBudget) {
            val section = resultSections[0]
            val headerLen = "## ${section.heading}\n".length
            val bodyBudget = (charBudget - headerLen - 20).coerceAtLeast(50)
            val truncatedBody = section.body.take(bodyBudget) + "\n...(truncated)"
            resultSections[0] = MemorySection(section.heading, truncatedBody)
        }

        // 恢复原始顺序（按文件中的顺序输出，保持可读性）
        val originalOrder = file.sections.map { normalizeHeading(it.heading) }
        val finalSections = resultSections.sortedBy { originalOrder.indexOf(normalizeHeading(it.heading)) }

        return buildString {
            finalSections.forEachIndexed { idx, section ->
                if (idx > 0) append("\n\n")
                append("## ").appendLine(section.heading)
                append(section.body)
            }
        }
    }

    // ============ 缓存管理 ============

    /**
     * 失效指定角色的缓存
     *
     * 角色切换、用户手动清空等场景调用。
     * 不删除磁盘文件，下次 load 时自动重新加载。
     */
    fun invalidate(roleId: String) {
        cache.remove(roleId)
    }

    /**
     * 完全清除记忆（缓存 + 磁盘文件 + 备份）
     */
    suspend fun clearAll(roleId: String): Result<Unit> {
        mutexFor(roleId).withLock {
            return try {
                withContext(Dispatchers.IO) {
                    memoryFile(roleId).takeIf { it.exists() }?.delete()
                    bakFile(roleId).takeIf { it.exists() }?.delete()
                }
                cache.remove(roleId)
                Result.success(Unit)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear memory for $roleId: ${e.message}")
                Result.failure(e)
            }
        }
    }

    /**
     * 获取当前缓存中的文件（仅用于调试）
     */
    fun peekCache(roleId: String): AgentMemoryFile? = cache[roleId]
}
