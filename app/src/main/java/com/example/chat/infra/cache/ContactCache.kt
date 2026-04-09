package com.example.chat.infra.cache

import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.SessionDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Data class for contact list items
 */
data class ContactItem(
    val role: BotRole,
    val latestMessage: String?,
    val latestMessageTime: Long? = null
)

/**
 * Contact cache for preloading contact list during splash screen
 */
@Singleton
class ContactCache @Inject constructor(
    private val roleManager: RoleManager,
    private val sessionDao: SessionDao,
    private val messageDao: MessageDao
) {
    private var cachedContacts: List<ContactItem>? = null
    private var cacheTime: Long = 0
    private val cacheValidDuration = 60_000L // 缓存有效期 60 秒

    /**
     * Preload contacts in background thread
     */
    suspend fun preloadContacts() {
        withContext(Dispatchers.IO) {
            val roles = roleManager.listRoles()
            val contactItems = roles.map { role ->
                val latestMessage = try {
                    val session = sessionDao.getSessionByRole(role.id)
                    if (session != null) {
                        val messages = messageDao.getRecentMessages(session.id, 50)
                        messages.lastOrNull()?.content
                    } else null
                } catch (e: Exception) {
                    null
                }
                ContactItem(role, latestMessage)
            }
            cachedContacts = contactItems
            cacheTime = System.currentTimeMillis()
        }
    }

    /**
     * Check if cache is valid
     */
    fun isCacheValid(): Boolean =
        cachedContacts != null && (System.currentTimeMillis() - cacheTime) < cacheValidDuration

    /**
     * Get cached contacts
     */
    fun getContacts(): List<ContactItem>? = cachedContacts

    /**
     * Invalidate cache to force reload
     */
    fun invalidate() {
        cachedContacts = null
        cacheTime = 0
    }
}