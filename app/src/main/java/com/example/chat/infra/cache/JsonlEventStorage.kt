package com.example.chat.infra.cache

import android.content.Context
import android.util.Log
import com.google.gson.Gson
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
     * 获取会话文件路径(调试用)。
     */
    fun sessionFilePath(sessionId: String): String = fileFor(sessionId).absolutePath
}