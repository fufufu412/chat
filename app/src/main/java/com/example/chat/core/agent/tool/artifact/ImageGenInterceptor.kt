package com.example.chat.core.agent.tool.artifact

import com.example.chat.core.agent.tool.ToolExecuteResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片生成拦截器：把 generateImage 等图像工具产物转为 [ToolArtifact.ImageArtifact]。
 *
 * 触发条件：toolName == "generateImage" 且 result.text 是有效文件路径。
 *
 * 与旧 AgentChatCoordinator.onToolResult 内嵌的图片即时推送等价。
 */
@Singleton
class ImageGenInterceptor @Inject constructor(
    private val bus: ToolArtifactBus
) : ToolInterceptor {

    override val name: String = "ImageGenInterceptor"

    override suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int {
        if (toolName != "generateImage") return 0
        val path = result.text.trim().takeIf { it.isNotBlank() && it != "图片生成失败" } ?: return 0
        bus.publish(
            ToolArtifact.ImageArtifact(
                toolName = toolName,
                imagePath = path
            )
        )
        return 1
    }
}