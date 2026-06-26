package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.tool.currentToolSessionId
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 人工协助工具 —— 供 Agent 在 tool_calls 中以本地工具方式调用 askUser。
 *
 * 超时配置：从 AgentConfigLoader.effectiveAskUserTimeoutMs 动态获取，
 * 用户在设置页修改后下次调用立即生效。
 *
 * 构造函数保持 (Context) 单参数，兼容 LocalToolRegistry 反射实例化。
 * AgentConfigLoader / PreferencesStorage 通过 Hilt EntryPoint 获取。
 *
 * 注意：LLM 主要通过内建工具 `ask_user` 调用（BuiltinToolHandler 处理），
 * 本地工具 `askUser` 作为备用入口保留，两者共享 HumanAssistManager 的排队机制。
 */
@Tool(name = "HumanAssistTool", category = "人工协助")
class HumanAssistTool(private val context: Context) {

    companion object {
        private const val TAG = "HumanAssistTool"

        @InstallIn(SingletonComponent::class)
        @EntryPoint
        interface HumanAssistEntryPoint {
            fun agentConfigLoader(): AgentConfigLoader
            fun preferencesStorage(): PreferencesStorage
        }

        /** 从 Hilt 获取 AgentConfigLoader */
        fun getAgentConfigLoader(appContext: Context): AgentConfigLoader {
            val entryPoint = EntryPointAccessors.fromApplication(
                appContext,
                HumanAssistEntryPoint::class.java
            )
            return entryPoint.agentConfigLoader()
        }

        /** 从 Hilt 获取 PreferencesStorage */
        fun getPreferencesStorage(appContext: Context): PreferencesStorage {
            val entryPoint = EntryPointAccessors.fromApplication(
                appContext,
                HumanAssistEntryPoint::class.java
            )
            return entryPoint.preferencesStorage()
        }
    }

    /**
     * 询问用户
     *
     * @param question 向用户提出的问题
     * @param options 可选的预设选项（逗号分隔）
     * @return 用户回复内容，超时或拒绝返回提示信息
     */
    @ToolMethod(
        title = "请求用户协助",
        description = "向用户提问并等待回复。",
        category = "人工协助"
    )
    suspend fun askUser(
        @ToolParam("question", description = "要向用户提出的问题，需清晰简洁") question: String,
        @ToolParam("options", defaultValue = "", description = "可选项列表，用逗号分隔。留空则让用户自由输入") options: String
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "Agent 请求用户协助: ${question.take(50)}")

            val optionList = if (options.isNotBlank()) {
                options.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                emptyList()
            }

            val appContext = context.applicationContext
            val configLoader = getAgentConfigLoader(appContext)
            val prefs = getPreferencesStorage(appContext)
            val timeoutMs = configLoader.effectiveAskUserTimeoutMs(prefs)

            val result = HumanAssistManager.askUser(
                sessionId = currentToolSessionId(),
                reason = AskUserReason.AGENT_ASK,
                question = question,
                options = optionList,
                timeoutMs = timeoutMs
            )

            if (result != null) {
                "用户回复: $result"
            } else {
                "用户未回复（超时或跳过），请自行决定下一步操作"
            }
        } catch (e: Exception) {
            Log.e(TAG, "请求用户协助失败", e)
            "错误: 请求用户协助失败 - ${e.message}"
        }
    }
}
