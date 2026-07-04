package com.example.chat.ui.chat.mcpapp.state

import android.content.Context
import android.content.SharedPreferences

/**
 * MCP App 卡片持久化层
 *
 * 职责：管理卡片"关闭状态"的持久化（用户主动关闭某条 MCP App 卡片后，
 * 下次进入会话/重启 App 仍保持关闭状态）。
 *
 * 设计要点：
 * - 单例（companion object），全应用共享一份状态
 * - 首次访问时从 SharedPreferences 懒加载历史
 * - 写入时用 HashSet 复制避免 SharedPreferences 内部引用导致的变更失效
 * - 切换会话时调用 [clearAll] 清空内存+磁盘
 */
class McpAppCardPrefs private constructor(appContext: Context) {

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val closedMessageIds: MutableSet<String> = mutableSetOf<String>().apply {
        // 首次构造时从磁盘恢复
        prefs.getStringSet(KEY_CLOSED_IDS, null)?.let { addAll(it) }
    }

    private val lock = Any()

    /**
     * 检查消息是否已被用户主动关闭
     */
    fun isClosed(messageId: String): Boolean = synchronized(lock) {
        closedMessageIds.contains(messageId)
    }

    /**
     * 设置消息关闭状态
     */
    fun setClosed(messageId: String, closed: Boolean) = synchronized(lock) {
        if (closed) {
            closedMessageIds.add(messageId)
        } else {
            closedMessageIds.remove(messageId)
        }
        // 写入新副本，避免 SharedPreferences 内部持有原 set 引用导致后续变更不生效
        prefs.edit().putStringSet(KEY_CLOSED_IDS, HashSet(closedMessageIds)).apply()
    }

    /**
     * 清除所有关闭状态（会话切换时调用，防止状态过期）
     */
    fun clearAll() {
        synchronized(lock) {
            closedMessageIds.clear()
            prefs.edit().remove(KEY_CLOSED_IDS).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "mcp_app_closed_state"
        private const val KEY_CLOSED_IDS = "closed_message_ids"

        @Volatile
        private var instance: McpAppCardPrefs? = null

        /**
         * 获取全局单例（首次调用时必须传入 application context 避免内存泄漏）
         */
        fun getInstance(appContext: Context): McpAppCardPrefs {
            return instance ?: synchronized(this) {
                instance ?: McpAppCardPrefs(appContext.applicationContext).also { instance = it }
            }
        }
    }
}
