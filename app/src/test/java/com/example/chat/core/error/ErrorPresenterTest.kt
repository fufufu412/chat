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
}
