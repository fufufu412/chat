package com.example.chat.ui.official.agent.storage

import android.content.Context
import android.util.Log
import com.example.chat.infra.cag.CagJson
import com.example.chat.infra.cag.SessionId
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.official.agent.model.AgentSession
import com.example.chat.ui.official.agent.model.AgentSettings
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.SessionMessages
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AgentStore"

/**
 * Agent 公众号持久化。
 *
 * 使用 PreferencesStorage 存 JSON 字符串：
 * - sessions: List<AgentSession>
 * - active_session: SessionId?
 * - settings: AgentSettings（permissionMode / recentDirs）
 *
 * 简化实现：每次启动一次性 load/save，不做增量同步。
 */
@Singleton
class AgentStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: PreferencesStorage,
) {
    // 内存缓存
    @Volatile
    private var sessions: MutableList<AgentSession> = mutableListOf()
    @Volatile
    private var activeSession: SessionId? = null
    @Volatile
    private var settings: AgentSettings = AgentSettings()
    @Volatile
    private var messages: Map<String, List<MessageBlock>> = emptyMap()
    @Volatile
    private var loaded: Boolean = false

    /** 加载（幂等） */
    fun load() {
        if (loaded) return
        loaded = true
        try {
            val json = preferences.agentSessionsJson
            if (!json.isNullOrBlank()) {
                sessions = CagJson.instance.decodeFromString(
                    ListSerializer(AgentSession.serializer()), json
                ).toMutableList()
            }
            val activeStr = preferences.agentActiveSessionId
            if (!activeStr.isNullOrBlank()) {
                activeSession = SessionId.from(activeStr)
            }
            settings = AgentSettings(
                permissionMode = preferences.agentPermissionMode,
                recentDirs = loadRecentDirs(),
            )
            messages = loadMessages()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load agent store: ${e.message}")
            sessions = mutableListOf()
            activeSession = null
            settings = AgentSettings()
            messages = emptyMap()
        }
    }

    /** 获取所有会话 */
    fun listSessions(): List<AgentSession> {
        load()
        return sessions.toList()
    }

    /** 获取当前活跃会话 */
    fun getActiveSession(): SessionId? {
        load()
        return activeSession
    }

    /** 创建/更新会话 */
    fun upsertSession(session: AgentSession) {
        load()
        val idx = sessions.indexOfFirst { it.id == session.id }
        if (idx >= 0) {
            sessions[idx] = session
        } else {
            sessions.add(session)
        }
        flush()
    }

    /** 设置活跃会话 */
    fun setActiveSession(id: SessionId?) {
        load()
        activeSession = id
        preferences.agentActiveSessionId = id?.value?.toString()
    }

    /** 将会话从存储中移除 */
    fun removeSession(id: SessionId) {
        load()
        sessions.removeAll { it.id == id }
        if (activeSession == id) {
            activeSession = sessions.firstOrNull()?.id
            preferences.agentActiveSessionId = activeSession?.value?.toString()
        }
        // 同步清理该会话的历史消息
        if (messages.isNotEmpty()) {
            messages = messages.filterKeys { it != id.toString() }
            try {
                preferences.agentMessagesJson = CagJson.instance.encodeToString(
                    SessionMessages.serializer(), SessionMessages(messages)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove messages on delete: ${e.message}")
            }
        }
        flush()
    }

    /** 更新会话的最后活跃时间 */
    fun touchSession(id: SessionId) {
        load()
        val idx = sessions.indexOfFirst { it.id == id }
        if (idx >= 0) {
            sessions[idx] = sessions[idx].copy(lastActiveAt = System.currentTimeMillis())
            flush()
        }
    }

    /** 获取 Agent 设置 */
    fun getSettings(): AgentSettings {
        load()
        return settings
    }

    /** 保存 Agent 设置 */
    fun saveSettings(value: AgentSettings) {
        load()
        settings = value
        preferences.agentPermissionMode = value.permissionMode
        preferences.agentRecentDirsJson = try {
            CagJson.instance.encodeToString(ListSerializer(String.serializer()), value.recentDirs)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to encode recent dirs: ${e.message}")
            null
        }
    }

    private fun loadRecentDirs(): List<String> = try {
        preferences.agentRecentDirsJson?.takeIf { it.isNotBlank() }?.let {
            CagJson.instance.decodeFromString(ListSerializer(String.serializer()), it)
        } ?: emptyList()
    } catch (e: Exception) {
        Log.w(TAG, "Failed to decode recent dirs: ${e.message}")
        emptyList()
    }

    /** 获取所有会话的历史消息（按 sessionId） */
    fun listMessages(): Map<SessionId, List<MessageBlock>> {
        load()
        return messages.mapKeys { (k, _) -> SessionId.from(k) }
    }

    /** 保存所有会话的历史消息（整体覆盖写盘） */
    fun saveMessages(value: Map<SessionId, List<MessageBlock>>) {
        load()
        messages = value.mapKeys { (k, _) -> k.toString() }
        try {
            val json = CagJson.instance.encodeToString(
                SessionMessages.serializer(), SessionMessages(messages)
            )
            preferences.agentMessagesJson = json
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save messages: ${e.message}")
        }
    }

    private fun loadMessages(): Map<String, List<MessageBlock>> = try {
        preferences.agentMessagesJson?.takeIf { it.isNotBlank() }?.let {
            CagJson.instance.decodeFromString(SessionMessages.serializer(), it).bySession
        } ?: emptyMap()
    } catch (e: Exception) {
        Log.w(TAG, "Failed to load messages: ${e.message}")
        emptyMap()
    }

    private fun flush() {
        try {
            val json = CagJson.instance.encodeToString(
                ListSerializer(AgentSession.serializer()), sessions
            )
            preferences.agentSessionsJson = json
        } catch (e: Exception) {
            Log.w(TAG, "Failed to flush agent store: ${e.message}")
        }
    }
}
