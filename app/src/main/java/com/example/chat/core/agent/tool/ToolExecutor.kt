package com.example.chat.core.agent.tool

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.cli.core.LocalToolCenter
import com.example.chat.infra.cli.core.LocalToolProvider
import com.example.chat.infra.cli.core.ToolResult
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mcpManager: MCPManager,
    private val circuitBreaker: ToolCircuitBreaker,
    private val llmProviderFactory: LLMProviderFactory,
    private val errorClassifier: ErrorClassifier,
    private val preferencesStorage: com.example.chat.infra.storage.PreferencesStorage,
    private val chatDatabase: com.example.chat.infra.storage.ChatDatabase,
) {
    companion object {
        private const val TAG = "ToolExecutor"
        const val DEFAULT_TIMEOUT_MS = 60_000L
        private val LONG_TIMEOUT_TOOLS = setOf("analyzeImage", "askUser", "generateImage", "enhanceImagePrompt", "readFile", "createFile")
        private const val LONG_TIMEOUT_MS = 120_000L
        /** 设备写操作后等待 UI 稳定的延迟时间（保险延迟，AccessibilityTool 内部已有验证） */
        private const val DEVICE_ACTION_DELAY_MS = 200L

        // 匹配 emoji：surrogate pair 序列（补充平面 emoji）+ BMP 上的符号/修饰符
        private val EMOJI_REGEX = Regex(
            "[\ud83c-\ud83e][\udc00-\udfff]" +              // Surrogate Pairs: U+1F000-U+1FFFF
            "|[\u2600-\u27bf]" +                             // Misc Symbols, Dingbats
            "|[\u2300-\u23ff]" +                             // Misc Technical
            "|[\u2b50-\u2b55]" +                             // Stars, circles
            "|[\u00a9\u00ae\u203c\u2049\u2122\u2139]" +     // ©®‼⁉™ℹ
            "|[\ufe0f\u200d\u20e3]"                          // VS16, ZWJ, Keycap
        )

        /** 移除字符串中的 emoji 字符 */
        fun stripEmojis(text: String): String = text.replace(EMOJI_REGEX, "")
    }

    private val deviceMutex = Mutex()

    // 会修改设备状态的工具（需要排他锁）
    private val deviceWriteTools = setOf(
        "tap", "longPress", "inputText", "swipe",
        "a11yTap", "a11yLongPress", "a11ySwipe", "a11yInputText",
        "pressBack", "pressHome",
        "globalAction", "clickByText", "scrollToFind"
    )

    // 只读设备工具（无需互斥，可以并发读取）
    private val deviceReadTools = setOf(
        "captureScreen", "getUITree", "analyzeImage",
        "waitForElement", "getCurrentPageInfo"
    )

    suspend fun executeLocal(toolName: String, args: Map<String, Any?>, sessionId: String? = null): ToolExecuteResult {
        // sessionId → roleId：授权缓存按角色隔离
        val roleId: String? = sessionId?.let { sid ->
            runCatching { chatDatabase.sessionDao().getSession(sid)?.roleId }
                .onFailure { android.util.Log.w(TAG, "查询 session roleId 失败: ${it.message}") }
                .getOrNull()
        }
        return safeExecute(toolName) {
            // P1: 本地工具单步超时保护
            val block: suspend () -> ToolExecuteResult = {
                withTimeoutOrNull(getTimeoutMs(toolName)) {
                    val toolCenter = LocalToolCenter.getInstance(context, llmProviderFactory, preferencesStorage)
                    val empty: Map<String, Any?> = emptyMap()
                    val (text, structured, extra) = when (val result = toolCenter.callByMethodNameSuspend(toolName, args, roleId)) {
                        is ToolResult.Success -> {
                            val value = result.value
                            when (value) {
                                is com.example.chat.core.agent.tool.ToolStructuredResult ->
                                    Triple(value.userMessage, value.structured, value.extra)
                                null -> Triple("执行成功", empty, empty)
                                else -> Triple(value.toString(), empty, empty)
                            }
                        }
                        is ToolResult.Error -> Triple("错误: ${result.message}", empty, empty)
                        is ToolResult.PendingAuthorization -> Triple("需要授权: ${result.operation.name}", empty, empty)
                    }
                    val hasError = text.startsWith("错误:") || text.startsWith("需要授权:")
                    ToolExecuteResult(text, isError = hasError, structured = structured, extra = extra)
                } ?: ToolExecuteResult(
                    "错误: 工具 $toolName 执行超时（${getTimeoutMs(toolName) / 1000}秒）",
                    isError = true
                )
            }

            // 写操作互斥（tap/swipe/输入等会修改设备状态）
            // 读操作（截屏/UI树/分析）不加锁，允许并发
            if (toolName in deviceWriteTools) {
                deviceMutex.withLock { block() }
            } else {
                block()
            }
        }
    }

    suspend fun executeMcp(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val serverId = mcpManager.getServerIdByToolName(toolName)
                ?: return@safeExecute ToolExecuteResult("错误: 未找到工具 '$toolName' 对应的MCP服务", isError = true)
            // P1: MCP 工具单步超时保护，防止一个工具卡死耗尽子 Agent 整体预算
            val result = withTimeoutOrNull(getTimeoutMs(toolName)) {
                mcpManager.invokeTool(serverId, toolName, args)
            } ?: return@safeExecute ToolExecuteResult(
                "错误: 工具 $toolName 执行超时（${getTimeoutMs(toolName) / 1000}秒）",
                isError = true
            )
            Log.d(TAG, "executeMcp[$toolName] success=${result.success}, result=${result.result?.toString()?.take(500)}, error=${result.error}")
            if (result.success) {
                val hasContent = result.result != null
                ToolExecuteResult(
                    text = if (hasContent) result.result.toString() else "执行成功（无返回内容）",
                    serverId = serverId,
                    invokeResult = result,
                    isEmpty = !hasContent
                )
            } else {
                ToolExecuteResult(
                    text = "错误: ${result.error}",
                    serverId = serverId,
                    invokeResult = result,
                    isError = true
                )
            }
        }
    }

    /**
     * 修复历史：原签名为 `sessionId: String = "default"`，所有未传 sessionId
     * 的调用方共享同一熔断计数，互相污染。改为必填参数后编译期强制传入。
     */
    suspend fun execute(toolName: String, args: Map<String, Any?>, sessionId: String): ToolExecuteResult {
        // 把 sessionId 装入协程上下文，供 HumanAssistTool 等需要 sessionId 的工具读取
        return withContext(ToolSessionContext(sessionId)) {
            executeInternal(toolName, args, sessionId)
        }
    }

    private suspend fun executeInternal(
        toolName: String,
        args: Map<String, Any?>,
        sessionId: String
    ): ToolExecuteResult {
        // 熔断检查：工具已熔断时直接返回错误，避免浪费调用
        if (!circuitBreaker.canCall(sessionId, toolName)) {
            Log.w(TAG, "工具 $toolName 已熔断（session=$sessionId），跳过调用")
            return ToolExecuteResult("错误: 工具 $toolName 暂时不可用（连续失败已熔断），请换用其他方式", isError = true)
        }

        // 风险评估：设备写操作前检查页面上下文
        val pageContext = UITreeAccessibilityService.getInstance()?.getPageContext()
        val risk = ToolRiskAssessor.assess(toolName, args, pageContext)
        if (risk.level == RiskLevel.CRITICAL) {
            Log.w(TAG, "高风险操作被阻断: $toolName, 原因: ${risk.reason}")
            return ToolExecuteResult(
                "错误: 检测到高风险操作（${risk.reason}），已自动阻断。请使用 askUser 工具向用户确认后再执行，或换用其他方式完成任务。",
                isError = true
            )
        }
        if (risk.level == RiskLevel.HIGH) {
            Log.i(TAG, "敏感上下文操作: $toolName, ${risk.reason}")
        }

        val result = if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            executeLocal(toolName, args, sessionId)
        } else {
            executeMcp(toolName, args)
        }

        // 设备写操作执行后等待 UI 稳定，避免连续操作导致误触
        if (toolName in deviceWriteTools && !result.isError) {
            kotlinx.coroutines.delay(DEVICE_ACTION_DELAY_MS)
        }

        // 记录成功/失败到熔断器
        // 优先用 result.isError 布尔（工具自身标记，最稳），
        // 文本前缀仅作兜底（兼容 isError 漏标的旧路径）
        val isFailure = result.isError || ObservationUtils.isErrorObservation(result.text)
        if (isFailure) {
            circuitBreaker.recordFailure(sessionId, toolName)
        } else {
            circuitBreaker.recordSuccess(sessionId, toolName)
        }

        // 过滤工具结果中的 emoji，避免 emoji 污染 agent 上下文和最终回复
        val cleanText = stripEmojis(result.text)
        return if (cleanText != result.text) result.copy(text = cleanText) else result
    }

    fun getTimeoutMs(toolName: String): Long {
        return if (toolName in LONG_TIMEOUT_TOOLS) LONG_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
    }

    private suspend fun safeExecute(
        toolName: String,
        block: suspend () -> ToolExecuteResult
    ): ToolExecuteResult {
        return try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "执行工具 $toolName 失败: ${e.message}", e)
            val classified = errorClassifier.classify(e, ErrorContext.Tool(toolName))
            val message = if (classified is AgentError) {
                "[工具 $toolName 失败：${classified::class.simpleName}]"
            } else {
                "[工具 $toolName 失败]"
            }
            ToolExecuteResult(message, isError = true)
        }
    }
}
