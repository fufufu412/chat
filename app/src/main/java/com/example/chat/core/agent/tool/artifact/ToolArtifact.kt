package com.example.chat.core.agent.tool.artifact

/**
 * 工具执行产生的「实物」事件（Hermes / Spring 风格拦截器产物）。
 *
 * 由 [ToolInterceptor] 在 tool 结果中拦截、解析、转换而来。
 * 通过 [ToolArtifactBus] 推送给 UI 层展示（文件卡片 / MCP App / 图片等）。
 *
 * 与 LLM 可见的 [com.example.chat.core.agent.tool.ToolExecuteResult.text] 完全分离：
 * LLM 收到的是纯文本 observation，UI 收到的是结构化 artifact。
 */
sealed class ToolArtifact {

    /** 本地文件创建（createFile / createSkill / updateSkill 的产物） */
    data class FileArtifact(
        val toolName: String,
        val filePath: String,
        val fileName: String,
        val fileType: String,
        val fileSize: Long,
        /** 当文件来自 skill 创建时，附带 skillId；普通 createFile 为 null */
        val skillId: String? = null
    ) : ToolArtifact()

    /** MCP App 工具就绪（ui:// 资源） */
    data class McpAppArtifact(
        val toolName: String,
        val serverId: String?,
        val serverName: String?,
        val uiUri: String,
        /**
         * 关联的 Claude Code sessionId（仅 ClaudeCodeTool 调用时携带）
         * MCP App HTML 端通过此 sessionId 调 pollClaudeStream 拉取流式状态。
         */
        val sessionId: String? = null,
    ) : ToolArtifact()

    /** 图片生成完成 */
    data class ImageArtifact(
        val toolName: String,
        val imagePath: String
    ) : ToolArtifact()

    /**
     * 脚本产物（executeScript 等长输出脚本的执行结果）。
     *
     * P1 协议化重构:
     * - 配合 [com.example.chat.core.agent.infra.ObservationEnricher] 把长输出落盘到
     *   `filesDir/scripts-output/{skillId}_{ts}.json` 后,UI 渲染产物卡片
     * - LLM 视野内是 `<output ...>summary</output>` 结构化标签(只含摘要 + path)
     * - UI 视野内是 ScriptOutputArtifact(可点击展开完整 JSON / 文本)
     *
     * 字段含义:
     * - [artifactPath] 相对 filesDir 路径(例: `scripts-output/weather_20240625_103015_123456.json`)
     * - [summary] 协议标签内的 human summary(供 UI 卡片副标题复用)
     * - [format] 产物格式:`json` / `txt`(必须与 [com.example.chat.infra.file.FileParser] 白名单对齐)
     * - [skillId] 触发该产物的 skill id(便于 UI 按 skill 聚合)
     */
    data class ScriptOutputArtifact(
        val toolName: String,
        val skillId: String,
        val artifactPath: String,
        val summary: String,
        val format: String,
        val sizeBytes: Long
    ) : ToolArtifact() {
        /** 复用 [FileArtifact] 的 filePath 字段,下游 UI 统一按 filePath 处理 */
        val filePath: String get() = artifactPath
        val fileName: String get() = java.io.File(artifactPath).name
        val fileType: String get() = format
        val fileSize: Long get() = sizeBytes
    }
}