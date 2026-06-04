package com.example.chat.core.error

enum class ErrorSeverity { INFO, WARNING, ERROR, CRITICAL }

enum class UiErrorActionKind { RETRY, COPY_DETAILS, OPEN_SETTINGS, FEEDBACK, DISMISS, NONE }

data class UiErrorAction(
    val kind: UiErrorActionKind,
    val label: String,
    val payload: Map<String, Any> = emptyMap()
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
