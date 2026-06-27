package com.example.chat.core.error

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ErrorPresenter @Inject constructor() {

    /**
     * 把内部 provider id 转成对用户友好的名字。
     */
    private fun friendlyProviderName(provider: String): String = when (provider.lowercase()) {
        "openai" -> "OpenAI"
        "anthropic", "claude" -> "Claude"
        "deepseek" -> "DeepSeek"
        "qwen", "tongyi", "dashscope" -> "通义千问"
        "doubao", "volcengine", "ark" -> "豆包"
        "local", "ollama", "llamacpp" -> "本地模型"
        "zhipu", "glm", "bigmodel" -> "智谱"
        "moonshot", "kimi" -> "Kimi"
        "wenxin", "ernie", "qianfan" -> "文心一言"
        "minimax", "abab" -> "MiniMax"
        else -> provider.ifBlank { "服务商" }
    }

    fun present(error: Any, messageId: String? = null): UiError {
        val payload = if (messageId != null) mapOf("messageId" to messageId) else emptyMap()
        return when (error) {
            is AgentError.LLMError.Network -> UiError(
                code = "LLM.NETWORK",
                severity = ErrorSeverity.WARNING,
                userMessage = "网络有点慢，请稍后再试",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                ),
                technicalDetail = error.cause?.message
            )
            is AgentError.LLMError.RateLimit -> UiError(
                code = "LLM.RATE_LIMIT",
                severity = ErrorSeverity.INFO,
                userMessage = "请求有点频繁，让我喘口气～稍等一下再点我试试",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload)),
                technicalDetail = error.cause?.message
            )
            is AgentError.LLMError.Auth -> {
                val provider = error.provider.ifBlank { "这个" }
                val providerLabel = friendlyProviderName(provider)
                val quotaKeywords = listOf(
                    "insufficient_quota", "quota", "billing", "balance", "余额", "欠费"
                )
                val isQuota = quotaKeywords.any {
                    error.providerErrorCode?.contains(it, ignoreCase = true) == true
                }
                val code = if (isQuota) "LLM.AUTH.QUOTA" else "LLM.AUTH"
                val msg = when {
                    isQuota -> "哎呀，$providerLabel 的额度好像用光啦～去后台充值或换个 API Key 吧"
                    error.httpStatus == 403 -> "$providerLabel 不让我访问呢～检查一下权限或换个 Key 试试？"
                    else -> "$providerLabel 说钥匙不对哦～去设置里更新一下 API Key 吧"
                }
                UiError(
                    code = code,
                    severity = ErrorSeverity.ERROR,
                    userMessage = msg,
                    actions = listOf(
                        UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去设置"),
                        UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                    ),
                    technicalDetail = error.providerErrorCode ?: error.cause?.message
                )
            }
            is AgentError.LLMError.Server -> {
                val provider = error.provider.ifBlank { "服务商" }
                val providerLabel = friendlyProviderName(provider)
                val sc = error.statusCode
                val (code, msg) = when (sc) {
                    502, 504 -> "LLM.SERVER.BAD_GATEWAY" to "$providerLabel 的网关在打盹儿～再试一次吧"
                    503 -> "LLM.SERVER.UNAVAILABLE" to "$providerLabel 临时下线维护中～一会儿再来找我聊天"
                    in 500..599 -> "LLM.SERVER" to "$providerLabel 服务器打了个喷嚏～稍等再试"
                    else -> "LLM.SERVER" to "$providerLabel 返回了一个我看不懂的状态～稍后再试吧"
                }
                UiError(
                    code = code,
                    severity = ErrorSeverity.WARNING,
                    userMessage = msg,
                    actions = listOf(
                        UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                        UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                    ),
                    technicalDetail = error.providerErrorCode ?: error.cause?.message
                )
            }
            is AgentError.LLMError.NotFound -> {
                val providerLabel = friendlyProviderName(error.provider.ifBlank { "服务商" })
                UiError(
                    code = "LLM.NOT_FOUND",
                    severity = ErrorSeverity.ERROR,
                    userMessage = "$providerLabel 说找不到这个模型～去设置里换个模型名称吧",
                    actions = listOf(
                        UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去设置"),
                        UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                    ),
                    technicalDetail = error.providerErrorCode ?: error.cause?.message
                )
            }
            is AgentError.LLMError.ContentFiltered -> {
                val providerLabel = friendlyProviderName(error.provider.ifBlank { "模型" })
                UiError(
                    code = "LLM.CONTENT_FILTERED",
                    severity = ErrorSeverity.WARNING,
                    userMessage = "$providerLabel 觉得这条消息有点小敏感～换种说法试试？",
                    actions = listOf(
                        UiErrorAction(UiErrorActionKind.RETRY, "换个说法", payload),
                        UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                    ),
                    technicalDetail = error.providerErrorCode ?: error.cause?.message
                )
            }
            is AgentError.LLMError.Empty -> UiError(
                code = "LLM.EMPTY",
                severity = ErrorSeverity.WARNING,
                userMessage = "这一轮没收到有效回复",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.LLMError.Timeout -> UiError(
                code = "LLM.TIMEOUT",
                severity = ErrorSeverity.WARNING,
                userMessage = "响应太慢啦，已自动重试仍超时～换个网络或稍后再试吧",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                ),
                technicalDetail = error.cause?.message
            )
            is AgentError.LLMError.Cancelled -> UiError(
                code = "LLM.CANCELLED",
                severity = ErrorSeverity.INFO,
                userMessage = "已停止生成",
                actions = listOf(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
            )
            is AgentError.ToolError.NotFound -> UiError(
                code = "TOOL.NOT_FOUND.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 不可用",
                actions = listOf(UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"))
            )
            is AgentError.ToolError.Permission -> UiError(
                code = "TOOL.PERMISSION.${error.toolName}",
                severity = ErrorSeverity.INFO,
                userMessage = "操作需要你的授权",
                actions = listOf(UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去授权"))
            )
            is AgentError.ToolError.CircuitOpen -> UiError(
                code = "TOOL.CIRCUIT_OPEN.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 暂时不可用，换个方式继续？",
                actions = listOf(UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"))
            )
            is AgentError.ToolError.Timeout -> UiError(
                code = "TOOL.TIMEOUT.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 执行超时",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.ToolError.Execution -> UiError(
                code = "TOOL.EXECUTION.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 执行出错",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.SubAgentError.Stuck -> UiError(
                code = "SUBAGENT.STUCK",
                severity = ErrorSeverity.WARNING,
                userMessage = "子任务好像卡住了",
                actions = listOf(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
            )
            is AgentError.SubAgentError.LLMUnavailable -> UiError(
                code = "SUBAGENT.LLM_UNAVAILABLE",
                severity = ErrorSeverity.WARNING,
                userMessage = "子任务拿不到模型响应",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is MediaError.TTS.NotConfigured -> UiError(
                code = "MEDIA.TTS.NOT_CONFIGURED",
                severity = ErrorSeverity.INFO,
                userMessage = "还没配置 TTS 服务",
                actions = listOf(
                    UiErrorAction(
                        kind = UiErrorActionKind.OPEN_SETTINGS,
                        label = "去设置",
                        route = SettingsRoute.DOUBAO_TTS
                    )
                )
            )
            is MediaError.TTS.ServiceUnavailable -> UiError(
                code = "MEDIA.TTS.SERVICE_UNAVAILABLE",
                severity = ErrorSeverity.WARNING,
                userMessage = "TTS 服务暂时不可用",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is MediaError.TTS.Cancelled -> UiError(
                code = "MEDIA.TTS.CANCELLED",
                severity = ErrorSeverity.INFO,
                userMessage = "已停止播放",
                actions = listOf(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
            )
            is MediaError.Recording.PermissionDenied -> UiError(
                code = "MEDIA.RECORDING.PERMISSION_DENIED",
                severity = ErrorSeverity.ERROR,
                userMessage = "需要麦克风权限才能录音",
                actions = listOf(
                    UiErrorAction(
                        kind = UiErrorActionKind.OPEN_SETTINGS,
                        label = "去设置",
                        route = SettingsRoute.APP_DETAILS
                    )
                )
            )
            is MediaError.ASR.NetworkFailed -> UiError(
                code = "MEDIA.ASR.NETWORK_FAILED",
                severity = ErrorSeverity.WARNING,
                userMessage = "语音识别需要联网",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is MediaError.ASR.NotConfigured -> UiError(
                code = "MEDIA.ASR.NOT_CONFIGURED",
                severity = ErrorSeverity.INFO,
                userMessage = "还没配置语音识别（豆包）服务",
                actions = listOf(
                    UiErrorAction(
                        kind = UiErrorActionKind.OPEN_SETTINGS,
                        label = "去设置",
                        route = SettingsRoute.DOUBAO_ASR
                    )
                )
            )
            is AgentError.Unknown -> UiError(
                code = "UNKNOWN",
                severity = ErrorSeverity.ERROR,
                userMessage = "出了点小问题",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"),
                    UiErrorAction(UiErrorActionKind.FEEDBACK, "反馈")
                ),
                technicalDetail = error.cause?.message
            )
            else -> UiError(
                code = "UNCLASSIFIED",
                severity = ErrorSeverity.ERROR,
                userMessage = "出了点小问题",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"),
                    UiErrorAction(UiErrorActionKind.FEEDBACK, "反馈")
                )
            )
        }
    }
}
