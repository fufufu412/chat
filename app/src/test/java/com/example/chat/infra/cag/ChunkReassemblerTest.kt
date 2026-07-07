package com.example.chat.infra.cag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * ChunkReassembler 单元测试
 * 验证 chunked event 重组逻辑
 */
class ChunkReassemblerTest {

    private fun makeEnvelope(payload: EventPayload): EventEnvelope =
        EventEnvelope(
            id = EventId.new(),
            kind = if (payload is EventPayload.ChunkedEvent) EventKind.ChunkedEvent else EventKind.TaskOutput,
            timestamp = 1751093436379L,
            source = "test",
            traceId = TraceId.new(),
            userId = UserId("user-1"),
            deviceId = DeviceId("device-1"),
            sessionId = null,
            taskId = null,
            payload = payload,
        )

    @Test
    fun `non-chunked envelope passes through`() {
        val reassembled = mutableListOf<EventEnvelope>()
        val r = ChunkReassembler { reassembled.add(it) }

        val envelope = makeEnvelope(EventPayload.TaskOutput(content = "hello", isDelta = false))
        val result = r.feed(envelope)

        assertEquals(envelope, result)
        assertEquals(1, reassembled.size)
    }

    @Test
    fun `single chunk reassembles immediately`() {
        val original = makeEnvelope(EventPayload.TaskOutput(content = "complete block", isDelta = false))
        val originalJson = CagJson.encodeToString(original)

        val reassembled = mutableListOf<EventEnvelope>()
        val r = ChunkReassembler { reassembled.add(it) }

        val originalId = EventId.new()
        val chunk = makeEnvelope(
            EventPayload.ChunkedEvent(
                originalEventId = originalId,
                chunkIndex = 0,
                totalChunks = 1,
                chunkData = originalJson,
            )
        )
        val result = r.feed(chunk)

        assertNotNull(result)
        assertEquals(original.payload, result!!.payload)
        assertEquals(1, reassembled.size)
        assertEquals(original.id, reassembled[0].id)
    }

    @Test
    fun `multiple chunks assemble in order`() {
        val original = makeEnvelope(EventPayload.TaskThinking(message = "thinking block", isDelta = false))
        val originalJson = CagJson.encodeToString(original)

        // 切分成 3 段（这里直接切字符串，不做边界处理）
        val mid1 = originalJson.length / 3
        val mid2 = 2 * originalJson.length / 3
        val chunk0 = originalJson.substring(0, mid1)
        val chunk1 = originalJson.substring(mid1, mid2)
        val chunk2 = originalJson.substring(mid2)

        val reassembled = mutableListOf<EventEnvelope>()
        val r = ChunkReassembler { reassembled.add(it) }

        val originalId = EventId.new()

        // 第一段 → 应不返回
        val r0 = r.feed(
            makeEnvelope(
                EventPayload.ChunkedEvent(originalId, 0, 3, chunk0)
            )
        )
        assertNull("after chunk 0/3 should not reassemble", r0)

        // 第二段
        val r1 = r.feed(
            makeEnvelope(
                EventPayload.ChunkedEvent(originalId, 1, 3, chunk1)
            )
        )
        assertNull("after chunk 1/3 should not reassemble", r1)

        // 第三段 → 凑齐
        val r2 = r.feed(
            makeEnvelope(
                EventPayload.ChunkedEvent(originalId, 2, 3, chunk2)
            )
        )
        assertNotNull("after chunk 2/3 should reassemble", r2)
        assertEquals(original.id, r2!!.id)
        assertEquals(1, reassembled.size)
    }

    @Test
    fun `chunks for different original_ids are independent`() {
        val reassembled = mutableListOf<EventEnvelope>()
        val r = ChunkReassembler { reassembled.add(it) }

        val id1 = EventId.new()
        val id2 = EventId.new()

        // 给 id1 加一个 chunk
        r.feed(
            makeEnvelope(
                EventPayload.ChunkedEvent(id1, 0, 2, "partial-1-")
            )
        )
        // 给 id2 加一个 chunk
        r.feed(
            makeEnvelope(
                EventPayload.ChunkedEvent(id2, 0, 2, "partial-2-")
            )
        )
        assertEquals(0, reassembled.size)
    }
}
