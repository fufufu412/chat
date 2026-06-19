package com.example.chat.infra.config

import android.content.Context
import android.util.Log
import com.charleskorn.kaml.Yaml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ConfigManager"

/**
 * 配置管理器
 *
 * 配置优先级：Nacos 配置中心 > 本地 assets/config.yaml
 *
 * 工作流程：
 * 1. 启动时读取 assets/config.yaml 作为默认配置
 * 2. 尝试从 Nacos 拉取最新配置覆盖
 * 3. Nacos 不可用时使用本地兜底
 */
@Singleton
class ConfigManager @Inject constructor(
    private val context: Context
) {
    // 内存缓存
    @Volatile
    private var config: AppConfig = AppConfig()

    // Nacos 配置服务
    private var nacosConfigService: com.alibaba.nacos.client.config.NacosConfigService? = null

    // 是否已初始化
    @Volatile
    private var initialized = false

    /**
     * 初始化配置：先加载本地 yaml，再尝试从 Nacos 拉取
     * 应在应用启动时调用（Application.onCreate 或 Hilt 入口）
     */
    suspend fun initialize() {
        if (initialized) return

        // 第一步：加载本地 yaml 兜底配置
        loadLocalConfig()

        // 第二步：尝试从 Nacos 拉取覆盖
        try {
            initNacosAndFetch()
        } catch (e: Exception) {
            Log.w(TAG, "Nacos 配置拉取失败，使用本地兜底配置: ${e.message}")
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
     * 初始化 Nacos 客户端并拉取配置
     */
    private suspend fun initNacosAndFetch() = withContext(Dispatchers.IO) {
        try {
            val nacosConfig = config.nacos

            // 创建 Nacos 配置服务
            val properties = java.util.Properties().apply {
                setProperty("serverAddr", nacosConfig.serverAddr)
                setProperty("namespace", nacosConfig.namespace)
            }
            nacosConfigService = com.alibaba.nacos.client.config.NacosConfigService(properties)

            // 从 Nacos 拉取配置
            val remoteYaml = nacosConfigService?.getConfig(
                nacosConfig.dataId,
                nacosConfig.group,
                5000L // 超时 5 秒
            )

            if (!remoteYaml.isNullOrBlank()) {
                val remoteConfig = Yaml.default.decodeFromString(AppConfig.serializer(), remoteYaml)
                config = remoteConfig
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
                                    Log.i(TAG, "Nacos 配置变更已更新，MinIO endpoint: ${config.minio.endpoint}")
                                } catch (e: Exception) {
                                    Log.e(TAG, "Nacos 配置变更解析失败: ${e.message}")
                                }
                            }
                        }
                    }
                )
            } else {
                Log.w(TAG, "Nacos 配置为空，使用本地兜底配置")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Nacos 连接失败: ${e.message}")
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
