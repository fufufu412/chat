package com.example.chat.core.session

import com.example.chat.core.role.BotRole
import com.example.chat.ui.chat.ChatUiMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 会话管理器接口
 * 职责：会话创建、切换、初始化、消息观察
 */
interface SessionManager {
    // 状态流
    val currentSessionId: StateFlow<String>
    val currentRole: StateFlow<BotRole?>

    // 会话操作
    suspend fun initializeSessionForRole(roleId: String): Result<String>
    suspend fun switchRole(roleId: String): Result<String>
    fun getCurrentRole(): BotRole?
    fun refreshRole()
    suspend fun clearSession(sessionId: String)

    // 消息观察
    fun observeMessages(sessionId: String): Flow<List<ChatUiMessage>>

    // 角色列表
    fun listRoles(): List<BotRole>
    fun listOfficialAccounts(): List<BotRole>

    // 草稿功能
    suspend fun saveDraft(sessionId: String, draftText: String)
    suspend fun getDraft(sessionId: String): String?
    suspend fun getDraftByRole(roleId: String): String?
}