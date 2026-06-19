package com.example.chat.infra.config

import android.content.Context
import android.util.Log
import com.charleskorn.kaml.Yaml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ConfigManager"
private const val CACHE_FILE_NAME = "config_cache.yaml"

/**
 * 配置管理器
 *
 * 配置优先级（启动时按顺序应用，后者覆盖前者）：
 * 1. assets/config.yaml          （随 APK 打包的兜底默认值）
 * 2. filesDir/config_cache.yaml  （上次成功拉到的 Nacos 快照，离线/弱网兜底）
 * 3. Nacos 配置中心               （在线最新值；拉到后写回缓存，监听变更亦写回）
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

    // Nacos 配置服务
    private var nacosConfigService: com.alibaba.nacos.client.config.NacosConfigService? = null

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
            initNacosAndFetch()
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
     * 初始化 Nacos 客户端并拉取配置
     */
    private suspend fun initNacosAndFetch() = withContext(Dispatchers.IO) {
        try {
            val nacosConfig = config.nacos

            // 创建 Nacos 配置服务
            // 注意：Nacos 的「public」默认命名空间在 SDK 层面要传空字符串，
            // 直接传 "public" 会被当作真实命名空间 ID 查询，返回空结果
            val namespaceForSdk = if (nacosConfig.namespace.equals("public", ignoreCase = true)) {
                ""
            } else {
                nacosConfig.namespace
            }
            val properties = java.util.Properties().apply {
                setProperty("serverAddr", nacosConfig.serverAddr)
                setProperty("namespace", namespaceForSdk)
            }
            nacosConfigService = com.alibaba.nacos.client.config.NacosConfigService(properties)

            // 从 Nacos 拉取配置
            val remoteYaml = try {
                nacosConfigService?.getConfig(
                    nacosConfig.dataId,
                    nacosConfig.group,
                    5000L // 超时 5 秒
                )
            } catch (e: Throwable) {
                // SDK 内部某些路径会用 printStackTrace 吞掉真实原因，这里显式记录完整堆栈
                Log.e(TAG, "Nacos getConfig 抛出异常", e)
                null
            }

            if (!remoteYaml.isNullOrBlank()) {
                val remoteConfig = Yaml.default.decodeFromString(AppConfig.serializer(), remoteYaml)
                config = remoteConfig
                writeCache(remoteYaml)
                Log.i(TAG, "Nacos 配置拉取成功，MinIO endpoint: ${config.minio.endpoint}")

                // 注册配置变更监听
                nacosConfigService?.addListener(
                    nacosConfig.dataId,
                    nacosConfig.group,
                    object : com.alibaba.nacos.api.config.listener.Listener {
                        override fun getExecutor() = null
                        override fun receiveConfigInfo(configInfo: String?) {
                            if (!configInfo.isNullOrBlank()) {
                                try {
                                    val updatedConfig = Yaml.default.decodeFromString(AppConfig.serializer(), configInfo)
                                    config = updatedConfig
                                    writeCache(configInfo)
                                    Log.i(TAG, "Nacos 配置变更已更新，MinIO endpoint: ${config.minio.endpoint}")
                                } catch (e: Exception) {
                                    Log.e(TAG, "Nacos 配置变更解析失败: ${e.message}")
                                }
                            }
                        }
                    }
                )
            } else {
                Log.w(TAG, "Nacos 配置为空，使用缓存/本地兜底配置")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Nacos 连接失败", e)
            throw e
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
