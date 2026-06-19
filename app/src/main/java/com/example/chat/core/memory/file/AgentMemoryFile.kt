package com.example.chat.core.memory.file

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * memory.md 中的单个段落
 *
 * @property heading H2 标题文本（不含 "## " 前缀），保留原始大小写
 * @property body 段落正文（不含标题行），可以是纯文本或 bullet 列表
 */
data class MemorySection(
    val heading: String,
    val body: String
) {
    /** 段落总字符数（含 H2 标题行），用于预算计算 */
    val totalChars: Int
        get() = "## $heading\n".length + body.length

    /**
     * 从 body 中解析出 bullet 列表
     *
     * 每行 `- [日期] 内容` 或 `- 内容` 都视为一条 bullet。
     * 返回 Pair(日期字符串?, 文本内容)，日期可能为 null。
     */
    fun parseBullets(): List<Pair<String?, String>> {
        return body.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("- ") }
            .map { line ->
                val content = line.removePrefix("- ")
                // 匹配 "[2026-06-19] xxx" 格式
                val match = Regex("""^\[(\d{4}-\d{2}-\d{2})]\s*(.*)$""").matchEntire(content)
                if (match != null) {
                    match.groupValues[1] to match.groupValues[2]
                } else {
                    null to content
                }
            }
            .toList()
    }
}

/**
 * memory.md 文件的内存表示
 *
 * 包含 frontmatter 元数据 + 段落列表 + 原始 markdown 文本。
 * 所有修改通过 AgentMemoryRepository 进行，保证格式一致性。
 */
data class AgentMemoryFile(
    val roleId: String,
    val sections: List<MemorySection>,
    val lastUpdated: Long = 0L,      // 时间戳（毫秒）
    val version: Int = 0,             // 单调递增版本号
    val filePath: String = ""
) {
    val isEmpty: Boolean
        get() = sections.isEmpty()

    val totalChars: Int
        get() = sections.sumOf { it.totalChars } + FRONTMATTER_ESTIMATED_CHARS

    /**
     * 根据 heading 查找段落（case-insensitive）
     */
    fun findSection(normalizedHeading: String): MemorySection? {
        return sections.firstOrNull { AgentMemoryRepository.normalizeHeading(it.heading) == normalizedHeading }
    }

    /**
     * 替换或新增段落
     *
     * @param heading 段落标题（保留原始大小写）
     * @param body 新的段落 body
     * @return 更新后的 AgentMemoryFile
     */
    fun upsertSection(heading: String, body: String): AgentMemoryFile {
        val normalized = AgentMemoryRepository.normalizeHeading(heading)
        val existingIndex = sections.indexOfFirst {
            AgentMemoryRepository.normalizeHeading(it.heading) == normalized
        }
        val newSections = if (existingIndex >= 0) {
            // 替换，保留原标题的大小写（用第一个匹配的标题）
            sections.toMutableList().apply {
                val originalHeading = get(existingIndex).heading
                set(existingIndex, MemorySection(originalHeading, body))
            }
        } else {
            // 新增，追加到末尾
            sections + MemorySection(heading, body)
        }
        return copy(
            sections = newSections,
            lastUpdated = System.currentTimeMillis(),
            version = version + 1
        )
    }

    /**
     * 删除段落
     */
    fun deleteSection(heading: String): AgentMemoryFile {
        val normalized = AgentMemoryRepository.normalizeHeading(heading)
        val newSections = sections.filter {
            AgentMemoryRepository.normalizeHeading(it.heading) != normalized
        }
        if (newSections.size == sections.size) return this  // 没变化
        return copy(
            sections = newSections,
            lastUpdated = System.currentTimeMillis(),
            version = version + 1
        )
    }

    /**
     * 在指定段落末尾追加一条 bullet（自动加日期前缀）
     */
    fun appendBullet(heading: String, bullet: String): AgentMemoryFile {
        val normalized = AgentMemoryRepository.normalizeHeading(heading)
        val existing = findSection(normalized)
        val datePrefix = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val datedBullet = "- [$datePrefix] $bullet"

        val newBody = if (existing != null) {
            val current = existing.body
            if (current.isBlank()) datedBullet
            else if (current.endsWith("\n")) current + datedBullet
            else current + "\n" + datedBullet
        } else {
            datedBullet
        }

        val newHeading = existing?.heading ?: heading
        return upsertSection(newHeading, newBody)
    }

    /**
     * 从段落中移除指定的 bullet（按索引）
     *
     * @param heading 段落标题
     * @param bulletIndex 该段落中的 bullet 索引（从 0 开始）
     */
    fun removeBulletAt(heading: String, bulletIndex: Int): AgentMemoryFile {
        val normalized = AgentMemoryRepository.normalizeHeading(heading)
        val existing = findSection(normalized) ?: return this

        val lines = existing.body.lines().toMutableList()
        var bulletCount = 0
        val iterator = lines.listIterator()
        while (iterator.hasNext()) {
            val line = iterator.next()
            if (line.trim().startsWith("- ")) {
                if (bulletCount == bulletIndex) {
                    iterator.remove()
                    break
                }
                bulletCount++
            }
        }

        val newBody = lines.joinToString("\n").trimEnd('\n')
        return upsertSection(existing.heading, newBody)
    }

    /**
     * 将 AgentMemoryFile 序列化为完整的 markdown 文本
     *
     * 包含 frontmatter 和所有段落。
     */
    fun toMarkdown(): String {
        val frontmatter = buildString {
            appendLine("---")
            appendLine("lastUpdated: ${SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date(lastUpdated))}")
            appendLine("version: $version")
            appendLine("---")
        }

        val body = sections.joinToString("\n\n") { section ->
            "## ${section.heading}\n${section.body}"
        }

        return frontmatter + "\n" + body
    }

    companion object {
        private const val FRONTMATTER_ESTIMATED_CHARS = 80

        /**
         * 创建一个空的 memory 文件（仅用于文件不存在时的初始占位）
         */
        fun empty(roleId: String, filePath: String): AgentMemoryFile {
            return AgentMemoryFile(
                roleId = roleId,
                sections = emptyList(),
                lastUpdated = 0L,
                version = 0,
                filePath = filePath
            )
        }

        /**
         * 从 markdown 文本解析 AgentMemoryFile
         *
         * @param roleId 角色 ID
         * @param filePath 文件路径
         * @param markdown 完整 markdown 文本
         * @return 解析后的 AgentMemoryFile
         */
        fun fromMarkdown(roleId: String, filePath: String, markdown: String): AgentMemoryFile {
            var lastUpdated = 0L
            var version = 0
            var bodyStart = 0

            // 解析 frontmatter
            if (markdown.startsWith("---\n")) {
                val fmEnd = markdown.indexOf("\n---\n", 4)
                if (fmEnd > 0) {
                    val fmContent = markdown.substring(4, fmEnd)
                    fmContent.lineSequence().forEach { line ->
                        val trimmed = line.trim()
                        when {
                            trimmed.startsWith("lastUpdated:") -> {
                                val value = trimmed.removePrefix("lastUpdated:").trim()
                                lastUpdated = runCatching {
                                    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).parse(value)?.time ?: 0L
                                }.getOrDefault(0L)
                            }
                            trimmed.startsWith("version:") -> {
                                val value = trimmed.removePrefix("version:").trim()
                                version = value.toIntOrNull() ?: 0
                            }
                        }
                    }
                    bodyStart = fmEnd + 5 // 跳过 "\n---\n"
                }
            }

            // 解析段落
            val sections = mutableListOf<MemorySection>()
            val body = markdown.substring(bodyStart).trimStart()
            val h2Regex = Regex("""^##\s+(.+)$""", RegexOption.MULTILINE)
            val matches = h2Regex.findAll(body).toList()

            if (matches.isNotEmpty()) {
                for (i in matches.indices) {
                    val heading = matches[i].groupValues[1].trim()
                    val startIdx = matches[i].range.last + 1
                    val endIdx = if (i < matches.size - 1) matches[i + 1].range.first else body.length
                    val sectionBody = body.substring(startIdx, endIdx).trim('\n').trimEnd()
                    sections.add(MemorySection(heading, sectionBody))
                }
            }

            return AgentMemoryFile(
                roleId = roleId,
                sections = sections,
                lastUpdated = lastUpdated,
                version = version,
                filePath = filePath
            )
        }
    }
}
