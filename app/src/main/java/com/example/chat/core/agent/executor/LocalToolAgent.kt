package com.example.chat.core.agent.executor

import android.content.Context
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.localtool.core.LocalToolCenter
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.localtool.core.ToolResult
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本地工具子Agent
 *
 * 负责执行设备本地操作：设备信息、应用管理、截图、定位、提醒、新闻等。
 * 底层通过 LocalToolCenter 执行工具调用。
 */
@Singleton
class LocalToolAgent @Inject constructor(
    @ApplicationContext private val context: Context
) : ToolExecutorAgent() {

    override val id: String = "local_agent"
    override val name: String = "本地工具Agent"
    override val description: String =
        "负责执行设备本地操作，包括：设备信息查询、应用管理、屏幕截图与视觉分析、地理定位、定时提醒、新闻获取、网络/系统信息"

    override fun getToolDefinitions(): List<ToolDefinition> {
        return LocalToolProvider.getLocalTools()
    }

    override fun getStatusContext(): String {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        return if (a11yEnabled) {
            "无障碍服务状态: 已启用。analyzeImage 将直接返回 UI 树结构化数据（精确坐标），无需先调用 captureScreen 截图。"
        } else {
            "无障碍服务状态: 未启用。analyzeImage 需要配合 captureScreen 截图使用，通过视觉模型分析图片。"
        }
    }

    companion object {
        /** 耗时较长的工具（如视觉分析）使用更长的超时 */
        private val LONG_TIMEOUT_TOOLS = setOf("analyzeImage")
        private const val LONG_TIMEOUT_MS = 120_000L
    }

    override fun getTimeoutMs(toolName: String): Long {
        return if (toolName in LONG_TIMEOUT_TOOLS) LONG_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
    }

    override suspend fun execute(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val toolCenter = LocalToolCenter.getInstance(context)
            val text = when (val result = toolCenter.callByMethodNameSuspend(toolName, args)) {
                is ToolResult.Success -> result.value?.toString() ?: "执行成功"
                is ToolResult.Error -> "错误: ${result.message}"
                is ToolResult.PendingAuthorization -> "需要授权: ${result.operation.name}"
            }
            ToolExecuteResult(text)
        }
    }
}
