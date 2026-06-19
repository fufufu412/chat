package com.example.chat.core.memory.file

/**
 * 记忆文件操作类型
 *
 * 用于 UpdateAgentMemory 工具和 MemoryAgent 的 action 参数校验。
 * 严格枚举，避免 LLM 输出近义词（如 "update"/"replace"）导致静默失败。
 */
enum class MemoryAction {
    /** 替换整个段落 body */
    UPSERT,

    /** 在段落末尾追加一条 bullet（自动加日期前缀） */
    APPEND,

    /** 删除整个段落 */
    DELETE;

    companion object {
        /**
         * 安全解析 action 字符串
         *
         * @param raw LLM 输出的 action 字符串
         * @return 解析后的 MemoryAction，失败返回 null
         */
        fun from(raw: String?): MemoryAction? {
            if (raw.isNullOrBlank()) return null
            return runCatching { valueOf(raw.trim().uppercase()) }.getOrNull()
        }
    }
}
