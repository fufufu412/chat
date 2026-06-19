package com.example.chat.infra.config

import android.content.Context
import android.util.Log
import com.charleskorn.kaml.Yaml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ConfigManager"
private const val CACHE_FILE_NAME = "config_cache.yaml"
private const val NACOS_TIMEOUT_SECONDS = 5L

/**
 * 配置管理器
 *
 * 配置优先级（启动时按顺序应用，后者覆盖前者）：
 * 1. assets/config.yaml          （随 APK 打包的兜底默认值）
 * 2. filesDir/config_cache.yaml  （上次成功拉到的 Nacos 快照，离线/弱网兜底）
 * 3. Nacos 配置中心（HTTP REST）  （在线最新值；拉到后写回缓存）
 *
 * 实现说明：
 * - 通过 Nacos OpenAPI v1: GET /nacos/v1/cs/configs?dataId=...&group=...&tenant=...
 * - 不使用 nacos-client SDK：该 SDK 启动时通过 log4j2 的 ServiceLoader
 *   触发 LambdaMetafactory.metafactory（Java 标准库 API），Android 无此方法，
 *   导致 SDK 内部日志失败 → 后续 getConfig 异常被静默吞掉返回 null
 * - 启动时拉取一次，无长轮询；远端配置变更需用户重启应用生效
 *
 * 调用方语义：
 * - getMinioConfig() / getAppConfig() 始终返回 @Volatile 的最新值
 * - Splash 启动时 fire-and-forget 调用 initialize()，不阻塞导航
 */
@Singleton
class ConfigManager @Inject constructor(
    private val context: Context
) {
    // 缓存文件（持久化最近一次成功拉到的 Nacos 配置，便于断网冷启动复用）
    private val cacheFile: File by lazy { File(context.filesDir, CACHE_FILE_NAME) }

    // 内存缓存
    @Volatile
    private var config: AppConfig = AppConfig()

    // 是否已初始化
    @Volatile
    private var initialized = false

    /**
     * 初始化配置：assets → 缓存 → Nacos 三级 fallback
     * 应在应用启动时调用（推荐 SplashActivity / AppInitializer）
     */
    suspend fun initialize() {
        if (initialized) return

        // 第一步：加载 assets 兜底
        loadLocalConfig()

        // 第二步：加载上一次成功的 Nacos 快照覆盖 assets（若存在）
        loadCachedConfig()

        // 第三步：尝试从 Nacos 拉取最新值并写回缓存
        try {
            fetchFromNacos()
        } catch (e: Exception) {
            Log.w(TAG, "Nacos 配置拉取失败，使用缓存/本地兜底配置", e)
        }

        initialized = true
        Log.i(TAG, "配置初始化完成，MinIO endpoint: ${config.minio.endpoint}")
    }

    /**
     * 从 assets/config.yaml 加载本地默认配置
     */
    private suspend fun loadLocalConfig() = withContext(Dispatchers.IO) {
        try {
            val yamlContent = context.assets.open("config.yaml").bufferedReader().use { it.readText() }
            config = Yaml.default.decodeFromString(AppConfig.serializer(), yamlContent)
            Log.i(TAG, "本地配置加载成功")
        } catch (e: Exception) {
            Log.e(TAG, "本地配置加载失败，使用代码默认值: ${e.message}")
            config = AppConfig()
        }
    }

    /**
     * 加载上次成功的 Nacos 缓存快照
     *
     * - 缓存不存在：直接跳过（首次启动场景）
     * - 解析失败：删除缓存文件，回退到 assets（可能因 Nacos 端配错被污染）
     */
    private suspend fun loadCachedConfig() = withContext(Dispatchers.IO) {
        if (!cacheFile.exists()) return@withContext
        try {
            val text = cacheFile.readText()
            if (text.isBlank()) return@withContext
            config = Yaml.default.decodeFromString(AppConfig.serializer(), text)
            Log.i(TAG, "缓存配置加载成功: ${cacheFile.absolutePath}")
        } catch (e: Exception) {
            Log.w(TAG, "缓存配置解析失败，删除缓存并回退本地: ${e.message}")
            runCatching { cacheFile.delete() }
        }
    }

    /**
     * 持久化 Nacos 拉到的 yaml 文本，供下次冷启动复用
     */
    private fun writeCache(yamlText: String) {
        try {
            cacheFile.writeText(yamlText)
        } catch (e: Exception) {
            Log.w(TAG, "写入配置缓存失败: ${e.message}")
        }
    }

    /**
     * 通过 Nacos OpenAPI v1 拉取配置
     *
     * 端点：GET http://{serverAddr}/nacos/v1/cs/configs?dataId=&group=&tenant=
     * - 200：响应体即为配置内容（yaml 文本）
     * - 404：配置不存在（dataId/group/tenant 没匹配上），按"远端无配置"处理，不抛异常
     * - 其它：视为远端故障，抛异常由 initialize() 的 catch 兜底
     *
     * 「public」默认命名空间在 Nacos 内部用空字符串表示，提交参数时按空串发送
     */
    private suspend fun fetchFromNacos() = withContext(Dispatchers.IO) {
        val nacosConfig = config.nacos
        val tenant = if (nacosConfig.namespace.equals("public", ignoreCase = true)) {
            ""
        } else {
            nacosConfig.namespace
        }

        val url = buildString {
            append("http://").append(nacosConfig.serverAddr).append("/nacos/v1/cs/configs")
            append("?dataId=").append(URLEncoder.encode(nacosConfig.dataId, "UTF-8"))
            append("&group=").append(URLEncoder.encode(nacosConfig.group, "UTF-8"))
            append("&tenant=").append(URLEncoder.encode(tenant, "UTF-8"))
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(NACOS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(NACOS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(url).get().build()

        client.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> {
                    val yamlText = response.body?.string().orEmpty()
                    if (yamlText.isBlank()) {
                        Log.w(TAG, "Nacos 配置为空，使用缓存/本地兜底配置")
                        return@use
                    }
                    val remoteConfig = Yaml.default.decodeFromString(AppConfig.serializer(), yamlText)
                    config = remoteConfig
                    writeCache(yamlText)
                    Log.i(TAG, "Nacos 配置拉取成功，MinIO endpoint: ${config.minio.endpoint}")
                }
                404 -> {
                    Log.w(TAG, "Nacos 远端无该配置（404），使用缓存/本地兜底配置")
                }
                else -> {
                    error("Nacos HTTP ${response.code}: ${response.message}")
                }
            }
        }
    }

    /**
     * 获取当前 MinIO 配置
     */
    fun getMinioConfig(): MinioConfig = config.minio

    /**
     * 获取完整应用配置
     */
    fun getAppConfig(): AppConfig = config
}
