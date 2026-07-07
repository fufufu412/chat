package com.example.chat.core.error

enum class ErrorSeverity { INFO, WARNING, ERROR, CRITICAL }

enum class UiErrorActionKind { RETRY, COPY_DETAILS, OPEN_SETTINGS, FEEDBACK, DISMISS, NONE }

/**
 * OPEN_SETTINGS 动作的跳转目标路由。
 *
 * 由 [UiErrorAction.route] 携带；handler（典型实现：ChatActivity.handleErrorAction）
 * 根据此字段分发到不同的设置入口。
 */
object SettingsRoute {
    /** 系统应用详情页（用于授权麦克风等运行时权限） */
    const val APP_DETAILS = "app_details"

    /** 豆包 TTS 配置弹窗（在当前 Activity 上 showDoubaoTTSConfigDialog） */
    const val DOUBAO_TTS = "doubao_tts"

    /** 豆包 ASR 配置（暂无专属 UI，fallback 到 [APP_DETAILS]） */
    const val DOUBAO_ASR = "doubao_asr"
}

data class UiErrorAction(
    val kind: UiErrorActionKind,
    val label: String,
    val payload: Map<String, Any> = emptyMap(),
    /**
     * 路由目标，仅对 [UiErrorActionKind.OPEN_SETTINGS] 有效。
     * 取值参见 [SettingsRoute]；为空则使用默认（[SettingsRoute.APP_DETAILS]）。
     */
    val route: String? = null
)

data class UiError(
    val code: String,
    val severity: ErrorSeverity,
    val userMessage: String,
    val technicalDetail: String? = null,
    val actions: List<UiErrorAction> = emptyList(),
    val causeChain: List<String> = emptyList(),
    val isDebugOnly: Boolean = false
)
