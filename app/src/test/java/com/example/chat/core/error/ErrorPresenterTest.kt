package com.example.chat.core.error

import org.junit.Assert.*
import org.junit.Test

class ErrorPresenterTest {

    private val presenter = ErrorPresenter()

    @Test
    fun `LLMError Network maps to friendly warning with retry and copy actions`() {
        val ui = presenter.present(AgentError.LLMError.Network())
        assertEquals(ErrorSeverity.WARNING, ui.severity)
        assertTrue(ui.userMessage.contains("网络"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY })
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.COPY_DETAILS })
    }

    @Test
    fun `LLMError Auth maps to error severity with settings action`() {
        val ui = presenter.present(AgentError.LLMError.Auth())
        assertEquals(ErrorSeverity.ERROR, ui.severity)
        assertTrue(ui.userMessage.contains("API"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `LLMError RateLimit maps to info with retry`() {
        val ui = presenter.present(AgentError.LLMError.RateLimit())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY })
    }

    @Test
    fun `LLMError Cancelled maps to info with dismiss`() {
        val ui = presenter.present(AgentError.LLMError.Cancelled())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.DISMISS })
    }

    @Test
    fun `ToolError NotFound includes tool name in message`() {
        val ui = presenter.present(AgentError.ToolError.NotFound("webSearch"))
        assertTrue(ui.userMessage.contains("webSearch"))
    }

    @Test
    fun `MediaError TTS NotConfigured has open settings action with TTS route`() {
        val ui = presenter.present(MediaError.TTS.NotConfigured())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        val settingsAction = ui.actions.first { it.kind == UiErrorActionKind.OPEN_SETTINGS }
        assertEquals(SettingsRoute.DOUBAO_TTS, settingsAction.route)
    }

    @Test
    fun `MediaError TTS ServiceUnavailable has retry action`() {
        val ui = presenter.present(MediaError.TTS.ServiceUnavailable())
        assertEquals(ErrorSeverity.WARNING, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY })
    }

    @Test
    fun `MediaError TTS Cancelled has dismiss action`() {
        val ui = presenter.present(MediaError.TTS.Cancelled())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.DISMISS })
    }

    @Test
    fun `MediaError ASR NotConfigured has open settings action with ASR route`() {
        val ui = presenter.present(MediaError.ASR.NotConfigured())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        val settingsAction = ui.actions.first { it.kind == UiErrorActionKind.OPEN_SETTINGS }
        assertEquals(SettingsRoute.DOUBAO_ASR, settingsAction.route)
    }

    @Test
    fun `MediaError Recording PermissionDenied has open settings action with APP_DETAILS route`() {
        val ui = presenter.present(MediaError.Recording.PermissionDenied())
        assertEquals(ErrorSeverity.ERROR, ui.severity)
        val settingsAction = ui.actions.first { it.kind == UiErrorActionKind.OPEN_SETTINGS }
        assertEquals(SettingsRoute.APP_DETAILS, settingsAction.route)
    }

    @Test
    fun `MediaError Recording PermissionDenied has open settings action`() {
        val ui = presenter.present(MediaError.Recording.PermissionDenied())
        assertEquals(ErrorSeverity.ERROR, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `AgentError Unknown has feedback action`() {
        val ui = presenter.present(AgentError.Unknown())
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.FEEDBACK })
    }

    @Test
    fun `code is populated for every error type`() {
        val codes = listOf(
            presenter.present(AgentError.LLMError.Network()).code,
            presenter.present(AgentError.LLMError.Auth()).code,
            presenter.present(AgentError.ToolError.NotFound("x")).code,
            presenter.present(AgentError.SubAgentError.Stuck(0)).code,
            presenter.present(MediaError.TTS.NotConfigured()).code,
            presenter.present(AgentError.Unknown()).code
        )
        assertTrue(codes.all { it.isNotBlank() })
    }

    @Test
    fun `every UiError has at least one action including dismiss fallback`() {
        val errors: List<Any> = listOf(
            AgentError.LLMError.Network(),
            AgentError.LLMError.RateLimit(),
            AgentError.LLMError.Auth(),
            AgentError.LLMError.Server(),
            AgentError.LLMError.Empty(),
            AgentError.LLMError.Timeout(),
            AgentError.LLMError.Cancelled(),
            AgentError.ToolError.NotFound("x"),
            AgentError.ToolError.CircuitOpen("x"),
            AgentError.SubAgentError.Stuck(0),
            MediaError.TTS.NotConfigured(),
            MediaError.Recording.PermissionDenied(),
            MediaError.ASR.NetworkFailed(),
            AgentError.Unknown()
        )
        errors.forEach { e ->
            val ui = presenter.present(e)
            assertTrue("actions empty for ${e::class.simpleName}", ui.actions.isNotEmpty())
        }
    }

    // ───────────── provider 错误码 → 可爱风文案 ─────────────

    @Test
    fun `LLMError Auth with openai provider shows friendly provider name in message`() {
        val ui = presenter.present(
            AgentError.LLMError.Auth(
                provider = "openai",
                providerErrorCode = "invalid_api_key",
                httpStatus = 401
            )
        )
        assertEquals(ErrorSeverity.ERROR, ui.severity)
        // 友好名 OpenAI 应出现在提示中
        assertTrue("user message should mention OpenAI, got=${ui.userMessage}", ui.userMessage.contains("OpenAI"))
        assertEquals("LLM.AUTH", ui.code)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `LLMError Auth with insufficient_quota uses quota branch with LLM-AUTH-QUOTA code`() {
        val ui = presenter.present(
            AgentError.LLMError.Auth(
                provider = "openai",
                providerErrorCode = "insufficient_quota",
                httpStatus = 403
            )
        )
        assertEquals("LLM.AUTH.QUOTA", ui.code)
        assertTrue("user message should mention 额度/充值, got=${ui.userMessage}",
            ui.userMessage.contains("额度") || ui.userMessage.contains("充值"))
    }

    @Test
    fun `LLMError Auth with 403 statusCode shows 权限 hint`() {
        val ui = presenter.present(
            AgentError.LLMError.Auth(provider = "anthropic", httpStatus = 403, providerErrorCode = "permission_denied")
        )
        assertTrue("user message should mention 权限, got=${ui.userMessage}", ui.userMessage.contains("权限"))
        // 友好名 Claude 应出现在提示中（anthropic → Claude）
        assertTrue(ui.userMessage.contains("Claude"))
    }

    @Test
    fun `LLMError Server 500 uses friendly provider name and generic message`() {
        val ui = presenter.present(
            AgentError.LLMError.Server(statusCode = 500, provider = "deepseek", providerErrorCode = "internal_error")
        )
        assertEquals("LLM.SERVER", ui.code)
        assertTrue("user message should mention DeepSeek, got=${ui.userMessage}", ui.userMessage.contains("DeepSeek"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY })
    }

    @Test
    fun `LLMError Server 502 uses BAD_GATEWAY code and 网关 wording`() {
        val ui = presenter.present(AgentError.LLMError.Server(statusCode = 502, provider = "openai"))
        assertEquals("LLM.SERVER.BAD_GATEWAY", ui.code)
        assertTrue("user message should mention 网关, got=${ui.userMessage}", ui.userMessage.contains("网关"))
    }

    @Test
    fun `LLMError Server 503 uses UNAVAILABLE code and 维护 wording`() {
        val ui = presenter.present(AgentError.LLMError.Server(statusCode = 503, provider = "openai"))
        assertEquals("LLM.SERVER.UNAVAILABLE", ui.code)
        assertTrue("user message should mention 维护, got=${ui.userMessage}", ui.userMessage.contains("维护"))
    }

    @Test
    fun `LLMError NotFound shows provider name and open settings action`() {
        val ui = presenter.present(
            AgentError.LLMError.NotFound(provider = "openai", providerErrorCode = "model_not_found", httpStatus = 404)
        )
        assertEquals("LLM.NOT_FOUND", ui.code)
        assertTrue(ui.userMessage.contains("OpenAI"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `LLMError ContentFiltered shows provider name and retry action labeled 换个说法`() {
        val ui = presenter.present(
            AgentError.LLMError.ContentFiltered(provider = "anthropic", providerErrorCode = "safety", httpStatus = 400)
        )
        assertEquals("LLM.CONTENT_FILTERED", ui.code)
        assertTrue(ui.userMessage.contains("Claude"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY && it.label == "换个说法" })
    }

    @Test
    fun `technicalDetail contains providerErrorCode when available`() {
        val ui = presenter.present(
            AgentError.LLMError.Auth(provider = "openai", providerErrorCode = "invalid_api_key", httpStatus = 401)
        )
        assertEquals("invalid_api_key", ui.technicalDetail)
    }
}
