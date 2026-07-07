package com.example.chat.infra.cache

import android.content.Context
import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.CacheControlMark
import com.example.chat.core.protocol.MultimodalAPIMessage
import com.example.chat.core.protocol.ToolCall
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * JSONL Append-Only 会话事件存储
 *
 * 参考 Claude Code / Hermes 的会话持久化设计:
 * - 每会话一个 JSONL 文件,路径为 `files/sessions/{sessionId}.jsonl`
 * - 每行一条事件,事件类型包括 message / tool_call / tool_result / summary
 * - 5MB 滚动备份,防止单文件过大
 * - 断电安全:每次 write 立即 flush,FileChannel 不留缓存
 * - 异步 IO + per-session Mutex,保证并发写入不破坏 JSONL 格式
 *
 * 与现有 [ShortTermMemoryStorage] 的区别:
 * - 现有实现是"整文件覆写 JSON 数组",只存 user/bot/typing 文本
 * - 本类按事件 append,完整保留 tool_call/tool_result/压缩摘要
 *
 * P0 修复:解决 tool_call 历史不持久化 + 压缩摘要仅内存两个关键问题。
 */
@Singleton
class JsonlEventStorage @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "JsonlEventStorage"
        private const val SESSIONS_DIR = "sessions"
        /** 单文件 5MB 滚动备份 */
        private const val MAX_FILE_BYTES = 5L * 1024 * 1024

        /** 事件类型常量 */
        const val EVENT_MESSAGE = "message"
        const val EVENT_TOOL_CALL = "tool_call"
        const val EVENT_TOOL_RESULT = "tool_result"
        const val EVENT_SUMMARY = "summary"
    }

    private val dir: File = File(context.filesDir, SESSIONS_DIR)
    private val gson = Gson()
    private val locks = ConcurrentHashMap<String, Mutex>()

    init {
        if (!dir.exists()) {
            dir.mkdirs()
        }
    }

    /**
     * 单条事件（不可变快照）。
     *
     * - type: 事件类型(message/tool_call/tool_result/summary)
     * - ts: 事件时间戳(毫秒)
     * - data: 事件载荷(Map 序列化为 JSON 对象)
     */
    data class Event(
        val type: String,
        val ts: Long,
        val data: Map<String, Any?>
    )

    private fun fileFor(sessionId: String): File {
        val safe = sessionId.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        return File(dir, "$safe.jsonl")
    }

    private fun lockFor(sessionId: String): Mutex =
        locks.getOrPut(sessionId) { Mutex() }

    /**
     * 追加单条事件到指定会话的 JSONL 文件。
     *
     * 流程:获取 per-session Mutex → 检查文件大小决定是否滚动 → append write → flush。
     * 写入失败抛 IOException,调用方决定是否重试。
     */
    suspend fun appendEvent(sessionId: String, event: Event) = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val file = fileFor(sessionId)

            // 文件滚动:超过 5MB 则重命名为带时间戳的备份
            if (file.exists() && file.length() > MAX_FILE_BYTES) {
                val backupName = "${file.nameWithoutExtension}-${System.currentTimeMillis()}.jsonl"
                val backup = File(dir, backupName)
                if (!file.renameTo(backup)) {
                    Log.w(TAG, "滚动文件失败: ${file.absolutePath} → ${backup.absolutePath}")
                }
            }

            val line = gson.toJson(event) + "\n"
            FileOutputStream(file, /* append = */ true).use { fos ->
                fos.write(line.toByteArray(Charsets.UTF_8))
                fos.fd.sync()  // 强制刷盘,断电安全
            }
        }
    }

    /**
     * 加载指定会话的全部事件（按文件顺序）。
     *
     * 反序列化失败的单行被静默跳过,保证容错。
     */
    suspend fun loadAll(sessionId: String): List<Event> = withContext(Dispatchers.IO) {
        val file = fileFor(sessionId)
        if (!file.exists()) return@withContext emptyList()

        lockFor(sessionId).withLock {
            file.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    runCatching { gson.fromJson(line, Event::class.java) }
                        .onFailure { Log.w(TAG, "跳过无效 JSONL 行: $line") }
                        .getOrNull()
                }
        }
    }

    /**
     * 加载指定会话最近一次压缩摘要文本。
     *
     * 用于 ReactRunner.run() 启动时恢复 state.lastContextSummary。
     * 返回 null 表示该会话尚未发生过摘要,或摘要已被新摘要覆盖。
     */
    suspend fun loadLastSummary(sessionId: String): String? = withContext(Dispatchers.IO) {
        loadAll(sessionId)
            .lastOrNull { it.type == EVENT_SUMMARY }
            ?.data
            ?.get("summary") as? String
    }

    /**
     * 加载指定会话的完整消息列表（含 tool_call/tool_result）。
     *
     * 与 [ShortTermMemoryStorage.loadMessages] 的区别:本方法保留完整工具调用历史,
     * 适用于 AgentChatCoordinator 启动时构建 ContextSnapshot。
     */
    suspend fun loadMessages(sessionId: String): List<Map<String, Any?>> = withContext(Dispatchers.IO) {
        loadAll(sessionId)
            .filter { it.type == EVENT_MESSAGE }
            .map { it.data }
    }

    /**
     * 追加一条完整 APIMessage 到 JSONL（含 assistant 的 tool_calls 与 tool 的 toolCallId）。
     *
     * 迭代 1 增强:不再只存元数据,而是序列化整个 message 对象,
     * 重启后可反序列化回 APIMessage,直接用于重建 ReactLoopState.messages。
     *
     * 序列化策略：
     * - APIMessage: 直接序列化为 JSON 对象(标准 OpenAI 协议)
     * - MultimodalAPIMessage: 序列化为 JSON 对象,标记 contentType="multimodal"
     *   以便反序列化时区分
     */
    suspend fun appendAPIMessage(sessionId: String, message: Any, role: String) = withContext(Dispatchers.IO) {
        val json = when (message) {
            is APIMessage -> gson.toJson(message)
            is MultimodalAPIMessage -> {
                val obj = JsonObject()
                obj.addProperty("contentType", "multimodal")
                obj.addProperty("role", message.role)
                obj.add("content", gson.toJsonTree(message.content))
                message.name?.let { obj.addProperty("name", it) }
                obj.toString()
            }
            else -> gson.toJson(message)
        }

        val data = mapOf(
            "messageJson" to json,
            "role" to role,
            "isAPIMessage" to (message is APIMessage),
            "isMultimodal" to (message is MultimodalAPIMessage)
        )

        appendEvent(
            sessionId,
            Event(
                type = EVENT_MESSAGE,
                ts = System.currentTimeMillis(),
                data = data
            )
        )
    }

    /**
     * 加载并重建 APIMessage 列表（迭代 1 重构路径）。
     *
     * 用法：ReactRunner.run() 启动时调用,把磁盘 JSONL 中的完整消息历史回填到
     * ReactLoopState.messages,跳过 system 与首条 user(由 caller 重新注入)。
     *
     * 反序列化规则：
     * - messageJson 是标准 APIMessage JSON → 直接 Gson.fromJson
     * - messageJson 标记 contentType=multimodal → 转为 MultimodalAPIMessage
     * - 损坏行 / 反序列化失败 → 跳过该条,不影响后续消息
     */
    suspend fun loadAPIMessages(
        sessionId: String,
        skipSystem: Boolean = false
    ): List<Any> = withContext(Dispatchers.IO) {
        val events = loadAll(sessionId).filter { it.type == EVENT_MESSAGE }
        events.mapNotNull { event ->
            val msgJson = event.data["messageJson"] as? String ?: return@mapNotNull null
            val isMultimodal = event.data["isMultimodal"] as? Boolean ?: false
            try {
                if (isMultimodal) {
                    // MultimodalAPIMessage 不在本方法处理范围,返回 APIMessage 等价形式
                    gson.fromJson(msgJson, MultimodalAPIMessage::class.java)
                } else {
                    val apiMsg = gson.fromJson(msgJson, APIMessage::class.java)
                    if (skipSystem && apiMsg.role == "system") null else apiMsg
                }
            } catch (e: Exception) {
                Log.w(TAG, "反序列化 APIMessage 失败,跳过该条: ${e.message}")
                null
            }
        }
    }

    /**
     * 删除指定会话的 JSONL 文件（含滚动备份）。
     */
    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            fileFor(sessionId).delete()
            val safe = sessionId.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
            dir.listFiles { f -> f.name.startsWith("$safe-") }
                ?.forEach { it.delete() }
        }
    }

    /**
     * 删除指定会话中的单个事件（按 type + ts 匹配）。
     *
     * ✅ 用于 [com.example.chat.ui.chat.ToolHistoryActivity] 的"按项删除"操作。
     * JSONL 是 append-only 格式，删除需要：
     * 1. 读出所有事件（[loadAll]）
     * 2. 过滤掉要删除的事件
     * 3. 把剩余事件重写回文件（覆写整个文件）
     *
     * 滚动备份文件不参与单条删除（仅全量删除时清理）。
     *
     * @return true 表示成功找到并删除该事件；false 表示未匹配到（事件已被其他线程删除或不存在）
     */
    suspend fun deleteEvent(sessionId: String, event: Event): Boolean = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val file = fileFor(sessionId)
            if (!file.exists()) return@withLock false

            val all = file.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    runCatching { gson.fromJson(line, Event::class.java) }
                        .onFailure { Log.w(TAG, "跳过无效 JSONL 行: $line") }
                        .getOrNull()
                }

            val kept = all.filterNot { it.type == event.type && it.ts == event.ts }
            if (kept.size == all.size) return@withLock false

            // 重写整个文件（覆写）
            FileOutputStream(file, /* append = */ false).use { fos ->
                for (e in kept) {
                    val line = gson.toJson(e) + "\n"
                    fos.write(line.toByteArray(Charsets.UTF_8))
                }
                fos.fd.sync()
            }
            Log.i(TAG, "deleteEvent session=$sessionId type=${event.type} ts=${event.ts} remaining=${kept.size}")
            true
        }
    }

    /**
     * 批量删除事件（按 (type, ts) 集合匹配）。
     *
     * ✅ 用于 [com.example.chat.ui.chat.ToolHistoryActivity] ActionMode 批量删除。
     * 与 [deleteEvent] 共用覆写策略，但一次 IO 完成。
     *
     * @param events 待删除事件列表
     * @return 实际删除的事件数量（按 (type, ts) 匹配，重复视为 1）
     */
    suspend fun deleteEvents(sessionId: String, events: List<Event>): Int = withContext(Dispatchers.IO) {
        if (events.isEmpty()) return@withContext 0
        lockFor(sessionId).withLock {
            val file = fileFor(sessionId)
            if (!file.exists()) return@withContext 0

            val toDelete = events.map { it.type to it.ts }.toHashSet()
            val all = file.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    runCatching { gson.fromJson(line, Event::class.java) }
                        .onFailure { Log.w(TAG, "跳过无效 JSONL 行: $line") }
                        .getOrNull()
                }

            val kept = all.filterNot { (it.type to it.ts) in toDelete }
            val removed = all.size - kept.size
            if (removed == 0) return@withContext 0

            FileOutputStream(file, /* append = */ false).use { fos ->
                for (e in kept) {
                    val line = gson.toJson(e) + "\n"
                    fos.write(line.toByteArray(Charsets.UTF_8))
                }
                fos.fd.sync()
            }
            Log.i(TAG, "deleteEvents session=$sessionId requested=${events.size} removed=$removed remaining=${kept.size}")
            removed
        }
    }

    /**
     * 恢复单条事件到 JSONL 末尾（append-only 撤销）。
     *
     * ✅ 用于 [com.example.chat.ui.chat.ToolHistoryActivity] SnackBar "撤销"操作。
     * 撤销不做原位插入（避免全文件覆写），仅追加到文件末尾。
     * 由于 UI 按 ts 倒序展示，新追加的事件可能位置变化但功能完整。
     */
    suspend fun restoreEvent(sessionId: String, event: Event) = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val file = fileFor(sessionId)
            val line = gson.toJson(event) + "\n"
            FileOutputStream(file, /* append = */ true).use { fos ->
                fos.write(line.toByteArray(Charsets.UTF_8))
                fos.fd.sync()
            }
            Log.i(TAG, "restoreEvent session=$sessionId type=${event.type} ts=${event.ts}")
        }
    }

    /**
     * 获取会话文件路径(调试用)。
     */
    fun sessionFilePath(sessionId: String): String = fileFor(sessionId).absolutePath

    /**
     * 清理过期会话文件（超过 maxAgeMs 未修改的 .jsonl 文件及其滚动备份）。
     *
     * 建议在 App 启动时调用，防止旧 session 文件无限增长。
     *
     * @param maxAgeMs 最大文件年龄（毫秒），默认 7 天
     * @return 清理的文件数量
     */
    suspend fun cleanupExpiredSessions(maxAgeMs: Long = 7 * 24 * 3600 * 1000L): Int = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        var cleaned = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".jsonl") && file.lastModified() < cutoff) {
                if (file.delete()) {
                    cleaned++
                    Log.i(TAG, "cleaned expired session: ${file.name}")
                }
            }
        }
        if (cleaned > 0) {
            Log.i(TAG, "cleanupExpiredSessions: removed $cleaned files (cutoff=${cutoff})")
        }
        cleaned
    }

    /**
     * 加载指定会话的工具调用历史（按时间倒序）。
     *
     * 复用 [loadAll] 解析事件，提取 [EVENT_TOOL_CALL] + [EVENT_TOOL_RESULT] 事件，
     * 按 [Event.ts] 倒序返回，供设置页"工具执行历史"展示。
     *
     * 反序列化失败或 ts 为 0 的事件会被静默跳过。
     */
    suspend fun loadToolCallHistory(sessionId: String, limit: Int = 200): List<Event> = withContext(Dispatchers.IO) {
        loadAll(sessionId)
            .filter { it.type == EVENT_TOOL_CALL || it.type == EVENT_TOOL_RESULT }
            .sortedByDescending { it.ts }
            .take(limit)
    }

    /**
     * 加载指定会话的全部 tool_result 事件（按时间正序）。
     *
     * ✅ v4 新增：供 [com.example.chat.core.agent.react.ReactRunner.run] 启动时
     * 重建 [com.example.chat.core.agent.react.ReactLoopState.toolCallHistory]，
     * 让 [com.example.chat.core.agent.react.ReactContextManager.evictExpiredToolRecords]
     * 跨重启生效。否则 toolCallHistory 在重启后为空，TTL 驱逐机制永远 no-op，
     * 从 [loadAPIMessages] 还原的旧 messages 中的 tool 消息无法被清理，导致无限上下文。
     *
     * 返回顺序为 ts 升序（写入顺序），与重建后的 toolCallHistory 一致。
     * data 字段约定（由 [ReactRunner.processToolResult] 写入）：
     * - toolCallId: String
     * - toolName: String
     * - sequence: Int（保存时是 Int，Gson 反序列化为 Number）
     * - isError: Boolean
     * - observation: String
     */
    suspend fun loadToolCallResultsForReplay(sessionId: String): List<Event> = withContext(Dispatchers.IO) {
        loadAll(sessionId)
            .filter { it.type == EVENT_TOOL_RESULT && it.ts > 0 }
            .sortedBy { it.ts }
    }

    /**
     * 统计指定会话的工具调用事件数量（tool_call + tool_result），含成功/失败计数。
     *
     * 用于设置页副标题的统计展示。失败事件通过解析 `data["isError"]` 字段判断。
     */
    suspend fun getToolCallStats(sessionId: String): ToolCallStats = withContext(Dispatchers.IO) {
        val events = loadAll(sessionId).filter { it.type == EVENT_TOOL_CALL || it.type == EVENT_TOOL_RESULT }
        var toolCallCount = 0
        var toolResultCount = 0
        var errorCount = 0
        for (e in events) {
            when (e.type) {
                EVENT_TOOL_CALL -> toolCallCount++
                EVENT_TOOL_RESULT -> {
                    toolResultCount++
                    if (e.data["isError"] == true) errorCount++
                }
            }
        }
        ToolCallStats(
            toolCallCount = toolCallCount,
            toolResultCount = toolResultCount,
            errorCount = errorCount,
            totalEvents = events.size
        )
    }

    /**
     * 工具调用统计信息。
     */
    data class ToolCallStats(
        val toolCallCount: Int,
        val toolResultCount: Int,
        val errorCount: Int,
        val totalEvents: Int
    )
}