package com.example.chat.core.agent.model.config

/**
 * Agent 通信协议版本定义与注册表
 *
 * 解决协议演进的核心问题：
 * - 无版本标识 → 无法区分"旧格式合法输出"和"新格式解析失败"
 * - 单版本无握手 → 修改协议必须同时改 prompt + 解析器，无法平滑过渡
 *
 * 设计原则：
 * - 检测 + fallback（而非握手协商，LLM 无法真正 negotiate）
 * - 向后兼容：无 protocol_version 字段的输出视为 V1
 * - 版本号整数递增，每个版本声明其支持的字段白名单
 */
object ProtocolVersion {

    /** 当前协议版本（新 prompt 模板中声明的版本） */
    const val CURRENT = 2

    /** 默认版本（无 protocol_version 字段时的降级版本） */
    const val DEFAULT = 1

    /** 协议版本字段名（在 Markdown ## Action 段中的 key） */
    const val FIELD_NAME = "protocol_version"

    /**
     * 版本特征描述：记录每个版本新增/变更的字段，用于日志和诊断
     */
    private val VERSION_CHANGELOG = mapOf(
        1 to VersionInfo(
            version = 1,
            description = "初始版本：Markdown/JSON 双通道协议",
            fields = setOf(
                "type", "prompt", "max_steps", "tool", "args",
                "answer", "skill_id", "confidence"
            )
        ),
        2 to VersionInfo(
            version = 2,
            description = "DAG 并行 + 版本标识 + ask_user",
            addedFields = setOf(
                FIELD_NAME, "id", "depends_on", "question", "options", "context"
            ),
            fields = setOf(
                "type", "prompt", "max_steps", "tool", "args",
                "answer", "skill_id", "confidence",
                FIELD_NAME, "id", "depends_on", "question", "options", "context"
            )
        )
    )

    /**
     * 获取指定版本的合法字段白名单
     *
     * @return 该版本支持的所有字段，未知版本返回最新版本的字段集
     */
    fun getFieldsForVersion(version: Int): Set<String> {
        return VERSION_CHANGELOG[version]?.fields
            ?: VERSION_CHANGELOG[CURRENT]?.fields
            ?: emptySet()
    }

    /**
     * 检测协议版本号
     *
     * @param kvMap 从 Markdown Action 段解析出的 key-value 对
     * @return 版本号（无 protocol_version 字段时返回 DEFAULT）
     */
    fun detect(kvMap: Map<String, String>): Int {
        val raw = kvMap[FIELD_NAME] ?: return DEFAULT
        return raw.trim().toIntOrNull() ?: DEFAULT
    }

    /**
     * 判断给定版本是否已知（在注册表中）
     */
    fun isKnown(version: Int): Boolean = version in VERSION_CHANGELOG

    /**
     * 获取版本描述信息（用于日志/诊断）
     */
    fun getInfo(version: Int): VersionInfo? = VERSION_CHANGELOG[version]

    /**
     * 版本信息描述
     */
    data class VersionInfo(
        val version: Int,
        val description: String,
        /** 该版本支持的完整字段集 */
        val fields: Set<String>,
        /** 该版本相比上一版本新增的字段（可选，用于诊断） */
        val addedFields: Set<String> = emptySet()
    )
}
