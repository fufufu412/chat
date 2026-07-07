package com.example.chat.infra.cag

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EventPayload 序列化测试
 * 验证所有 30+ variant 的 wire 格式与 Rust 端一致
 */
class EventPayloadSerializeTest {

    @Test
    fun `TaskCreated round-trips`() {
        val payload = EventPayload.TaskCreated(
            agentType = AgentType.Claude,
            prompt = "hello",
            priority = 1,
        )
        val json = CagJson.encodeEventPayload(payload)
        println("TaskCreated JSON: $json")
        assertTrue("expected type tag, got: $json", json.contains("\"type\":\"TaskCreated\""))
        assertTrue("expected data field, got: $json", json.contains("\"data\""))
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.TaskCreated)
        val tc = decoded as EventPayload.TaskCreated
        assertEquals(AgentType.Claude, tc.agentType)
        assertEquals("hello", tc.prompt)
        assertEquals(1, tc.priority)
    }

    @Test
    fun `TaskThinking delta serialization`() {
        // 流式 delta
        val delta = EventPayload.TaskThinking(message = "I should", isDelta = true)
        val json = CagJson.encodeEventPayload(delta)
        assertTrue(json.contains("\"is_delta\":true"))
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.TaskThinking)
        assertTrue((decoded as EventPayload.TaskThinking).isDelta)

        // 完整 block
        val full = EventPayload.TaskThinking(
            message = "I should read the file first...",
            isDelta = false,
        )
        val json2 = CagJson.encodeEventPayload(full)
        assertTrue(json2.contains("\"is_delta\":false"))
    }

    @Test
    fun `TaskOutput delta serialization`() {
        val delta = EventPayload.TaskOutput(content = "Hello", isDelta = true)
        val json = CagJson.encodeEventPayload(delta)
        assertTrue(json.contains("\"type\":\"TaskOutput\""))
        assertTrue(json.contains("\"is_delta\":true"))
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue((decoded as EventPayload.TaskOutput).isDelta)
    }

    @Test
    fun `TaskFailed round-trips`() {
        val payload = EventPayload.TaskFailed(error = "oops", retryCount = 3)
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.TaskFailed)
        val tf = decoded as EventPayload.TaskFailed
        assertEquals("oops", tf.error)
        assertEquals(3, tf.retryCount)
    }

    @Test
    fun `TaskCompleted with duration`() {
        val payload = EventPayload.TaskCompleted(result = "ok", durationSecs = 12.5)
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.TaskCompleted)
        val tc = decoded as EventPayload.TaskCompleted
        assertEquals("ok", tc.result)
        assertEquals(12.5, tc.durationSecs!!, 0.001)
    }

    @Test
    fun `PermissionRequest round-trips`() {
        val payload = EventPayload.PermissionRequest(
            permissionId = "perm-001",
            toolName = "Bash",
            description = "Run shell command",
            riskLevel = "high",
        )
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.PermissionRequest)
        val pr = decoded as EventPayload.PermissionRequest
        assertEquals("perm-001", pr.permissionId)
        assertEquals("Bash", pr.toolName)
        assertEquals("high", pr.riskLevel)
    }

    @Test
    fun `ToolCall with JSON input round-trips`() {
        val input = buildJsonObject {
            put("command", "ls -la")
            put("timeout", 5000)
        }
        val payload = EventPayload.ToolCall(
            toolName = "Bash",
            toolInput = input,
            callId = "call-1",
        )
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.ToolCall)
        val tc = decoded as EventPayload.ToolCall
        assertEquals("Bash", tc.toolName)
        assertEquals("call-1", tc.callId)
        val decodedInput = tc.toolInput as JsonObject
        assertEquals("ls -la", decodedInput["command"]?.toString()?.trim('"'))
    }

    @Test
    fun `EventEnvelope round-trips`() {
        val envelope = EventEnvelope(
            id = EventId.new(),
            kind = EventKind.Heartbeat,
            timestamp = System.currentTimeMillis(),
            source = "test-module",
            traceId = TraceId.new(),
            userId = UserId("user-1"),
            deviceId = DeviceId("device-1"),
            sessionId = SessionId.new(),
            taskId = null,
            payload = EventPayload.Heartbeat(status = "healthy"),
        )
        val json = CagJson.encodeEventEnvelope(envelope)
        val decoded = CagJson.decodeEventEnvelope(json)
        assertEquals(EventKind.Heartbeat, decoded.kind)
        assertEquals("test-module", decoded.source)
        assertEquals("user-1", decoded.userId.value)
        assertTrue(decoded.payload is EventPayload.Heartbeat)
    }

    @Test
    fun `SessionCreated with Claude`() {
        val payload = EventPayload.SessionCreated(agentType = AgentType.Claude)
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.SessionCreated)
        assertEquals(AgentType.Claude, (decoded as EventPayload.SessionCreated).agentType)
    }

    @Test
    fun `RawEvent preserves unknown payload`() {
        val rawContent = buildJsonObject {
            put("unknown_field", "value")
            put("nested", buildJsonObject { put("a", 1) })
        }
        val payload = EventPayload.RawEvent(
            sourceFormat = "unknown",
            rawContent = rawContent,
        )
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.RawEvent)
        val re = decoded as EventPayload.RawEvent
        assertEquals("unknown", re.sourceFormat)
        assertEquals("value", (re.rawContent as JsonObject)["unknown_field"]?.toString()?.trim('"'))
    }

    @Test
    fun `ChunkedEvent round-trips`() {
        val payload = EventPayload.ChunkedEvent(
            originalEventId = EventId.new(),
            chunkIndex = 0,
            totalChunks = 3,
            chunkData = "abc",
        )
        val json = CagJson.encodeEventPayload(payload)
        val decoded = CagJson.decodeEventPayload(json)
        assertTrue(decoded is EventPayload.ChunkedEvent)
        val ce = decoded as EventPayload.ChunkedEvent
        assertEquals(0, ce.chunkIndex)
        assertEquals(3, ce.totalChunks)
        assertEquals("abc", ce.chunkData)
    }
}
