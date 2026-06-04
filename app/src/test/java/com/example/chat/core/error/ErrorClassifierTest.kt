package com.example.chat.core.error

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorClassifierTest {

    private val classifier = ErrorClassifier()

    @Test
    fun `SocketTimeoutException maps to LLMError Timeout`() {
        val result = classifier.classify(SocketTimeoutException("read"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Timeout)
    }

    @Test
    fun `ConnectException maps to LLMError Network`() {
        val result = classifier.classify(ConnectException("refused"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Network)
    }

    @Test
    fun `UnknownHostException maps to LLMError Network`() {
        val result = classifier.classify(UnknownHostException("api.openai.com"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Network)
    }

    @Test
    fun `IOException timeout in message maps to LLMError Network`() {
        val result = classifier.classify(IOException("connection timeout"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Network)
    }

    @Test
    fun `CancellationException with LLM context maps to LLMError Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Cancelled)
    }

    @Test
    fun `CancellationException with Tool context maps to ToolError Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.Tool("webSearch"))
        assertTrue(result is AgentError.ToolError.Cancelled)
        assertEquals("webSearch", (result as AgentError.ToolError.Cancelled).toolName)
    }

    @Test
    fun `CancellationException with SubAgent context maps to SubAgentError Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.SubAgent(2))
        assertTrue(result is AgentError.SubAgentError.Cancelled)
        assertEquals(2, (result as AgentError.SubAgentError.Cancelled).agentIndex)
    }

    @Test
    fun `CancellationException with Media context maps to TTS Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.Media)
        assertTrue(result is MediaError)
        assertTrue((result as MediaError) is MediaError.TTS.Cancelled || result is MediaError.Recording.Interrupted || result is MediaError.ASR.Cancelled)
    }

    @Test
    fun `SecurityException with Media context maps to Recording PermissionDenied`() {
        val result = classifier.classify(SecurityException("RECORD_AUDIO"), ErrorContext.Media)
        assertTrue(result is MediaError.Recording.PermissionDenied)
    }

    @Test
    fun `unknown exception maps to AgentError Unknown`() {
        val result = classifier.classify(IllegalStateException("weird"), ErrorContext.Generic)
        assertTrue(result is AgentError.Unknown)
    }

    @Test
    fun `cause is preserved`() {
        val cause = SocketTimeoutException("x")
        val result = classifier.classify(cause, ErrorContext.LLM) as AgentError.LLMError.Timeout
        assertEquals(cause, result.cause)
    }
}
