package com.example.chat.infra.cag

import android.util.Log
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ChunkReassembler"

/**
 * ChunkedEvent 重组器
 *
 * 镜像 Rust 端 cag-mqtt/src/bridge.rs 的 `split_into_chunks`。
 *
 * 当 gateway 端 event > 900KB 时会拆成多个 ChunkedEvent 发出。
 * 客户端按 `original_event_id` 收集 `chunk_data`，到齐后拼接并重新解析为完整 EventEnvelope。
 *
 * 30 秒未到齐视为失败，丢弃 buffer。
 */
class ChunkReassembler(
    private val timeoutMs: Long = 30_000L,
    private val onReassembled: (EventEnvelope) -> Unit,
) {
    private data class Buffer(
        val totalChunks: Int,
        val chunks: ConcurrentHashMap<Int, String>,
        val startedAt: Long,
    )

    private val buffers = ConcurrentHashMap<String, Buffer>()

    /**
     * 喂入一个 envelope：
     * - 如果不是 ChunkedEvent，直接回调 onReassembled 并返回 null
     * - 如果是 ChunkedEvent，缓存并在凑齐时返回完整 envelope（回调 + 返回值）
     * - 超时自动清理
     */
    fun feed(envelope: EventEnvelope): EventEnvelope? {
        val payload = envelope.payload
        if (payload !is EventPayload.ChunkedEvent) {
            // 定期清理过期 buffer
            cleanupStale()
            onReassembled(envelope)
            return envelope
        }

        val key = payload.originalEventId.value.toString()
        val buffer = buffers.computeIfAbsent(key) {
            Buffer(
                totalChunks = payload.totalChunks,
                chunks = ConcurrentHashMap(),
                startedAt = System.currentTimeMillis(),
            )
        }
        buffer.chunks[payload.chunkIndex] = payload.chunkData

        if (buffer.chunks.size < buffer.totalChunks) {
            return null
        }

        // 凑齐：拼接 → 解析
        buffers.remove(key)
        val fullJson = (0 until buffer.totalChunks)
            .mapNotNull { buffer.chunks[it] }
            .joinToString("")

        return try {
            val reassembled = CagJson.decodeFromString<EventEnvelope>(fullJson)
            Log.i(TAG, "Reassembled chunked event: id=${reassembled.id} chunks=${buffer.totalChunks}")
            onReassembled(reassembled)
            reassembled
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse reassembled event: ${e.message}")
            null
        }
    }

    private fun cleanupStale() {
        val now = System.currentTimeMillis()
        val toRemove = buffers.entries.filter { now - it.value.startedAt > timeoutMs }
        toRemove.forEach {
            Log.w(TAG, "Discarding stale chunk buffer: id=${it.key} received=${it.value.chunks.size}/${it.value.totalChunks}")
            buffers.remove(it.key)
        }
    }

    /** 主动清空所有 buffer（用于断线时） */
    fun reset() {
        buffers.clear()
    }
}
