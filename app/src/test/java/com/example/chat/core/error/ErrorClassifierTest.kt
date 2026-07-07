package com.example.chat.core.error

import com.example.chat.infra.llm.LLMHttpException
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

    // ───────────── LLMHttpException → 友好 AgentError ─────────────

    @Test
    fun `LLMHttpException 401 maps to Auth with providerErrorCode`() {
        val body = """{"error":{"code":"invalid_api_key","message":"Incorrect API key"}}"""
        val ex = LLMHttpException(provider = "openai", httpCode = 401, errorBody = body)
        val r = classifier.classify(ex, ErrorContext.LLM) as AgentError.LLMError.Auth
        assertEquals("openai", r.provider)
        assertEquals(401, r.httpStatus)
        assertEquals("invalid_api_key", r.providerErrorCode)
    }

    @Test
    fun `LLMHttpException 403 with quota code maps to Auth quota`() {
        val body = """{"error":{"code":"insufficient_quota","message":"You exceeded your current quota"}}"""
        val r = classifier.classify(LLMHttpException("openai", 403, body), ErrorContext.LLM) as AgentError.LLMError.Auth
        assertEquals("insufficient_quota", r.providerErrorCode)
        // Quota 也归 Auth，presenter 通过错误码关键字区分额度/钥匙
    }

    @Test
    fun `LLMHttpException 404 maps to NotFound`() {
        val body = """{"error":{"code":"model_not_found","message":"The model 'foo' does not exist"}}"""
        val r = classifier.classify(LLMHttpException("openai", 404, body), ErrorContext.LLM) as AgentError.LLMError.NotFound
        assertEquals("model_not_found", r.providerErrorCode)
        assertEquals(404, r.httpStatus)
    }

    @Test
    fun `LLMHttpException 400 with context_length maps to ContextLengthExceeded`() {
        val body = """{"error":{"code":"context_length_exceeded","message":"too many tokens"}}"""
        val r = classifier.classify(LLMHttpException("openai", 400, body), ErrorContext.LLM)
        assertTrue(r is AgentError.LLMError.ContextLengthExceeded)
    }

    @Test
    fun `LLMHttpException 400 with content_filter maps to ContentFiltered`() {
        val body = """{"error":{"code":"content_policy_violation","message":"unsafe content"}}"""
        val r = classifier.classify(LLMHttpException("openai", 400, body), ErrorContext.LLM) as AgentError.LLMError.ContentFiltered
        assertEquals("content_policy_violation", r.providerErrorCode)
        assertEquals(400, r.httpStatus)
    }

    @Test
    fun `LLMHttpException 400 with safety maps to ContentFiltered`() {
        val body = """{"error":{"code":"safety","message":"触发了安全策略"}}"""
        val r = classifier.classify(LLMHttpException("doubao", 400, body), ErrorContext.LLM) as AgentError.LLMError.ContentFiltered
        assertEquals("doubao", r.provider)
    }

    @Test
    fun `LLMHttpException 429 maps to RateLimit`() {
        val r = classifier.classify(LLMHttpException("openai", 429, """{"error":{"code":"rate_limit"}}"""), ErrorContext.LLM)
        assertTrue(r is AgentError.LLMError.RateLimit)
    }

    @Test
    fun `LLMHttpException 500 maps to Server`() {
        val r = classifier.classify(LLMHttpException("openai", 500, "internal"), ErrorContext.LLM) as AgentError.LLMError.Server
        assertEquals(500, r.statusCode)
        assertEquals("openai", r.provider)
    }

    @Test
    fun `LLMHttpException 502 maps to Server with bad_gateway semantic via statusCode`() {
        val r = classifier.classify(LLMHttpException("openai", 502, "bad gateway"), ErrorContext.LLM) as AgentError.LLMError.Server
        assertEquals(502, r.statusCode)
    }

    @Test
    fun `LLMHttpException 408 maps to Timeout`() {
        val r = classifier.classify(LLMHttpException("openai", 408, "request timeout"), ErrorContext.LLM)
        assertTrue(r is AgentError.LLMError.Timeout)
    }

    @Test
    fun `LLMHttpException with non-JSON body still classifies by httpCode`() {
        val r = classifier.classify(LLMHttpException("openai", 500, "<html>cloudflare error</html>"), ErrorContext.LLM) as AgentError.LLMError.Server
        assertEquals(500, r.statusCode)
        // providerErrorCode 可能为 null（无法从 HTML 解析），但不影响分类
    }

    @Test
    fun `LLMHttpException anthropic 401 maps to Auth with anthropic provider`() {
        val body = """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""
        val r = classifier.classify(LLMHttpException("anthropic", 401, body), ErrorContext.LLM) as AgentError.LLMError.Auth
        assertEquals("anthropic", r.provider)
        assertEquals("authentication_error", r.providerErrorCode)
    }
}

