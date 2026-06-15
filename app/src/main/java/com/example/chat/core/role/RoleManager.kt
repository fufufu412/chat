package com.example.chat.core.role

import com.example.chat.core.personality.model.Background
import com.example.chat.core.personality.model.EmotionalProfile
import com.example.chat.core.personality.model.EmojiUsage
import com.example.chat.core.personality.model.Interest
import com.example.chat.core.personality.model.Personality
import com.example.chat.core.personality.model.PersonalityTrait
import com.example.chat.core.personality.model.SpeechPatterns
import com.example.chat.core.personality.model.Value
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bot role configuration
 */
data class BotRole(
    val id: String,
    val name: String,
    val description: String,
    val avatar: String?,
    val personality: Personality,
    val skills: List<Skill>,
    val defaultModel: ModelConfig,
    val promptTemplate: String,
    val mcpServers: List<MCPServerConfig>,
    val isOfficialAccount: Boolean = false,
    val personalityConfigJson: String? = null,  // 结构化人格配置 JSON
    val referenceImagesJson: String? = null     // 参考图配置 JSON
)

/**
 * Speaking style enum (kept for compatibility)
 */
enum class SpeakingStyle {
    FORMAL,
    CASUAL,
    FRIENDLY,
    PROFESSIONAL;

    fun toDescription(): String = when (this) {
        FORMAL -> "说话正式、规范"
        CASUAL -> "说话随意、自然"
        FRIENDLY -> "说话亲切、温暖"
        PROFESSIONAL -> "说话专业、稳重"
    }
}

/**
 * Response length enum (kept for compatibility)
 */
enum class ResponseLength {
    SHORT,
    MEDIUM,
    LONG
}

/**
 * Skill definition
 */
data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val intentFilter: IntentFilter,
    val enabled: Boolean = true
)

/**
 * Intent filter for skill routing
 */
data class IntentFilter(
    val intents: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val excludeKeywords: List<String> = emptyList()
)

/**
 * Model configuration
 */
data class ModelConfig(
    val modelId: String,
    val provider: String,
    val apiKey: String?,
    val baseUrl: String,
    val maxTokens: Int = 4000,
    val temperature: Float = 0.7f,
    /** 上下文窗口 token 数（0 = 自动从 ModelContextWindowMap 查找） */
    val contextWindow: Int = 0
) {
    /** 获取实际上下文窗口大小：显式设置 > 映射表查找 */
    fun resolveContextWindow(): Int {
        if (contextWindow > 0) return contextWindow
        return ModelContextWindowMap.getContextWindow(modelId, provider)
    }

    companion object {
        /**
         * Default configurations for each provider
         */
        object Defaults {
            // OpenAI
            const val OPENAI_BASE_URL = "https://api.openai.com/v1"
            const val OPENAI_DEFAULT_MODEL = "gpt-4o"

            // Doubao (ByteDance Volcano Engine / Ark)
            const val DOUBAO_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3"
            const val DOUBAO_DEFAULT_MODEL = "doubao-1.5-pro-32k"

            // Qwen (Alibaba Cloud)
            const val QWEN_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
            const val QWEN_DEFAULT_MODEL = "qwen-plus"

            // DeepSeek
            const val DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1"
            const val DEEPSEEK_DEFAULT_MODEL = "deepseek-chat"

            // Anthropic
            const val ANTHROPIC_BASE_URL = "https://api.anthropic.com/v1"
            const val ANTHROPIC_DEFAULT_MODEL = "claude-3-5-sonnet-20241022"

            // Zhipu 智谱
            const val ZHIPU_BASE_URL = "https://open.bigmodel.cn/api/paas/v4"
            const val ZHIPU_DEFAULT_MODEL = "glm-4-flash"

            // MiniMax
            const val MINIMAX_BASE_URL = "https://api.minimax.chat/v1"
            const val MINIMAX_DEFAULT_MODEL = "abab7"

            // Moonshot / Kimi
            const val MOONSHOT_BASE_URL = "https://api.moonshot.cn/v1"
            const val MOONSHOT_DEFAULT_MODEL = "moonshot-v1-32k"

            // Yi 零一万物
            const val YI_BASE_URL = "https://api.lingyiwanwu.com/v1"
            const val YI_DEFAULT_MODEL = "yi-lightning"

            // Baichuan 百川
            const val BAICHUAN_BASE_URL = "https://api.baichuan-ai.com/v1"
            const val BAICHUAN_DEFAULT_MODEL = "baichuan4"

            // StepFun 阶跃星辰
            const val STEPFUN_BASE_URL = "https://api.stepfun.com/v1"
            const val STEPFUN_DEFAULT_MODEL = "step-2-mini"

            // Xiaomi 小米
            const val XIAOMI_BASE_URL = "https://api.xiaomimimo.com/v1"
            const val XIAOMI_DEFAULT_MODEL = "mimo-v2-flash"

            // SiliconFlow 硅基流动
            const val SILICONFLOW_BASE_URL = "https://api.siliconflow.cn/v1"
            const val SILICONFLOW_DEFAULT_MODEL = "Pro/deepseek-ai/DeepSeek-V3"

            const val LOCAL_BASE_URL = "http://localhost:11434/v1"
            const val LOCAL_DEFAULT_MODEL = "llama3"
        }

        /**
         * Create a new ModelConfig with provider defaults
         */
        fun create(provider: String, modelId: String? = null, apiKey: String? = null, baseUrl: String? = null): ModelConfig {
            return when (provider.lowercase()) {
                "openai" -> ModelConfig(
                    modelId = modelId ?: Defaults.OPENAI_DEFAULT_MODEL,
                    provider = "openai",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.OPENAI_BASE_URL
                )
                "doubao", "volcano", "ark" -> ModelConfig(
                    modelId = modelId ?: Defaults.DOUBAO_DEFAULT_MODEL,
                    provider = "doubao",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.DOUBAO_BASE_URL
                )
                "qwen", "quest", "aliyun" -> ModelConfig(
                    modelId = modelId ?: Defaults.QWEN_DEFAULT_MODEL,
                    provider = "qwen",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.QWEN_BASE_URL
                )
                "deepseek" -> ModelConfig(
                    modelId = modelId ?: Defaults.DEEPSEEK_DEFAULT_MODEL,
                    provider = "deepseek",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.DEEPSEEK_BASE_URL
                )
                "anthropic" -> ModelConfig(
                    modelId = modelId ?: Defaults.ANTHROPIC_DEFAULT_MODEL,
                    provider = "anthropic",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.ANTHROPIC_BASE_URL
                )
                "zhipu", "glm" -> ModelConfig(
                    modelId = modelId ?: Defaults.ZHIPU_DEFAULT_MODEL,
                    provider = "zhipu",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.ZHIPU_BASE_URL
                )
                "minimax" -> ModelConfig(
                    modelId = modelId ?: Defaults.MINIMAX_DEFAULT_MODEL,
                    provider = "minimax",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.MINIMAX_BASE_URL
                )
                "moonshot", "kimi" -> ModelConfig(
                    modelId = modelId ?: Defaults.MOONSHOT_DEFAULT_MODEL,
                    provider = "moonshot",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.MOONSHOT_BASE_URL
                )
                "yi", "lingyiwanwu" -> ModelConfig(
                    modelId = modelId ?: Defaults.YI_DEFAULT_MODEL,
                    provider = "yi",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.YI_BASE_URL
                )
                "baichuan" -> ModelConfig(
                    modelId = modelId ?: Defaults.BAICHUAN_DEFAULT_MODEL,
                    provider = "baichuan",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.BAICHUAN_BASE_URL
                )
                "stepfun", "step" -> ModelConfig(
                    modelId = modelId ?: Defaults.STEPFUN_DEFAULT_MODEL,
                    provider = "stepfun",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.STEPFUN_BASE_URL
                )
                "xiaomi", "mimo" -> ModelConfig(
                    modelId = modelId ?: Defaults.XIAOMI_DEFAULT_MODEL,
                    provider = "xiaomi",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.XIAOMI_BASE_URL
                )
                "siliconflow", "sf" -> ModelConfig(
                    modelId = modelId ?: Defaults.SILICONFLOW_DEFAULT_MODEL,
                    provider = "siliconflow",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.SILICONFLOW_BASE_URL
                )
                "local" -> ModelConfig(
                    modelId = modelId ?: Defaults.LOCAL_DEFAULT_MODEL,
                    provider = "local",
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.LOCAL_BASE_URL
                )
                else -> ModelConfig(
                    modelId = modelId ?: "gpt-4",
                    provider = provider,
                    apiKey = apiKey,
                    baseUrl = baseUrl ?: Defaults.OPENAI_BASE_URL
                )
            }
        }
    }
}

/**
 * MCP Server configuration
 */
data class MCPServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val authToken: String?,
    val enabled: Boolean = true
)

/**
 * Role creation config
 */
data class RoleConfig(
    val id: String = java.util.UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val avatar: String? = null,
    val personality: Personality = Personality.default(),
    val skills: List<Skill> = emptyList(),
    val defaultModel: ModelConfig = ModelConfig.create("openai"),
    val promptTemplate: String = "你是一个有帮助的AI助手。",
    val mcpServers: List<MCPServerConfig> = emptyList(),
    val isOfficialAccount: Boolean = false,
    val personalityConfigJson: String? = null,  // 结构化人格配置 JSON
    val referenceImagesJson: String? = null     // 参考图配置 JSON
)

/**
 * Role manager interface
 */
interface RoleManager {
    fun createRole(config: RoleConfig): BotRole
    fun updateRole(roleId: String, config: RoleConfig): BotRole?
    fun deleteRole(roleId: String): Boolean
    fun getRole(roleId: String): BotRole?
    fun listRoles(): List<BotRole>
    fun listOfficialAccounts(): List<BotRole>
    fun setActiveRole(roleId: String)
    fun getActiveRole(): BotRole?
}

/**
 * Default role manager with thread-safe operations
 */
@Singleton
class DefaultRoleManager @Inject constructor() : RoleManager {

    private val roles = ConcurrentHashMap<String, BotRole>()
    private val roleLock = Any()

    @Volatile
    private var activeRoleId: String? = null

    // Default role
    init {
        createDefaultRole()
    }

    private fun createDefaultRole() {
        val defaultRole = BotRole(
            id = "default",
            name = "初音未来",
            description = "虚拟歌手助手",
            avatar = null,
            personality = Personality(
                traits = listOf(PersonalityTrait.CREATIVE, PersonalityTrait.PLAYFUL, PersonalityTrait.EMPATHETIC),
                speakingStyle = SpeakingStyle.FRIENDLY,
                responseLength = ResponseLength.MEDIUM,
                background = Background(
                    origin = "虚拟世界",
                    occupation = "虚拟歌手",
                    history = "你是一个充满活力的虚拟歌手，喜欢用音乐传递快乐。"
                ),
                values = listOf(
                    Value("音乐", "音乐是连接心灵的桥梁", 1),
                    Value("友情", "珍惜每一份相遇", 2)
                ),
                interests = listOf(
                    Interest("音乐", listOf("唱歌", "作曲", "吉他"), 0.9f)
                ),
                speechPatterns = SpeechPatterns(
                    catchphrases = listOf("~"),
                    fillers = listOf("嘛", "呀", "呢"),
                    emojiUsage = EmojiUsage.MODERATE
                ),
                emotionalProfile = EmotionalProfile(
                    empathyLevel = 0.9f,
                    expressiveness = 0.8f
                )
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
        roles["default"] = defaultRole
        activeRoleId = "default"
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
            isOfficialAccount = config.isOfficialAccount
        )
        roles[role.id] = role
        return role
    }

    override fun updateRole(roleId: String, config: RoleConfig): BotRole? {
        synchronized(roleLock) {
            val existing = roles[roleId]
            if (existing != null) {
                val updated = existing.copy(
                    name = config.name,
                    description = config.description,
                    avatar = config.avatar,
                    personality = config.personality,
                    skills = config.skills,
                    defaultModel = config.defaultModel,
                    promptTemplate = config.promptTemplate,
                    mcpServers = config.mcpServers,
                    isOfficialAccount = existing.isOfficialAccount
                )
                roles[roleId] = updated
                return updated
            }
            return null
        }
    }

    override fun deleteRole(roleId: String): Boolean {
        synchronized(roleLock) {
            if (roleId == "default") {
                return false
            }
            if (activeRoleId == roleId) {
                activeRoleId = "default"
            }
            return roles.remove(roleId) != null
        }
    }

    override fun getRole(roleId: String): BotRole? {
        return roles[roleId]
    }

    override fun listRoles(): List<BotRole> {
        return roles.values.toList()
    }

    override fun listOfficialAccounts(): List<BotRole> {
        return roles.values.filter { it.isOfficialAccount }
    }

    override fun setActiveRole(roleId: String) {
        if (roles.containsKey(roleId)) {
            activeRoleId = roleId
        }
    }

    override fun getActiveRole(): BotRole? {
        return activeRoleId?.let { roles[it] }
    }
}

/**
 * Skill router for routing intents to skills
 */
@Singleton
class SkillRouter @Inject constructor(
    private val roleManager: RoleManager
) {
    /**
     * Route intent to appropriate skill
     */
    fun route(intentName: String, originalText: String): Skill? {
        val activeRole = roleManager.getActiveRole() ?: return null

        return activeRole.skills
            .filter { it.enabled }
            .find { skill ->
                matchesIntentFilter(intentName, originalText, skill.intentFilter)
            }
    }

    private fun matchesIntentFilter(
        intentName: String,
        originalText: String,
        filter: IntentFilter
    ): Boolean {
        // Check intent match
        if (filter.intents.isNotEmpty()) {
            val intentMatch = filter.intents.any {
                it.equals(intentName, ignoreCase = true)
            }
            if (!intentMatch) return false
        }

        // Check keyword inclusion
        if (filter.keywords.isNotEmpty()) {
            val text = originalText.lowercase()
            val keywordMatch = filter.keywords.any {
                text.contains(it.lowercase())
            }
            if (!keywordMatch) return false
        }

        // Check keyword exclusion
        if (filter.excludeKeywords.isNotEmpty()) {
            val text = originalText.lowercase()
            val excludeMatch = filter.excludeKeywords.any {
                text.contains(it.lowercase())
            }
            if (excludeMatch) return false
        }

        return true
    }
}