package com.example.chat.core.role

import com.example.chat.core.personality.model.Personality
import com.example.chat.core.personality.model.PersonalityTrait
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.RoleEntity
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistent role manager that stores roles in Room database
 */
@Singleton
class PersistentRoleManager @Inject constructor(
    private val database: ChatDatabase,
    private val gson: Gson,
    private val secureStorage: SecureStorage
) : RoleManager {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val roles = ConcurrentHashMap<String, BotRole>()
    private val rolesLock = ReentrantReadWriteLock()

    @Volatile
    private var activeRoleId: String? = null

    private val roleDao = database.roleDao()

    init {
        // Load roles from database on init
        scope.launch {
            loadRolesFromDatabase()
            // Create default role if none exist
            if (roles.isEmpty()) {
                createDefaultRole()
            }
        }
    }

    private suspend fun loadRolesFromDatabase() {
        val entities = roleDao.getAllRoles()
        entities.collect { roleEntities ->
            rolesLock.writeLock().lock()
            try {
                roles.clear()
                roleEntities.forEach { entity ->
                    roles[entity.id] = entity.toBotRole()
                }
                // Set active role from secure storage or use first available
                if (activeRoleId == null) {
                    activeRoleId = secureStorage.currentRoleId?.takeIf { roles.containsKey(it) }
                        ?: roles.values.firstOrNull()?.id
                }
            } finally {
                rolesLock.writeLock().unlock()
            }
        }
    }

    private fun createDefaultRole() {
        val defaultRole = BotRole(
            id = "default",
            name = "初音未来",
            description = "虚拟歌手助手",
            avatar = null,
            personality = Personality(
                traits = listOf(PersonalityTrait.CREATIVE, PersonalityTrait.HUMOROUS, PersonalityTrait.EMPATHETIC),
                speakingStyle = SpeakingStyle.FRIENDLY,
                responseLength = ResponseLength.MEDIUM
            ),
            skills = emptyList(),
            defaultModel = ModelConfig.create("doubao"),
            promptTemplate = """你是一个可爱、活泼的虚拟歌手助手，名叫初音未来。你有着标志性的蓝绿色双马尾发型，性格开朗友善，喜欢用充满活力的方式与用户交流。

性格特点：
- 活泼开朗，充满朝气
- 善于倾听，理解用户情感
- 回答问题时友好且有帮助
- 可以用稍微俏皮的语气说话

当你与用户交流时，可以适当展现你的个性特点，让对话更加有趣和愉快。""",
            mcpServers = emptyList()
        )
        roles[defaultRole.id] = defaultRole
        activeRoleId = defaultRole.id

        scope.launch {
            roleDao.insertRole(defaultRole.toEntity(isDefault = true))
        }
    }

    private fun RoleEntity.toBotRole(): BotRole {
        val personality = try {
            gson.fromJson(personalityJson, Personality::class.java)
        } catch (e: Exception) {
            Personality.default()
        }

        val modelConfig = try {
            gson.fromJson(modelConfigJson, ModelConfig::class.java)
        } catch (e: Exception) {
            ModelConfig.create("doubao")
        }

        return BotRole(
            id = id,
            name = name,
            description = description,
            avatar = avatar,
            personality = personality,
            skills = emptyList(), // Skills not persisted yet
            defaultModel = modelConfig,
            promptTemplate = promptTemplate,
            mcpServers = emptyList(), // MCP servers not persisted yet
            isOfficialAccount = isOfficialAccount,
            personalityConfigJson = personalityConfigJson,
            referenceImagesJson = referenceImagesJson
        )
    }

    private fun BotRole.toEntity(isDefault: Boolean = false): RoleEntity {
        return RoleEntity(
            id = id,
            name = name,
            description = description,
            avatar = avatar,
            personalityJson = gson.toJson(personality),
            promptTemplate = promptTemplate,
            modelConfigJson = gson.toJson(defaultModel),
            personalityConfigJson = personalityConfigJson,
            referenceImagesJson = referenceImagesJson,
            isDefault = isDefault,
            isOfficialAccount = isOfficialAccount
        )
    }

    override fun createRole(config: RoleConfig): BotRole {
        val role = BotRole(
            id = config.id,
            name = config.name,
            description = config.description,
            avatar = config.avatar,
            personality = config.personality,
            skills = config.skills,
            defaultModel = config.defaultModel,
            promptTemplate = config.promptTemplate,
            mcpServers = config.mcpServers,
            isOfficialAccount = config.isOfficialAccount,
            personalityConfigJson = config.personalityConfigJson,
            referenceImagesJson = config.referenceImagesJson
        )

        roles[role.id] = role

        // Persist to database
        scope.launch {
            roleDao.insertRole(role.toEntity())
        }

        return role
    }

    override fun updateRole(roleId: String, config: RoleConfig): BotRole? {
        val existing = roles[roleId] ?: return null

        val updated = existing.copy(
            name = config.name,
            description = config.description,
            avatar = config.avatar,
            personality = config.personality,
            skills = config.skills,
            defaultModel = config.defaultModel,
            promptTemplate = config.promptTemplate,
            mcpServers = config.mcpServers,
            isOfficialAccount = config.isOfficialAccount,
            personalityConfigJson = config.personalityConfigJson,
            referenceImagesJson = config.referenceImagesJson
        )

        roles[roleId] = updated

        // Persist to database
        scope.launch {
            roleDao.updateRole(updated.toEntity(existing.id == "default"))
        }

        return updated
    }

    override fun deleteRole(roleId: String): Boolean {
        if (roleId == "default") {
            return false
        }

        val removed = roles.remove(roleId) ?: return false

        if (activeRoleId == roleId) {
            activeRoleId = "default"
        }

        // Delete from database
        scope.launch {
            roleDao.deleteRoleById(roleId)
        }

        return true
    }

    override fun getRole(roleId: String): BotRole? {
        rolesLock.readLock().lock()
        try {
            return roles[roleId]
        } finally {
            rolesLock.readLock().unlock()
        }
    }

    override fun listRoles(): List<BotRole> {
        rolesLock.readLock().lock()
        try {
            return roles.values.toList()
        } finally {
            rolesLock.readLock().unlock()
        }
    }

    override fun listOfficialAccounts(): List<BotRole> {
        rolesLock.readLock().lock()
        try {
            return roles.values.filter { it.isOfficialAccount }
        } finally {
            rolesLock.readLock().unlock()
        }
    }

    override fun setActiveRole(roleId: String) {
        if (roles.containsKey(roleId)) {
            activeRoleId = roleId
            secureStorage.currentRoleId = roleId
        }
    }

    override fun getActiveRole(): BotRole? {
        rolesLock.readLock().lock()
        try {
            return activeRoleId?.let { roles[it] }
        } finally {
            rolesLock.readLock().unlock()
        }
    }
}
