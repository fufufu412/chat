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
    private val toolReflector: ToolReflector,
    private val agentConfigLoader: com.example.chat.core.agent.config.AgentConfigLoader,
) {
    companion object {
        private const val TAG = "ToolExecutor"
        /** 长耗时工具名单（getTimeoutMs 取长超时） */
        private val LONG_TIMEOUT_TOOLS = setOf("analyzeImage", "generateImage", "enhanceImagePrompt", "readFile", "createFile")
        /**
         * 无外层超时工具名单：这些工具内部有自己的超时控制（如 askUser 的 HumanAssistManager.withTimeoutOrNull），
         * 外层 ToolExecutor 不再包裹 withTimeoutOrNull，避免双重超时竞态导致用户响应丢失。
         */
        private val NOOuter_TIMEOUT_TOOLS = setOf("askUser")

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
            val block: suspend () -> ToolExecuteResult = {
                val empty: Map<String, Any?> = emptyMap()
                // askUser 内部有 HumanAssistManager.withTimeoutOrNull 控制超时，
                // 外层不再包裹 withTimeoutOrNull，避免双重超时竞态。
                if (toolName in NOOuter_TIMEOUT_TOOLS) {
                    val toolCenter = LocalToolCenter.getInstance(context, llmProviderFactory, preferencesStorage)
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
                } else {
                    // P1: 本地工具单步超时保护
                    withTimeoutOrNull(getTimeoutMs(toolName)) {
                        val toolCenter = LocalToolCenter.getInstance(context, llmProviderFactory, preferencesStorage)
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
        // 三层粒度熔断检查：传入 argsHash 让 Layer 1 参与判断
        val argsHash = ToolArgsFingerprint.compute(args)
        if (!circuitBreaker.canCallCategorized(sessionId, toolName, argsHash)) {
            Log.w(TAG, "工具 $toolName 已熔断（session=$sessionId, argsHash=$argsHash），跳过调用")
            // 已熔断也尝试拼接反思文本，让 LLM 知道为什么
            val reflection = toolReflector.buildReflection(
                sessionId = sessionId,
                toolName = toolName,
                triggeredLayer = ToolReflector.Layer.TOOL_LEVEL
            )
            val baseMsg = "错误: 工具 $toolName 暂时不可用（连续失败已熔断），请换用其他方式"
            return ToolExecuteResult(
                if (reflection != null) baseMsg + "\n" + reflection else baseMsg,
                isError = true
            )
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
            kotlinx.coroutines.delay(
                agentConfigLoader.effectiveToolConfig(preferencesStorage).deviceActionDelayMs
            )
        }

        // 失败判定：result.isError 是主信号，文本前缀为兜底
        val isFailure = ToolErrorClassifier.isFailure(result) || ObservationUtils.isErrorObservation(result.text)

        val finalResult = if (isFailure) {
            // 分类错误 → 同时记录三层计数 → 拿到本次触发的熔断层 → 让反思器记录素材 → 拼接反思文本
            val category = ToolErrorClassifier.classifyResult(result)
            toolReflector.recordAttempt(sessionId, toolName, args, category, result.text)
            val trip = circuitBreaker.recordFailureCategorized(sessionId, toolName, argsHash, category)
            if (trip != null) {
                Log.w(TAG, "熔断触发: tool=$toolName layer=${trip.layer} count=${trip.count}")
                val reflection = toolReflector.buildReflection(
                    sessionId = sessionId,
                    toolName = toolName,
                    triggeredLayer = trip.layer
                )
                if (reflection != null) result.copy(text = result.text + reflection) else result
            } else {
                result
            }
        } else {
            // 成功 → 清理三层计数 + 反思素材
            circuitBreaker.recordSuccessCategorized(sessionId, toolName, argsHash)
            toolReflector.recordSuccess(sessionId, toolName)
            result
        }

        // 过滤工具结果中的 emoji，避免 emoji 污染 agent 上下文和最终回复
        val cleanText = stripEmojis(finalResult.text)
        return if (cleanText != finalResult.text) finalResult.copy(text = cleanText) else finalResult
    }

    fun getTimeoutMs(toolName: String): Long {
        // user-level 偏好 > agent_config.json 默认值（运行时生效）
        val toolCfg = agentConfigLoader.effectiveToolConfig(preferencesStorage)
        return if (toolName in LONG_TIMEOUT_TOOLS) toolCfg.longTimeoutMs else toolCfg.defaultTimeoutMs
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
