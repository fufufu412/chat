package com.example.chat.core.memory

import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具执行记录管理器
 *
 * 职责：
 * - 按会话存储工具执行记录
 * - 提供 FIFO 淘汰（最多 5 条/会话）
 * - 提供序号生成
 * - 会话结束时清理
 */
@Singleton
class ToolContextManager @Inject constructor() {
    companion object {
        private const val TAG = "ToolContextManager"
        private const val MAX_RECORDS_PER_SESSION = 5
        const val MAX_ARGS_LENGTH = 100
        const val MAX_RESULT_LENGTH = 200
    }

    // ArrayDeque 保证 FIFO 淘汰为 O(1)
    // 注意：构造参数是 initialCapacity，不是 maxSize
    private val sessionRecords = ConcurrentHashMap<String, ArrayDeque<ToolExecutionRecord>>()

    // 序号计数器
    private val sessionSequence = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * 记录工具执行
     */
    fun recordToolExecution(sessionId: String, record: ToolExecutionRecord) {
        val records = sessionRecords.computeIfAbsent(sessionId) {
            ArrayDeque(MAX_RECORDS_PER_SESSION)
        }
        synchronized(records) {
            records.addLast(record)
            while (records.size > MAX_RECORDS_PER_SESSION) {
                records.removeFirst()  // O(1)
            }
        }
    }

    /**
     * 获取下一个序号
     */
    fun nextSequenceIndex(sessionId: String): Int {
        return sessionSequence.computeIfAbsent(sessionId) { AtomicInteger(0) }
            .incrementAndGet()
    }

    /**
     * 获取工具执行记录
     */
    fun getToolRecords(sessionId: String): List<ToolExecutionRecord> {
        val records = sessionRecords[sessionId] ?: return emptyList()
        synchronized(records) { return records.toList() }
    }

    /**
     * 清理会话记录
     */
    fun clearSession(sessionId: String) {
        sessionRecords.remove(sessionId)
        sessionSequence.remove(sessionId)
    }
}
