package com.example.chat.infra.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.*
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.content.edit

/**
 * Secure storage for sensitive data like API keys
 */
@Singleton
class SecureStorage @Inject constructor(
    private val context: Context
) {
    private val encryptedPrefs: SharedPreferences by lazy {
        EncryptedSharedPreferences.create(
            context,
            "secure_prefs",
            MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun storeApiKey(key: String) {
        encryptedPrefs.edit().putString(KEY_API_KEY, key).apply()
    }

    fun getApiKey(): String? = encryptedPrefs.getString(KEY_API_KEY, null)

    /**
     * 获取 API Key 的 SecureBytes 版本
     * 使用后应立即调用 clear() 或使用 use {} 扩展函数
     */
    fun getApiKeySecure(): SecureBytes? {
        val key = encryptedPrefs.getString(KEY_API_KEY, null)
        return key?.let { SecureBytes.from(it) }
    }

    // Per-provider API Keys
    fun storeModelApiKey(provider: String, key: String) {
        encryptedPrefs.edit().putString("${KEY_MODEL_PREFIX}$provider", key).apply()
    }

    fun getModelApiKey(provider: String): String? =
        encryptedPrefs.getString("${KEY_MODEL_PREFIX}$provider", null)

    /**
     * 获取指定 provider 的 API Key 的 SecureBytes 版本
     * 使用后应立即调用 clear() 或使用 use {} 扩展函数
     */
    fun getModelApiKeySecure(provider: String): SecureBytes? {
        val key = encryptedPrefs.getString("${KEY_MODEL_PREFIX}${provider}_api_key", null)
        return key?.let { SecureBytes.from(it) }
    }

    // Current role ID (stored in encrypted prefs for security)
    var currentRoleId: String?
        get() = encryptedPrefs.getString(KEY_CURRENT_ROLE, null)
        set(value) = encryptedPrefs.edit().putString(KEY_CURRENT_ROLE, value ?: "default").apply()

    // Store model config for a provider
    fun storeModelConfig(provider: String, apiKey: String?, baseUrl: String, modelId: String) {
        encryptedPrefs.edit()
            .putString("${KEY_MODEL_PREFIX}${provider}_api_key", apiKey)
            .putString("${KEY_MODEL_PREFIX}${provider}_base_url", baseUrl)
            .putString("${KEY_MODEL_PREFIX}${provider}_model_id", modelId)
            .apply()
    }

    fun getModelConfig(provider: String): ModelConfigStorage? {
        val apiKey = encryptedPrefs.getString("${KEY_MODEL_PREFIX}${provider}_api_key", null)
        val baseUrl = encryptedPrefs.getString("${KEY_MODEL_PREFIX}${provider}_base_url", null)
        val modelId = encryptedPrefs.getString("${KEY_MODEL_PREFIX}${provider}_model_id", null)
        return if (baseUrl != null && modelId != null) {
            ModelConfigStorage(apiKey, baseUrl, modelId)
        } else null
    }

    data class ModelConfigStorage(val apiKey: String?, val baseUrl: String, val modelId: String)

    // Emotion Recognition Model Config
    fun storeEmotionModelConfig(provider: String, apiKey: String?, baseUrl: String, modelId: String) {
        encryptedPrefs.edit()
            .putString("${KEY_EMOTION_PREFIX}provider", provider)
            .putString("${KEY_EMOTION_PREFIX}api_key", apiKey)
            .putString("${KEY_EMOTION_PREFIX}base_url", baseUrl)
            .putString("${KEY_EMOTION_PREFIX}model_id", modelId)
            .apply()
    }

    fun getEmotionModelConfig(): EmotionModelConfigStorage? {
        val provider = encryptedPrefs.getString("${KEY_EMOTION_PREFIX}provider", null) ?: return null
        val apiKey = encryptedPrefs.getString("${KEY_EMOTION_PREFIX}api_key", null)
        val baseUrl = encryptedPrefs.getString("${KEY_EMOTION_PREFIX}base_url", null)
        val modelId = encryptedPrefs.getString("${KEY_EMOTION_PREFIX}model_id", null)
        return if (baseUrl != null && modelId != null) {
            EmotionModelConfigStorage(provider, apiKey, baseUrl, modelId)
        } else null
    }

    data class EmotionModelConfigStorage(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )

    // Itinerary Parsing Model Config
    fun storeItineraryModelConfig(provider: String, apiKey: String?, baseUrl: String, modelId: String) {
        encryptedPrefs.edit()
            .putString("${KEY_ITINERARY_PREFIX}provider", provider)
            .putString("${KEY_ITINERARY_PREFIX}api_key", apiKey)
            .putString("${KEY_ITINERARY_PREFIX}base_url", baseUrl)
            .putString("${KEY_ITINERARY_PREFIX}model_id", modelId)
            .apply()
    }

    fun getItineraryModelConfig(): ItineraryModelConfigStorage? {
        val provider = encryptedPrefs.getString("${KEY_ITINERARY_PREFIX}provider", null) ?: return null
        val apiKey = encryptedPrefs.getString("${KEY_ITINERARY_PREFIX}api_key", null)
        val baseUrl = encryptedPrefs.getString("${KEY_ITINERARY_PREFIX}base_url", null)
        val modelId = encryptedPrefs.getString("${KEY_ITINERARY_PREFIX}model_id", null)
        return if (baseUrl != null && modelId != null) {
            ItineraryModelConfigStorage(provider, apiKey, baseUrl, modelId)
        } else null
    }

    data class ItineraryModelConfigStorage(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )

    // Image Generation Model Config
    fun storeImageGenModelConfig(provider: String, apiKey: String?, baseUrl: String, modelId: String) {
        encryptedPrefs.edit()
            .putString("${KEY_IMAGE_GEN_PREFIX}provider", provider)
            .putString("${KEY_IMAGE_GEN_PREFIX}api_key", apiKey)
            .putString("${KEY_IMAGE_GEN_PREFIX}base_url", baseUrl)
            .putString("${KEY_IMAGE_GEN_PREFIX}model_id", modelId)
            .apply()
    }

    fun getImageGenModelConfig(): ImageGenModelConfigStorage? {
        val provider = encryptedPrefs.getString("${KEY_IMAGE_GEN_PREFIX}provider", null) ?: return null
        val apiKey = encryptedPrefs.getString("${KEY_IMAGE_GEN_PREFIX}api_key", null)
        val baseUrl = encryptedPrefs.getString("${KEY_IMAGE_GEN_PREFIX}base_url", null)
        val modelId = encryptedPrefs.getString("${KEY_IMAGE_GEN_PREFIX}model_id", null)
        return if (baseUrl != null && modelId != null) {
            ImageGenModelConfigStorage(provider, apiKey, baseUrl, modelId)
        } else null
    }

    // Image Generation Reference Resources (stored as JSON list of resource names)
    fun storeImageGenReferenceResources(resourceNames: List<String>) {
        val json = Gson().toJson(resourceNames)
        encryptedPrefs.edit().putString(KEY_IMAGE_GEN_REFERENCE_RESOURCES, json).apply()
    }

    fun getImageGenReferenceResources(): List<String> {
        val json = encryptedPrefs.getString(KEY_IMAGE_GEN_REFERENCE_RESOURCES, null)
        return if (json.isNullOrBlank()) {
            // Default reference images: body (身材照), cloth (衣服), face (面部特写)
            listOf("body.jpeg", "cloth.jpg", "face.jpg")
        } else {
            try {
                Gson().fromJson(json, Array<String>::class.java).toList()
            } catch (e: Exception) {
                listOf("body.jpeg", "cloth.jpg", "face.jpg")
            }
        }
    }

    data class ImageGenModelConfigStorage(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )

    // Vision Model Config
    fun storeVisionModelConfig(provider: String, apiKey: String?, baseUrl: String, modelId: String) {
        encryptedPrefs.edit()
            .putString("${KEY_VISION_PREFIX}provider", provider)
            .putString("${KEY_VISION_PREFIX}api_key", apiKey)
            .putString("${KEY_VISION_PREFIX}base_url", baseUrl)
            .putString("${KEY_VISION_PREFIX}model_id", modelId)
            .apply()
    }

    fun getVisionModelConfig(): VisionModelConfigStorage? {
        val provider = encryptedPrefs.getString("${KEY_VISION_PREFIX}provider", null) ?: return null
        val apiKey = encryptedPrefs.getString("${KEY_VISION_PREFIX}api_key", null)
        val baseUrl = encryptedPrefs.getString("${KEY_VISION_PREFIX}base_url", null)
        val modelId = encryptedPrefs.getString("${KEY_VISION_PREFIX}model_id", null)
        return if (baseUrl != null && modelId != null) {
            VisionModelConfigStorage(provider, apiKey, baseUrl, modelId)
        } else null
    }

    data class VisionModelConfigStorage(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )

    fun storeAuthToken(token: String) {
        encryptedPrefs.edit().putString(KEY_AUTH_TOKEN, token).apply()
    }

    fun getAuthToken(): String? = encryptedPrefs.getString(KEY_AUTH_TOKEN, null)

    // IFlyTek ASR Configuration
    fun storeIFlyTekConfig(appId: String, apiKey: String, apiSecret: String) {
        encryptedPrefs.edit()
            .putString(KEY_IFLYTEK_APP_ID, appId)
            .putString(KEY_IFLYTEK_API_KEY, apiKey)
            .putString(KEY_IFLYTEK_API_SECRET, apiSecret)
            .apply()
    }

    fun getIFlyTekConfig(): IFlyTekConfig? {
        val appId = encryptedPrefs.getString(KEY_IFLYTEK_APP_ID, null) ?: return null
        val apiKey = encryptedPrefs.getString(KEY_IFLYTEK_API_KEY, null) ?: return null
        val apiSecret = encryptedPrefs.getString(KEY_IFLYTEK_API_SECRET, null) ?: return null
        return IFlyTekConfig(appId, apiKey, apiSecret)
    }

    data class IFlyTekConfig(
        val appId: String,
        val apiKey: String,
        val apiSecret: String
    )

    // Doubao ASR Configuration
    fun storeDoubaoConfig(appId: String, token: String) {
        encryptedPrefs.edit()
            .putString(KEY_DOUBAO_APP_ID, appId)
            .putString(KEY_DOUBAO_TOKEN, token)
            .apply()
    }

    fun getDoubaoConfig(): DoubaoConfig? {
        val appId = encryptedPrefs.getString(KEY_DOUBAO_APP_ID, null) ?: return null
        val token = encryptedPrefs.getString(KEY_DOUBAO_TOKEN, null) ?: return null
        return DoubaoConfig(appId, token)
    }

    data class DoubaoConfig(
        val appId: String,
        val token: String
    )

    // Doubao TTS Configuration
    fun storeDoubaoTTSConfig(appId: String, token: String, voice: String) {
        encryptedPrefs.edit()
            .putString(KEY_DOUBAO_TTS_APP_ID, appId)
            .putString(KEY_DOUBAO_TTS_TOKEN, token)
            .putString(KEY_DOUBAO_TTS_VOICE, voice)
            .apply()
    }

    fun getDoubaoTTSConfig(): DoubaoTTSConfig? {
        val appId = encryptedPrefs.getString(KEY_DOUBAO_TTS_APP_ID, null) ?: return null
        val token = encryptedPrefs.getString(KEY_DOUBAO_TTS_TOKEN, null) ?: return null
        val voice = encryptedPrefs.getString(KEY_DOUBAO_TTS_VOICE, null) ?: DEFAULT_TTS_VOICE
        return DoubaoTTSConfig(appId, token, voice)
    }

    data class DoubaoTTSConfig(
        val appId: String,
        val token: String,
        val voice: String
    )

    // ARK API Key for Embedding Service
    var arkApiKey: String?
        get() = encryptedPrefs.getString(KEY_ARK_API_KEY, null)
        set(value) = encryptedPrefs.edit().putString(KEY_ARK_API_KEY, value).apply()

    companion object {
        // 实时语音有效音色列表 (O版本):
        // zh_female_vv_jupiter_bigtts - vv音色，活泼灵动的女声
        // zh_female_xiaohe_jupiter_bigtts - xiaohe音色，甜美活泼的女声，台湾口音
        // zh_male_yunzhou_jupiter_bigtts - yunzhou音色，清爽沉稳的男声
        // zh_male_xiaotian_jupiter_bigtts - xiaotian音色，清爽磁性的男声
        const val DEFAULT_TTS_VOICE = "zh_female_vv_jupiter_bigtts"
        const val VOICE_VV = "zh_female_vv_jupiter_bigtts"
        const val VOICE_XIAOHE = "zh_female_xiaohe_jupiter_bigtts"
        const val VOICE_YUNZHOU = "zh_male_yunzhou_jupiter_bigtts"
        const val VOICE_XIAOTIAN = "zh_male_xiaotian_jupiter_bigtts"

        // TTS 音色列表 (Moon版本 - 情感支持有限):
        // zh_female_linjianvhai_moon_bigtts - 邻家女孩，通用场景
        // zh_female_gaolengyujie_moon_bigtts - 高冷御姐，角色扮演（仅支持 neutral, coldness）
        // zh_female_meilinvyou_moon_bigtts - 魅力女友，角色扮演
        const val TTS_VOICE_LINJIANNVHAI = "zh_female_linjianvhai_moon_bigtts"
        const val TTS_VOICE_GAOLENGYUJIE = "zh_female_gaolengyujie_moon_bigtts"
        const val TTS_VOICE_MEILINYYOU = "zh_female_meilinvyou_moon_bigtts"

        // TTS 音色列表 (emo_v2 多情感版本 - 支持完整情感):
        // zh_female_gaolengyujie_emo_v2_mars_bigtts - 高冷御姐（多情感），支持 happy, sad, angry, surprised, fear, hate, excited, coldness, neutral
        // zh_female_roumeinvyou_emo_v2_mars_bigtts - 柔美女友（多情感），支持 happy, sad, angry, surprised, fear, hate, excited, coldness, neutral
        const val TTS_VOICE_GAOLENGYUJIE_EMO = "zh_female_gaolengyujie_emo_v2_mars_bigtts"
        const val TTS_VOICE_ROUMEINVYOU_EMO = "zh_female_roumeinvyou_emo_v2_mars_bigtts"

        private const val KEY_API_KEY = "api_key"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_MODEL_PREFIX = "model_api_key_"
        private const val KEY_EMOTION_PREFIX = "emotion_model_"
        private const val KEY_ITINERARY_PREFIX = "itinerary_model_"
        private const val KEY_IMAGE_GEN_PREFIX = "image_gen_model_"
        private const val KEY_VISION_PREFIX = "vision_model_"
        private const val KEY_IMAGE_GEN_REFERENCE_RESOURCES = "image_gen_reference_resources"
        private const val KEY_MCP_SERVERS = "mcp_servers"
        private const val KEY_IFLYTEK_APP_ID = "iflytek_app_id"
        private const val KEY_IFLYTEK_API_KEY = "iflytek_api_key"
        private const val KEY_IFLYTEK_API_SECRET = "iflytek_api_secret"
        private const val KEY_DOUBAO_APP_ID = "doubao_app_id"
        private const val KEY_DOUBAO_TOKEN = "doubao_token"
        private const val KEY_DOUBAO_TTS_APP_ID = "doubao_tts_app_id"
        private const val KEY_DOUBAO_TTS_TOKEN = "doubao_tts_token"
        private const val KEY_DOUBAO_TTS_VOICE = "doubao_tts_voice"
        private const val KEY_ARK_API_KEY = "ark_api_key"
        private const val KEY_CURRENT_ROLE = "current_role"
        private const val KEY_MOMENTS_BACKGROUND_IMAGE = "moments_background_image"

        // SSH 私钥（加密存储，取代明文 filesDir/.ssh/id_ed25519）
        private const val KEY_SSH_PRIVATE_KEY = "ssh_private_key"

        // 语音唤醒
        private const val KEY_WAKE_WORD_CONFIGS = "wake_word_configs"
        private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"

        // 环境配置界面访问密码
        private const val KEY_ENV_CONFIG_PASSWORD = "env_config_password"

        // 豆包实时语音大模型
        private const val KEY_REALTIME_VOICE_APP_ID = "realtime_voice_app_id"
        private const val KEY_REALTIME_VOICE_TOKEN = "realtime_voice_token"
        private const val KEY_REGISTERED_SPEAKERS = "registered_speakers"
        private const val KEY_SPEAKER_VERIFICATION_ENABLED = "speaker_verification_enabled"
        private const val KEY_SPEAKER_VERIFICATION_USER_ID = "speaker_verification_user_id"

        // 角色级别的实时语音音色配置
        private const val KEY_ROLE_REALTIME_VOICE_PREFIX = "role_realtime_voice_"
    }

    // ==================== SSH 私钥（加密存储） ====================

    /**
     * 加密存储 SSH 私钥内容。
     * 取代旧方案（明文写入 filesDir/.ssh/id_ed25519），使用 EncryptedSharedPreferences 保护。
     */
    fun storeSshPrivateKey(keyContent: String) {
        encryptedPrefs.edit().putString(KEY_SSH_PRIVATE_KEY, keyContent).apply()
    }

    /**
     * 读取加密存储的 SSH 私钥。
     * @return 私钥明文内容，未配置时返回 null
     */
    fun getSshPrivateKey(): String? =
        encryptedPrefs.getString(KEY_SSH_PRIVATE_KEY, null)

    /** 删除已存储的 SSH 私钥 */
    fun removeSshPrivateKey() {
        encryptedPrefs.edit().remove(KEY_SSH_PRIVATE_KEY).apply()
    }

    fun clearAll() {
        encryptedPrefs.edit().clear().apply()
    }

    // MCP Server Configurations
    fun saveMCPServers(servers: List<com.example.chat.core.protocol.MCPServerConfig>) {
        val json = Gson().toJson(servers)
        encryptedPrefs.edit().putString(KEY_MCP_SERVERS, json).apply()
    }

    fun getMCPServers(): List<com.example.chat.core.protocol.MCPServerConfig> {
        val json = encryptedPrefs.getString(KEY_MCP_SERVERS, null) ?: return emptyList()
        return try {
            Gson().fromJson(json, Array<com.example.chat.core.protocol.MCPServerConfig>::class.java).toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 清除指定服务器的工具缓存
     */
    fun clearMCPTools(serverId: String) {
        val servers = getMCPServers().map { server ->
            if (server.id == serverId) server.copy(tools = emptyList()) else server
        }
        saveMCPServers(servers)
    }

    /**
     * 更新服务器连接状态
     */
    fun updateMCPServerStatus(serverId: String, success: Boolean, time: Long) {
        val servers = getMCPServers().map { server ->
            if (server.id == serverId) {
                server.copy(
                    lastConnectSuccess = success,
                    lastConnectTime = time
                )
            } else {
                server
            }
        }
        saveMCPServers(servers)
    }

    var momentsBackgroundImage: String?
        get() = encryptedPrefs.getString(KEY_MOMENTS_BACKGROUND_IMAGE, null)
        set(value) = encryptedPrefs.edit().putString(KEY_MOMENTS_BACKGROUND_IMAGE, value).apply()

    // ==================== 语音唤醒配置 ====================

    // 唤醒词配置列表 (JSON 格式)
    fun storeWakeWordConfigs(configs: List<com.example.chat.core.wakeword.WakeWordConfig>) {
        val json = Gson().toJson(configs)
        encryptedPrefs.edit().putString(KEY_WAKE_WORD_CONFIGS, json).apply()
    }

    fun getWakeWordConfigs(): List<com.example.chat.core.wakeword.WakeWordConfig> {
        val json = encryptedPrefs.getString(KEY_WAKE_WORD_CONFIGS, null) ?: return emptyList()
        return try {
            Gson().fromJson(json, Array<com.example.chat.core.wakeword.WakeWordConfig>::class.java).toList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 全局唤醒功能开关
    var wakeWordEnabled: Boolean
        get() = encryptedPrefs.getBoolean(KEY_WAKE_WORD_ENABLED, false)
        set(value) = encryptedPrefs.edit().putBoolean(KEY_WAKE_WORD_ENABLED, value).apply()

    // ==================== 说话人识别配置 ====================

    // 已注册说话人 JSON
    private val KEY_REGISTERED_SPEAKERS = "registered_speakers"

    fun saveRegisteredSpeakersJson(json: String) {
        encryptedPrefs.edit().putString(KEY_REGISTERED_SPEAKERS, json).apply()
    }

    fun getRegisteredSpeakersJson(): String? =
        encryptedPrefs.getString(KEY_REGISTERED_SPEAKERS, null)

    // ==================== 环境配置界面访问密码 ====================

    fun storeEnvConfigPassword(password: String) {
        encryptedPrefs.edit().putString(KEY_ENV_CONFIG_PASSWORD, password).apply()
    }

    fun getEnvConfigPassword(): String? =
        encryptedPrefs.getString(KEY_ENV_CONFIG_PASSWORD, null)

    // 说话人验证开关
    var speakerVerificationEnabled: Boolean
        get() = encryptedPrefs.getBoolean(KEY_SPEAKER_VERIFICATION_ENABLED, false)
        set(value) = encryptedPrefs.edit { putBoolean(KEY_SPEAKER_VERIFICATION_ENABLED, value) }

    // 指定验证的用户 ID (为空则验证所有已注册用户)
    var speakerVerificationUserId: String?
        get() = encryptedPrefs.getString(KEY_SPEAKER_VERIFICATION_USER_ID, null)
        set(value) = encryptedPrefs.edit { putString(KEY_SPEAKER_VERIFICATION_USER_ID, value) }

    // ==================== 豆包实时语音大模型配置 ====================

    // 实时语音服务 AppId
    var realtimeVoiceAppId: String?
        get() = encryptedPrefs.getString(KEY_REALTIME_VOICE_APP_ID, null)
        set(value) = encryptedPrefs.edit().putString(KEY_REALTIME_VOICE_APP_ID, value).apply()

    // 实时语音服务 Token
    var realtimeVoiceToken: String?
        get() = encryptedPrefs.getString(KEY_REALTIME_VOICE_TOKEN, null)
        set(value) = encryptedPrefs.edit().putString(KEY_REALTIME_VOICE_TOKEN, value).apply()

    // 实时语音服务配置
    fun storeRealtimeVoiceConfig(appId: String, token: String) {
        encryptedPrefs.edit()
            .putString(KEY_REALTIME_VOICE_APP_ID, appId)
            .putString(KEY_REALTIME_VOICE_TOKEN, token)
            .apply()
    }

    fun getRealtimeVoiceConfig(): RealtimeVoiceConfigStorage? {
        val appId = encryptedPrefs.getString(KEY_REALTIME_VOICE_APP_ID, null) ?: return null
        val token = encryptedPrefs.getString(KEY_REALTIME_VOICE_TOKEN, null) ?: return null
        return RealtimeVoiceConfigStorage(appId, token)
    }

    data class RealtimeVoiceConfigStorage(
        val appId: String,
        val token: String
    )

    // ==================== 角色级别的实时语音音色配置 ====================

    /**
     * 存储角色的实时语音音色配置
     * @param roleId 角色ID
     * @param voiceId 音色ID（O版本音色）
     */
    fun storeRoleRealtimeVoice(roleId: String, voiceId: String) {
        encryptedPrefs.edit().putString("${KEY_ROLE_REALTIME_VOICE_PREFIX}$roleId", voiceId).apply()
    }

    /**
     * 获取角色的实时语音音色配置
     * @param roleId 角色ID
     * @return 音色ID，如果未配置则返回默认音色
     */
    fun getRoleRealtimeVoice(roleId: String): String {
        return encryptedPrefs.getString("${KEY_ROLE_REALTIME_VOICE_PREFIX}$roleId", null)
            ?: VOICE_VV  // 默认使用 vv 活泼女声
    }
}

/**
 * Regular preferences storage
 */
@Singleton
class PreferencesStorage @Inject constructor(
    private val context: Context
) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        "chat_prefs",
        Context.MODE_PRIVATE
    )

    /**
     * 通过 name 获取任意 SharedPreferences 实例(给模块级的二级 prefs 用,如 sshd_stats)。
     * 供 SshdManager 等独立子系统持久化自己的轻量状态。
     */
    fun sharedPreferences(name: String): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE)

    var currentRoleId: String?
        get() = prefs.getString(KEY_CURRENT_ROLE, null)
        set(value) = prefs.edit().putString(KEY_CURRENT_ROLE, value ?: "default").apply()

    var currentModelId: String?
        get() = prefs.getString(KEY_CURRENT_MODEL, null)
        set(value) = prefs.edit().putString(KEY_CURRENT_MODEL, value).apply()

    var currentProvider: String
        get() = prefs.getString(KEY_CURRENT_PROVIDER, "openai") ?: "openai"
        set(value) = prefs.edit().putString(KEY_CURRENT_PROVIDER, value).apply()

    var currentBaseUrl: String?
        get() = prefs.getString(KEY_CURRENT_BASE_URL, null)
        set(value) = prefs.edit().putString(KEY_CURRENT_BASE_URL, value).apply()

    var themeMode: Int
        get() = prefs.getInt(KEY_THEME_MODE, 0)
        set(value) = prefs.edit().putInt(KEY_THEME_MODE, value).apply()

    var streamEnabled: Boolean
        get() = prefs.getBoolean(KEY_STREAM_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_STREAM_ENABLED, value).apply()

    var temperature: Float
        get() = prefs.getFloat(KEY_TEMPERATURE, 0.7f)
        set(value) = prefs.edit().putFloat(KEY_TEMPERATURE, value).apply()

    /** Planner 单次 LLM 调用最大输出 Token（编排器/子 Agent 统一） */
    var plannerMaxOutputTokens: Int
        get() = prefs.getInt(KEY_PLANNER_MAX_OUTPUT_TOKENS, 8000)
        set(value) = prefs.edit().putInt(KEY_PLANNER_MAX_OUTPUT_TOKENS, value).apply()

    // Emotion Recognition Settings
    var emotionRecognitionEnabled: Boolean
        get() = prefs.getBoolean(KEY_EMOTION_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_EMOTION_ENABLED, value).apply()

    /**
     * Claude Code Agent 工作目录（远端 Windows 路径）
     *
     * 在 [com.example.chat.ui.settings.SettingsActivity] 中由用户配置。
     * 留空时 ClaudeCodeTool 拒绝执行（避免 LLM 幻觉路径）。
     */
    var claudeCodeWorkingDir: String?
        get() = prefs.getString(KEY_CLAUDE_CODE_WORKING_DIR, null)
        set(value) = prefs.edit().putString(KEY_CLAUDE_CODE_WORKING_DIR, value?.takeIf { it.isNotBlank() }).apply()

    var emotionRecognitionProvider: String
        get() = prefs.getString(KEY_EMOTION_PROVIDER, "openai") ?: "openai"
        set(value) = prefs.edit().putString(KEY_EMOTION_PROVIDER, value).apply()

    var ttsVoiceName: String?
        get() = prefs.getString(KEY_TTS_VOICE, null)
        set(value) = prefs.edit().putString(KEY_TTS_VOICE, value).apply()

    var ttsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TTS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TTS_ENABLED, value).apply()

    // Planner 单循环最大迭代步数（Hermes 风格 ReAct 上限，默认 25）
    var maxIterations: Int
        get() = prefs.getInt(KEY_MAX_ITERATIONS, 25)
        set(value) = prefs.edit().putInt(KEY_MAX_ITERATIONS, value).apply()

    // 自动发送表情包功能开关
    var autoSendEmojiEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SEND_EMOJI, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SEND_EMOJI, value).apply()

    // 知识图谱/长期记忆功能开关
    var knowledgeGraphEnabled: Boolean
        get() = prefs.getBoolean(KEY_KNOWLEDGE_GRAPH_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_KNOWLEDGE_GRAPH_ENABLED, value).apply()

    // V2: 智能遗忘功能开关
    var memoryAutoForgetEnabled: Boolean
        get() = prefs.getBoolean(KEY_MEMORY_AUTO_FORGET_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MEMORY_AUTO_FORGET_ENABLED, value).apply()

    // V2: 记忆保留天数
    var memoryRetentionDays: Int
        get() = prefs.getInt(KEY_MEMORY_RETENTION_DAYS, 90)
        set(value) = prefs.edit().putInt(KEY_MEMORY_RETENTION_DAYS, value).apply()

    // V2: 最低重要性阈值
    var memoryMinImportance: Float
        get() = prefs.getFloat(KEY_MEMORY_MIN_IMPORTANCE, 0.3f)
        set(value) = prefs.edit().putFloat(KEY_MEMORY_MIN_IMPORTANCE, value).apply()

    // V2: 衰减因子
    var memoryDecayFactor: Float
        get() = prefs.getFloat(KEY_MEMORY_DECAY_FACTOR, 0.95f)
        set(value) = prefs.edit().putFloat(KEY_MEMORY_DECAY_FACTOR, value).apply()

    // V2: 跨会话记忆共享开关
    var memoryShareEnabled: Boolean
        get() = prefs.getBoolean(KEY_MEMORY_SHARE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_MEMORY_SHARE_ENABLED, value).apply()

    // V2: Memory API Base URL
    var memoryApiBaseUrl: String?
        get() = prefs.getString(KEY_MEMORY_API_BASE_URL, null)
        set(value) = prefs.edit().putString(KEY_MEMORY_API_BASE_URL, value).apply()

    // 本地工具调用功能开关（打开应用、获取新闻等）
    var localToolEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_TOOL_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_TOOL_ENABLED, value).apply()

    // AI 每日行程定时生成开关
    var aiDailyItineraryEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_DAILY_ITINERARY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_AI_DAILY_ITINERARY_ENABLED, value).apply()

    /** 最近一次 Orchestrator 响应累计 token（持久化，退出界面后恢复） */
    var orchestratorTokensUsed: Int
        get() = prefs.getInt(KEY_ORCHESTRATOR_TOKENS_USED, 0)
        set(value) = prefs.edit().putInt(KEY_ORCHESTRATOR_TOKENS_USED, value).apply()

    // 后台自动唤醒悬浮窗开关
    var floatingAutoWakeEnabled: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_AUTO_WAKE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_AUTO_WAKE_ENABLED, value).apply()

    companion object {
        const val MAX_RECURSIONS_EASY = 0    // 干简单活
        const val MAX_RECURSIONS_MEDIUM = 1  // 有点难的东东
        const val MAX_RECURSIONS_HARD = 2    // 世纪难题（token爆炸）

        private const val KEY_CURRENT_ROLE = "current_role"
        private const val KEY_CURRENT_MODEL = "current_model"
        private const val KEY_CURRENT_PROVIDER = "current_provider"
        private const val KEY_CURRENT_BASE_URL = "current_base_url"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_STREAM_ENABLED = "stream_enabled"
        private const val KEY_TEMPERATURE = "temperature"
        private const val KEY_PLANNER_MAX_OUTPUT_TOKENS = "planner_max_output_tokens"
        private const val KEY_SESSION_ID = "session_id"
        private const val KEY_EMOTION_ENABLED = "emotion_enabled"
        private const val KEY_EMOTION_PROVIDER = "emotion_provider"
        private const val KEY_TTS_VOICE = "tts_voice"
        private const val KEY_TTS_ENABLED = "tts_enabled"
        private const val KEY_USER_AVATAR = "user_avatar"
        private const val KEY_USER_NICKNAME = "user_nickname"
        private const val KEY_LATEST_NEWS_PREVIEW = "latest_news_preview"
        private const val KEY_LATEST_FITNESS_PREVIEW = "latest_fitness_preview"
        private const val KEY_CAG_USER_ID = "cag_user_id"
        private const val KEY_CAG_DEVICE_ID = "cag_device_id"
        private const val KEY_CLAUDE_CODE_WORKING_DIR = "claude_code_working_dir"
        private const val KEY_AGENT_SESSIONS_JSON = "agent_sessions_json"
        private const val KEY_AGENT_ACTIVE_SESSION_ID = "agent_active_session_id"
        private const val KEY_AGENT_WORKING_DIR = "agent_working_dir"
        private const val KEY_AGENT_PERMISSION_MODE = "agent_permission_mode"
        private const val KEY_AGENT_RECENT_DIRS = "agent_recent_dirs"
        private const val KEY_AGENT_MESSAGES_JSON = "agent_messages_json"
        private const val KEY_MAX_ITERATIONS = "max_iterations"
        private const val KEY_AUTO_SEND_EMOJI = "auto_send_emoji"
        private const val KEY_KNOWLEDGE_GRAPH_ENABLED = "knowledge_graph_enabled"
        private const val KEY_LOCAL_TOOL_ENABLED = "local_tool_enabled"
        // V2 知识图谱配置
        private const val KEY_MEMORY_AUTO_FORGET_ENABLED = "memory_auto_forget_enabled"
        private const val KEY_MEMORY_RETENTION_DAYS = "memory_retention_days"
        private const val KEY_MEMORY_MIN_IMPORTANCE = "memory_min_importance"
        private const val KEY_MEMORY_DECAY_FACTOR = "memory_decay_factor"
        private const val KEY_MEMORY_SHARE_ENABLED = "memory_share_enabled"
        private const val KEY_MEMORY_API_BASE_URL = "memory_api_base_url"
        private const val KEY_AI_DAILY_ITINERARY_ENABLED = "ai_daily_itinerary_enabled"
        private const val KEY_FLOATING_AUTO_WAKE_ENABLED = "floating_auto_wake_enabled"
        private const val KEY_ORCHESTRATOR_TOKENS_USED = "orchestrator_tokens_used"
        // TTS 音频累积配置
        private const val KEY_TTS_AUDIO_ACCUMULATION_ENABLED = "tts_audio_accumulation_enabled"
        private const val KEY_TTS_AUDIO_MAX_RETENTION = "tts_audio_max_retention"
        private const val KEY_UI_TREE_BLACKLIST = "ui_tree_blacklist_apps"
        private const val KEY_DISABLED_SKILLS = "disabled_skill_ids"
        private const val KEY_TERMUX_MAX_TIMEOUT = "termux_max_timeout_ms"
        private const val KEY_TERMUX_SSH_ENABLED = "termux_ssh_enabled"
        private const val KEY_TERMUX_AUTO_RECOVERY_ENABLED = "termux_auto_recovery_enabled"
        private const val KEY_ASK_USER_TIMEOUT = "ask_user_timeout"
        private const val KEY_PLANNER_TIMEOUT_MS = "planner_timeout_ms"
        // readFile 截断配置（user-level，可调）
        private const val KEY_FILE_READ_CONTENT_MAX = "file_read_content_max_chars"
        private const val KEY_FILE_READ_CHUNK_LINES = "file_read_chunk_max_lines"
        private const val KEY_FILE_READ_CHUNK_CHARS = "file_read_chunk_max_chars"
        // observation 截断配置（user-level，可调）
        private const val KEY_OBSERVATION_DEFAULT_MAX = "observation_default_max_chars"
        private const val KEY_OBSERVATION_HEAVY_MAX = "observation_heavy_max_chars"
        // 上下文压缩配置（user-level，可调）
        private const val KEY_CONTEXT_COMPRESSION_ENABLED = "context_compression_enabled"
        private const val KEY_CONTEXT_COMPRESSION_THRESHOLD_RATIO = "context_compression_threshold_ratio"
        private const val KEY_CONTEXT_COMPRESSION_TARGET_RATIO = "context_compression_target_ratio"
        private const val KEY_CONTEXT_COMPRESSION_PROTECT_LAST_N = "context_compression_protect_last_n"
        // ReAct 主循环配置（user-level，可调）
        private const val KEY_REACT_FINISH_CONFIDENCE = "react_finish_confidence_threshold"
        private const val KEY_REACT_STALLED_STEP_LIMIT = "react_stalled_step_limit"
        private const val KEY_REACT_MIN_STEPS = "react_min_steps"
        // 工具配置（user-level，可调）
        private const val KEY_TOOL_DEFAULT_TIMEOUT_MS = "tool_default_timeout_ms"
        private const val KEY_TOOL_LONG_TIMEOUT_MS = "tool_long_timeout_ms"
        private const val KEY_TOOL_DEVICE_ACTION_DELAY_MS = "tool_device_action_delay_ms"
        // 反思配置（user-level，可调）
        private const val KEY_REFLECTOR_MAX_TRACE_PER_KEY = "reflector_max_trace_per_key"
        private const val KEY_REFLECTOR_MAX_SKILL_BODY_CHARS = "reflector_max_skill_body_chars"
        // observation 头部比例（user-level，可调）
        private const val KEY_OBSERVATION_HEAD_RATIO = "observation_head_ratio"
        // 并行工具执行配置（user-level，可调）
        private const val KEY_PARALLEL_ENABLED = "parallel_enabled"
        private const val KEY_PARALLEL_MAX_CONCURRENCY = "parallel_max_concurrency"
        // 子代理委派配置（user-level，可调）
        private const val KEY_DELEGATE_MAX_DEPTH = "delegate_max_depth"
        private const val KEY_DELEGATE_TIMEOUT_MS = "delegate_timeout_ms"
        // P1 协议化重构：工具产物相关配置
        private const val KEY_TOOL_OUTPUT_MODE = "tool_output_mode"
        private const val KEY_ARTIFACT_RETENTION_DAYS = "artifact_retention_days"
        private const val KEY_ARTIFACT_MAX_BYTES = "artifact_max_bytes"
        // SSH 后端 stale 阈值（秒），见 SshTermuxBackend 连接复用判断
        private const val KEY_TERMUX_SSH_STALE_SECONDS = "termux_ssh_stale_seconds"
        // Loading 动画配置
        private const val KEY_LOADING_ANIMATION_TYPE = "loading_animation_type"
        private const val KEY_LOADING_ANIMATION_CUSTOM_PATH = "loading_animation_custom_path"
    }

    /** loading 动画类型: "video" 或 "gif" */
    var loadingAnimationType: String
        get() = prefs.getString(KEY_LOADING_ANIMATION_TYPE, "video") ?: "video"
        set(value) = prefs.edit().putString(KEY_LOADING_ANIMATION_TYPE, value).apply()

    /** 自定义 GIF 文件路径（null 表示使用内置 nothing.gif） */
    var loadingAnimationCustomPath: String?
        get() = prefs.getString(KEY_LOADING_ANIMATION_CUSTOM_PATH, null)
        set(value) = prefs.edit().putString(KEY_LOADING_ANIMATION_CUSTOM_PATH, value).apply()

    var userAvatarPath: String?
        get() = prefs.getString(KEY_USER_AVATAR, null)
        set(value) = prefs.edit().putString(KEY_USER_AVATAR, value).apply()

    var userNickname: String?
        get() = prefs.getString(KEY_USER_NICKNAME, "用户")
        set(value) = prefs.edit().putString(KEY_USER_NICKNAME, value).apply()

    var latestNewsPreview: String?
        get() = prefs.getString(KEY_LATEST_NEWS_PREVIEW, null)
        set(value) = prefs.edit().putString(KEY_LATEST_NEWS_PREVIEW, value).apply()

    var latestFitnessPreview: String?
        get() = prefs.getString(KEY_LATEST_FITNESS_PREVIEW, null)
        set(value) = prefs.edit().putString(KEY_LATEST_FITNESS_PREVIEW, value).apply()

    // CAG 协议用户 ID（Agent 公众号使用）
    var cagUserId: String?
        get() = prefs.getString(KEY_CAG_USER_ID, null)
        set(value) = prefs.edit().putString(KEY_CAG_USER_ID, value).apply()

    // CAG 协议设备 ID（首次启动生成，稳定不变）
    var cagDeviceId: String?
        get() = prefs.getString(KEY_CAG_DEVICE_ID, null)
        set(value) = prefs.edit().putString(KEY_CAG_DEVICE_ID, value).apply()

    // Agent 公众号会话列表（JSON 字符串）
    var agentSessionsJson: String?
        get() = prefs.getString(KEY_AGENT_SESSIONS_JSON, null)
        set(value) = prefs.edit().putString(KEY_AGENT_SESSIONS_JSON, value).apply()

    // Agent 公众号当前活跃会话 ID
    var agentActiveSessionId: String?
        get() = prefs.getString(KEY_AGENT_ACTIVE_SESSION_ID, null)
        set(value) = prefs.edit().putString(KEY_AGENT_ACTIVE_SESSION_ID, value).apply()

    // Agent 工作目录（agent 进程工作目录，用于发现项目级 .claude/settings.json、CLAUDE.md）
    var agentWorkingDir: String
        get() = prefs.getString(KEY_AGENT_WORKING_DIR, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AGENT_WORKING_DIR, value).apply()

    // Agent 权限模式（default / acceptEdits / plan / bypassPermissions）
    var agentPermissionMode: String
        get() = prefs.getString(KEY_AGENT_PERMISSION_MODE, "default") ?: "default"
        set(value) = prefs.edit().putString(KEY_AGENT_PERMISSION_MODE, value).apply()

    // Agent 最近使用的工作目录（JSON 数组字符串）
    var agentRecentDirsJson: String?
        get() = prefs.getString(KEY_AGENT_RECENT_DIRS, null)
        set(value) = prefs.edit().putString(KEY_AGENT_RECENT_DIRS, value).apply()

    // Agent 各会话历史消息（JSON 字符串，SessionMessages）
    var agentMessagesJson: String?
        get() = prefs.getString(KEY_AGENT_MESSAGES_JSON, null)
        set(value) = prefs.edit().putString(KEY_AGENT_MESSAGES_JSON, value).apply()

    // TTS 音频累积功能开关
    var ttsAudioAccumulationEnabled: Boolean
        get() = prefs.getBoolean(KEY_TTS_AUDIO_ACCUMULATION_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TTS_AUDIO_ACCUMULATION_ENABLED, value).apply()

    // TTS 音频最大保留条数
    var ttsAudioMaxRetention: Int
        get() = prefs.getInt(KEY_TTS_AUDIO_MAX_RETENTION, 100)
        set(value) = prefs.edit().putInt(KEY_TTS_AUDIO_MAX_RETENTION, value).apply()

    var uiTreeBlacklistApps: Set<String>
        get() = prefs.getStringSet(KEY_UI_TREE_BLACKLIST, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_UI_TREE_BLACKLIST, value).apply()

    /**
     * 用户禁用的 skill id 集合
     *
     * 被禁用的 skill 仍保留在磁盘和内存中，但 [com.example.chat.core.agent.skill.AgentSkillLoader]
     * 在加载/查询时会过滤掉这些 id，编排器/子代理将看不到它们。
     * - 静态 assets skill 和动态 skill 均可被禁用
     * - 不影响"删除"操作（删除仅动态 skill 可见，由 DynamicSkillStore 负责）
     */
    var disabledSkillIds: Set<String>
        get() = prefs.getStringSet(KEY_DISABLED_SKILLS, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_DISABLED_SKILLS, value).apply()

    // Termux 脚本最大超时时间（毫秒），默认 120s
    var termuxMaxTimeoutMs: Int
        get() = prefs.getInt(KEY_TERMUX_MAX_TIMEOUT, 120_000)
        set(value) = prefs.edit().putInt(KEY_TERMUX_MAX_TIMEOUT, value).apply()

    // Termux SSH 后端开关(默认 false,走 RUN_COMMAND;true 走 SSH 通道)
    var termuxSshEnabled: Boolean
        get() = prefs.getBoolean(KEY_TERMUX_SSH_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TERMUX_SSH_ENABLED, value).apply()

    // Termux 自动恢复开关：启动时发现 Termux 未就绪，是否自动拉起 Termux UI 尝试恢复（默认 true）
    var termuxAutoRecoveryEnabled: Boolean
        get() = prefs.getBoolean(KEY_TERMUX_AUTO_RECOVERY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TERMUX_AUTO_RECOVERY_ENABLED, value).apply()

    // AskUser 弹窗用户回复超时（秒），0 表示未设置走 agent_config.json 兜底
    var askUserTimeoutSeconds: Int
        get() = prefs.getInt(KEY_ASK_USER_TIMEOUT, 0)
        set(value) = prefs.edit().putInt(KEY_ASK_USER_TIMEOUT, value).apply()

    // Planner 总超时（毫秒），默认 10 分钟
    var plannerTimeoutMs: Long
        get() = prefs.getLong(KEY_PLANNER_TIMEOUT_MS, 600_000L)
        set(value) = prefs.edit().putLong(KEY_PLANNER_TIMEOUT_MS, value).apply()

    // ── readFile 截断配置（覆盖 agent_config.json 默认值） ──

    /** readFile 全文解析字符上限（默认 500_000） */
    var fileReadContentMaxChars: Int
        get() = prefs.getInt(KEY_FILE_READ_CONTENT_MAX, 500_000)
        set(value) = prefs.edit().putInt(KEY_FILE_READ_CONTENT_MAX, value).apply()

    /** readFile 分块读取每块最大行数（默认 500） */
    var fileReadChunkMaxLines: Int
        get() = prefs.getInt(KEY_FILE_READ_CHUNK_LINES, 500)
        set(value) = prefs.edit().putInt(KEY_FILE_READ_CHUNK_LINES, value).apply()

    /** readFile 分块读取单块字符上限（默认 200_000） */
    var fileReadChunkMaxChars: Int
        get() = prefs.getInt(KEY_FILE_READ_CHUNK_CHARS, 200_000)
        set(value) = prefs.edit().putInt(KEY_FILE_READ_CHUNK_CHARS, value).apply()

    /** 工具 observation 默认字符上限（默认 6000） */
    var observationDefaultMaxChars: Int
        get() = prefs.getInt(KEY_OBSERVATION_DEFAULT_MAX, 6000)
        set(value) = prefs.edit().putInt(KEY_OBSERVATION_DEFAULT_MAX, value).apply()

    /** 重工具（getUITree/readFile/...）observation 字符上限（默认 2000） */
    var observationHeavyMaxChars: Int
        get() = prefs.getInt(KEY_OBSERVATION_HEAVY_MAX, 2000)
        set(value) = prefs.edit().putInt(KEY_OBSERVATION_HEAVY_MAX, value).apply()

    /** observation 截断时头部占比（默认 0.66；0 表示未设置走 config 兜底） */
    var observationHeadRatio: Float
        get() = prefs.getFloat(KEY_OBSERVATION_HEAD_RATIO, 0f)
        set(value) = prefs.edit().putFloat(KEY_OBSERVATION_HEAD_RATIO, value).apply()

    // ── P1 协议化重构：工具产物配置（user-level，可调） ──

    /**
     * 工具输出模式(默认 "AUTO")。
     * 取值: "AUTO" | "RAW" | "STRUCTURED"
     *  - AUTO:智能(短文本透传,长数据自动落盘+摘要)
     *  - RAW:原始(脚本 stdout 直接给 LLM,无摘要)
     *  - STRUCTURED:协议化(强制落盘+<output>标签)
     */
    var toolOutputMode: String
        get() = prefs.getString(KEY_TOOL_OUTPUT_MODE, "AUTO") ?: "AUTO"
        set(value) = prefs.edit().putString(KEY_TOOL_OUTPUT_MODE, value).apply()

    /** 产物保留天数(默认 1;0 表示不清理,永久保留) */
    var artifactRetentionDays: Int
        get() = prefs.getInt(KEY_ARTIFACT_RETENTION_DAYS, 1)
        set(value) = prefs.edit().putInt(KEY_ARTIFACT_RETENTION_DAYS, value).apply()

    /**
     * 单产物大小上限字节数(默认 1MB;防止 LLM 异常大输出撑爆磁盘)。
     *
     * @deprecated 该字段历史上只在清理阶段按 size 删除超大产物,跟"是否落盘"无关。
     * ArtifactJanitor 已不再读取此值,Settings UI 已移除该入口。字段保留以兼容老用户数据。
     */
    @Deprecated("不再影响任何运行时行为,仅保留兼容")
    var artifactMaxBytes: Long
        get() = prefs.getLong(KEY_ARTIFACT_MAX_BYTES, 1024L * 1024L)
        set(value) = prefs.edit().putLong(KEY_ARTIFACT_MAX_BYTES, value).apply()

    /**
     * SSH 连接 stale 阈值(秒)。SshTermuxBackend 在每次 connect() 时检查
     * "上次成功时间"是否超过这个值,超过则主动重连,防止 wifi 切换 / 后台恢复后的半死连接。
     *
     * 默认 300 秒(5 分钟),范围 60~3600。power user 可调小(高敏)或调大(省重连开销)。
     */
    var termuxSshStaleSeconds: Int
        get() = prefs.getInt(KEY_TERMUX_SSH_STALE_SECONDS, 300)
        set(value) = prefs.edit().putInt(KEY_TERMUX_SSH_STALE_SECONDS, value).apply()

    // ── 上下文压缩配置（user-level，可调） ──

    /** 上下文压缩开关（默认 true） */
    var contextCompressionEnabled: Boolean
        get() = prefs.getBoolean(KEY_CONTEXT_COMPRESSION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_CONTEXT_COMPRESSION_ENABLED, value).apply()

    /** 压缩阈值比例（占可用上下文窗口的比例，默认 0.50） */
    var contextCompressionThresholdRatio: Float
        get() = prefs.getFloat(KEY_CONTEXT_COMPRESSION_THRESHOLD_RATIO, 0.50f)
        set(value) = prefs.edit().putFloat(KEY_CONTEXT_COMPRESSION_THRESHOLD_RATIO, value).apply()

    /** 压缩目标比例（占阈值的比例，默认 0.20） */
    var contextCompressionTargetRatio: Float
        get() = prefs.getFloat(KEY_CONTEXT_COMPRESSION_TARGET_RATIO, 0.20f)
        set(value) = prefs.edit().putFloat(KEY_CONTEXT_COMPRESSION_TARGET_RATIO, value).apply()

    /** 最小保留最近消息条数（默认 20） */
    var contextCompressionProtectLastN: Int
        get() = prefs.getInt(KEY_CONTEXT_COMPRESSION_PROTECT_LAST_N, 20)
        set(value) = prefs.edit().putInt(KEY_CONTEXT_COMPRESSION_PROTECT_LAST_N, value).apply()

    // ── ReAct 主循环配置（覆盖 agent_config.json 默认值；user-level，运行时生效） ──

    /** 完成置信度阈值（0~1；0 表示未设置走 config 兜底） */
    var reactFinishConfidenceThreshold: Float
        get() = prefs.getFloat(KEY_REACT_FINISH_CONFIDENCE, 0f)
        set(value) = prefs.edit().putFloat(KEY_REACT_FINISH_CONFIDENCE, value).apply()

    /** Stalled 检测阈值（连续 N 步相同动作视为卡住；0 表示未设置走 config 兜底） */
    var reactStalledStepLimit: Int
        get() = prefs.getInt(KEY_REACT_STALLED_STEP_LIMIT, 0)
        set(value) = prefs.edit().putInt(KEY_REACT_STALLED_STEP_LIMIT, value).apply()

    /** 最小迭代步数（0 表示未设置走 config 兜底） */
    var reactMinSteps: Int
        get() = prefs.getInt(KEY_REACT_MIN_STEPS, 0)
        set(value) = prefs.edit().putInt(KEY_REACT_MIN_STEPS, value).apply()

    // ── 工具配置（覆盖 agent_config.json 默认值；user-level，运行时生效） ──

    /** 工具默认超时（毫秒；0 表示未设置走 config 兜底） */
    var toolDefaultTimeoutMs: Long
        get() = prefs.getLong(KEY_TOOL_DEFAULT_TIMEOUT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_TOOL_DEFAULT_TIMEOUT_MS, value).apply()

    /** 长工具超时（毫秒；0 表示未设置走 config 兜底） */
    var toolLongTimeoutMs: Long
        get() = prefs.getLong(KEY_TOOL_LONG_TIMEOUT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_TOOL_LONG_TIMEOUT_MS, value).apply()

    /** 设备写操作延迟（毫秒；0 表示未设置走 config 兜底） */
    var toolDeviceActionDelayMs: Long
        get() = prefs.getLong(KEY_TOOL_DEVICE_ACTION_DELAY_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_TOOL_DEVICE_ACTION_DELAY_MS, value).apply()

    // ── 反思配置（覆盖 agent_config.json 默认值；user-level，运行时生效） ──

    /** 反思 trace 保留数（0 表示未设置走 config 兜底） */
    var reflectorMaxTracePerKey: Int
        get() = prefs.getInt(KEY_REFLECTOR_MAX_TRACE_PER_KEY, 0)
        set(value) = prefs.edit().putInt(KEY_REFLECTOR_MAX_TRACE_PER_KEY, value).apply()

    /** Skill body 字符上限（0 表示未设置走 config 兜底） */
    var reflectorMaxSkillBodyChars: Int
        get() = prefs.getInt(KEY_REFLECTOR_MAX_SKILL_BODY_CHARS, 0)
        set(value) = prefs.edit().putInt(KEY_REFLECTOR_MAX_SKILL_BODY_CHARS, value).apply()

    // ── 并行工具执行配置（覆盖 agent_config.json 默认值；user-level，运行时生效） ──

    /** 单轮 tool_call 并行执行开关（默认 false） */
    var parallelEnabled: Boolean
        get() = prefs.getBoolean(KEY_PARALLEL_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_PARALLEL_ENABLED, value).apply()

    /** 单轮 tool_call 最大并发数（0 表示未设置走 config 兜底） */
    var parallelMaxConcurrency: Int
        get() = prefs.getInt(KEY_PARALLEL_MAX_CONCURRENCY, 0)
        set(value) = prefs.edit().putInt(KEY_PARALLEL_MAX_CONCURRENCY, value).apply()

    // ── 子代理委派配置（覆盖 agent_config.json 默认值；user-level，运行时生效） ──

    /** 子代理最大委派深度（-1 表示未设置走 config 兜底） */
    var delegateMaxDepth: Int
        get() = prefs.getInt(KEY_DELEGATE_MAX_DEPTH, -1)
        set(value) = prefs.edit().putInt(KEY_DELEGATE_MAX_DEPTH, value).apply()

    /** 子代理整体超时（毫秒；0 表示未设置走 config 兜底） */
    var delegateTimeoutMs: Long
        get() = prefs.getLong(KEY_DELEGATE_TIMEOUT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_DELEGATE_TIMEOUT_MS, value).apply()

    fun getSessionId(): String {
        var sessionId = prefs.getString(KEY_SESSION_ID, null)
        if (sessionId == null) {
            sessionId = java.util.UUID.randomUUID().toString()
            prefs.edit().putString(KEY_SESSION_ID, sessionId).apply()
        }
        return sessionId
    }

    fun clearSession() {
        prefs.edit().remove(KEY_SESSION_ID).apply()
    }
}
