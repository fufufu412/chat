package com.example.chat.infra.cache

import android.content.Context
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JsonlEventStorage 单元测试
 *
 * 使用 mockk 模拟 Context,使用 java.nio.file.Files 创建临时目录作为 filesDir。
 * 覆盖：
 * 1. appendEvent + loadAll 顺序一致
 * 2. loadLastSummary 取最后一条 summary 事件
 * 3. 不同 event type 都能正确追加
 * 4. 损坏的 JSONL 行被静默跳过
 */
class JsonlEventStorageTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var storage: JsonlEventStorage

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("jsonl-test").toFile()
        context = mockk(relaxed = true)
        every { context.filesDir } returns tempDir
        storage = JsonlEventStorage(context)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `appendEvent writes to JSONL file and loadAll reads back in order`() = runTest {
        val sessionId = "sess-1"
        val event1 = JsonlEventStorage.Event("message", 1000L, mapOf("role" to "user", "content" to "hi"))
        val event2 = JsonlEventStorage.Event("tool_call", 2000L, mapOf("toolName" to "search"))
        val event3 = JsonlEventStorage.Event("tool_result", 3000L, mapOf("result" to "ok"))

        storage.appendEvent(sessionId, event1)
        storage.appendEvent(sessionId, event2)
        storage.appendEvent(sessionId, event3)

        val loaded = storage.loadAll(sessionId)
        assertEquals(3, loaded.size)
        assertEquals("message", loaded[0].type)
        assertEquals("tool_call", loaded[1].type)
        assertEquals("tool_result", loaded[2].type)
        assertEquals("hi", loaded[0].data["content"])
    }

    @Test
    fun `loadLastSummary returns last summary event text`() = runTest {
        val sessionId = "sess-summary"
        storage.appendEvent(sessionId, JsonlEventStorage.Event(
            "message", 1L, mapOf("content" to "hello")
        ))
        storage.appendEvent(sessionId, JsonlEventStorage.Event(
            "summary", 2L, mapOf("summary" to "first summary text")
        ))
        storage.appendEvent(sessionId, JsonlEventStorage.Event(
            "summary", 3L, mapOf("summary" to "second summary text")
        ))

        val last = storage.loadLastSummary(sessionId)
        assertEquals("second summary text", last)
    }

    @Test
    fun `loadLastSummary returns null when no summary exists`() = runTest {
        val sessionId = "sess-no-summary"
        storage.appendEvent(sessionId, JsonlEventStorage.Event(
            "message", 1L, mapOf("content" to "no summary here")
        ))
        val last = storage.loadLastSummary(sessionId)
        assertNull(last)
    }

    @Test
    fun `loadAll returns empty list when no file exists`() = runTest {
        val loaded = storage.loadAll("nonexistent-session")
        assertTrue(loaded.isEmpty())
    }

    @Test
    fun `corrupted JSONL line is silently skipped`() = runTest {
        val sessionId = "sess-corrupt"
        storage.appendEvent(sessionId, JsonlEventStorage.Event(
            "message", 1L, mapOf("content" to "valid")
        ))
        // 手动追加一行损坏 JSON
        val file = File(tempDir, "sessions/$sessionId.jsonl")
        file.appendText("not valid json\n", Charsets.UTF_8)
        storage.appendEvent(sessionId, JsonlEventStorage.Event(
            "message", 2L, mapOf("content" to "valid after corrupt")
        ))

        val loaded = storage.loadAll(sessionId)
        // 损坏行被跳过,保留 2 条有效事件
        assertEquals(2, loaded.size)
        assertEquals("valid", loaded[0].data["content"])
        assertEquals("valid after corrupt", loaded[1].data["content"])
    }

    @Test
    fun `sessionId with unsafe characters is sanitized`() = runTest {
        val unsafeSessionId = "sess/with:unsafe*chars"
        storage.appendEvent(unsafeSessionId, JsonlEventStorage.Event(
            "message", 1L, mapOf("content" to "hi")
        ))
        val path = storage.sessionFilePath(unsafeSessionId)
        assertNotNull(path)
        assertTrue("file path should not contain unsafe chars",
            !path.contains('/') || path.split('/').last().matches(Regex("[a-zA-Z0-9._-]+\\.jsonl")))
    }

    @Test
    fun `deleteSession removes file and backups`() = runTest {
        val sessionId = "sess-to-delete"
        storage.appendEvent(sessionId, JsonlEventStorage.Event("message", 1L, mapOf("content" to "x")))

        assertTrue(storage.sessionFilePath(sessionId).let { File(it).exists() })
        storage.deleteSession(sessionId)
        assertTrue(!storage.sessionFilePath(sessionId).let { File(it).exists() })
    }

    @Test
    fun `appendAPIMessage and loadAPIMessages roundtrip preserves tool calls`() = runTest {
        val sessionId = "sess-tool-roundtrip"
        val assistantMsg = APIMessage(
            role = "assistant",
            content = "calling search",
            toolCalls = listOf(
                ToolCall(
                    id = "tc_001",
                    type = "function",
                    function = ToolCallFunction(name = "search", arguments = "{\"q\":\"test\"}")
                )
            )
        )
        val toolMsg = APIMessage(
            role = "tool",
            content = "search result",
            toolCallId = "tc_001"
        )
        storage.appendAPIMessage(sessionId, assistantMsg, role = "assistant")
        storage.appendAPIMessage(sessionId, toolMsg, role = "tool")

        val loaded = storage.loadAPIMessages(sessionId, skipSystem = false)
        assertEquals(2, loaded.size)

        val loadedAssistant = loaded[0] as APIMessage
        assertEquals("assistant", loadedAssistant.role)
        assertEquals(1, loadedAssistant.toolCalls?.size)
        assertEquals("tc_001", loadedAssistant.toolCalls?.first()?.id)
        assertEquals("search", loadedAssistant.toolCalls?.first()?.function?.name)

        val loadedTool = loaded[1] as APIMessage
        assertEquals("tool", loadedTool.role)
        assertEquals("tc_001", loadedTool.toolCallId)
        assertEquals("search result", loadedTool.content)
    }

    @Test
    fun `loadAPIMessages with skipSystem excludes system role`() = runTest {
        val sessionId = "sess-skip-system"
        storage.appendAPIMessage(sessionId,
            APIMessage(role = "system", content = "you are helpful"), role = "system")
        storage.appendAPIMessage(sessionId,
            APIMessage(role = "user", content = "hi"), role = "user")

        val loaded = storage.loadAPIMessages(sessionId, skipSystem = true)
        assertEquals(1, loaded.size)
        assertEquals("user", (loaded[0] as APIMessage).role)
    }

    @Test
    fun `loadAPIMessages returns empty list for empty session`() = runTest {
        val loaded = storage.loadAPIMessages("nonexistent-sess", skipSystem = false)
        assertTrue(loaded.isEmpty())
    }
}