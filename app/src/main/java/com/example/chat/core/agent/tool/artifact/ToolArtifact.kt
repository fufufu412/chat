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
        val uiUri: String
    ) : ToolArtifact()

    /** 图片生成完成 */
    data class ImageArtifact(
        val toolName: String,
        val imagePath: String
    ) : ToolArtifact()
}