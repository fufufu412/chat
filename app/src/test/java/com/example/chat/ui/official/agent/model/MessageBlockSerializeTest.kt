package com.example.chat.ui.official.agent.model

import com.example.chat.infra.cag.CagJson
import com.example.chat.infra.cag.SessionId
import com.example.chat.infra.cag.TaskId
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MessageBlock 序列化往返测试。
 *
 * 验证各子类（含 @Contextual TaskId、类体内 id）能正确 encode/decode，
 * 且 lazy/计算属性（id、timestamp）在往返后保持稳定，可用于历史消息持久化。
 */
class MessageBlockSerializeTest {

    private val taskId = TaskId.new()
    private val sessionId = SessionId.new()

    private fun roundTrip(blocks: List<MessageBlock>): List<MessageBlock> {
        val json = CagJson.instance.encodeToString(
            ListSerializer(MessageBlock.serializer()), blocks
        )
        return CagJson.instance.decodeFromString(
            ListSerializer(MessageBlock.serializer()), json
        )
    }

    @Test
    fun `all block types round-trip and keep ids`() {
        val blocks: List<MessageBlock> = listOf(
            MessageBlock.User("你好", timestamp = 1000L),
            MessageBlock.Thinking(text = "thinking...", isStreaming = false, taskId = taskId, timestamp = 2000L),
            MessageBlock.Output(text = "answer", isStreaming = false, taskId = taskId, timestamp = 3000L),
            MessageBlock.ToolCall(
                toolName = "Read",
                toolInput = null,
                callId = "call-1",
                taskId = taskId,
                result = null,
                timestamp = 4000L,
            ),
            MessageBlock.Progress(percent = 0.5f, message = "half", taskId = taskId, timestamp = 5000L),
            MessageBlock.TaskStatus(state = TaskState.Completed, error = null, taskId = taskId, timestamp = 6000L),
        )

        val decoded = roundTrip(blocks)

        assertEquals("block count", blocks.size, decoded.size)

        // 类型与关键字段保持
        assertTrue(decoded[0] is MessageBlock.User)
        assertEquals("你好", (decoded[0] as MessageBlock.User).text)

        assertTrue(decoded[1] is MessageBlock.Thinking)
        assertEquals("thinking...", (decoded[1] as MessageBlock.Thinking).text)

        assertTrue(decoded[2] is MessageBlock.Output)
        assertEquals("answer", (decoded[2] as MessageBlock.Output).text)

        assertTrue(decoded[3] is MessageBlock.ToolCall)
        assertEquals("call-1", (decoded[3] as MessageBlock.ToolCall).callId)

        assertTrue(decoded[4] is MessageBlock.Progress)
        assertEquals(0.5f, (decoded[4] as MessageBlock.Progress).percent, 0.001f)

        assertTrue(decoded[5] is MessageBlock.TaskStatus)
        assertEquals(TaskState.Completed, (decoded[5] as MessageBlock.TaskStatus).state)

        // 稳定 id（status/progress 按 taskId 生成，往返保持）
        val statusId = (blocks[5] as MessageBlock.TaskStatus).id
        assertEquals(statusId, (decoded[5] as MessageBlock.TaskStatus).id)

        // TaskId 往返保持
        assertEquals(taskId, (decoded[2] as MessageBlock.Output).taskId)
    }

    @Test
    fun `status and progress ids stable for lazy column keys`() {
        val a = MessageBlock.TaskStatus(state = TaskState.Created, taskId = taskId)
        val b = MessageBlock.TaskStatus(state = TaskState.Running, taskId = taskId)
        assertEquals("same taskId → same status id for upsert", a.id, b.id)

        val p1 = MessageBlock.Progress(percent = 0.1f, taskId = taskId)
        val p2 = MessageBlock.Progress(percent = 0.9f, taskId = taskId)
        assertEquals("same taskId → same progress id for upsert", p1.id, p2.id)
    }

    @Test
    fun `map keyed by SessionId serializes via wrapper`() {
        // AgentStore 以 Map<sessionId-string, List<MessageBlock>> 形式持久化，这里验证 wrapper。
        val messages = mapOf(sessionId.toString() to listOf(MessageBlock.User("hi")))
        val json = CagJson.instance.encodeToString(SessionMessages.serializer(), SessionMessages(messages))
        val decoded = CagJson.instance.decodeFromString(SessionMessages.serializer(), json)
        assertEquals(1, decoded.bySession.size)
        assertTrue(decoded.bySession[sessionId.toString()]?.first() is MessageBlock.User)
    }
}
