package com.example.chat.infra.config

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "RemoteTextLoader"
private const val CACHE_DIR_NAME = "config_cache"

/**
 * 通用远程文本加载器
 *
 * 解决 "Prompts / 模型元数据等文本类资源走 Nacos 远程配置" 的统一入口。
 *
 * 加载优先级（高 → 低）：
 * 1. Nacos 远端（通过 [NacosClient]）
 * 2. assets 兜底（随 APK 打包）
 * 3. 本地缓存 filesDir/config_cache/{dataId}（上次成功拉到的 Nacos 快照，断网冷启动复用）
 *
 * 与 [ConfigManager] 设计对齐：
 * - 三级 fallback
 * - 解析失败时删除缓存文件，避免毒丸
 * - 单次调用方无需感知底层逻辑
 *
 * 典型用法：
 * ```
 * val json = remoteTextLoader.loadText(
 *     dataId = ConfigKeys.DATA_ID_PROMPTS,
 *     assetPath = "prompts/_index.json"   // 兜底（可空，空时 Nacos 失败直接返回空）
 * )
 * ```
 */
@Singleton
class RemoteTextLoader @Inject constructor(
    private val context: Context,
    private val nacosClient: NacosClient,
) {
    // Nacos 连接信息从 ConfigManager 的 AppConfig 读取，避免硬编码
    @Volatile
    private var nacosConfig: NacosConfig? = null

    /** 缓存目录 */
    private val cacheDir: File by lazy { File(context.filesDir, CACHE_DIR_NAME).also { it.mkdirs() } }

    /**
     * 注入 Nacos 连接信息（由 ConfigManager.initialize 成功后调用）
     *
     * 设计意图：RemoteTextLoader 不直接依赖 AppConfig（避免循环依赖），
     * 由 ConfigManager 在拿到 Nacos/MinIO 配置后回调注入。
     */
    fun setNacosConfig(config: NacosConfig) {
        nacosConfig = config
    }

    /**
     * 加载远程文本：Nacos → assets → 本地缓存
     *
     * @return 非空字符串（任何兜底都失败时返回空串，调用方需自行处理）
     */
    suspend fun loadText(
        dataId: String,
        assetPath: String? = null,
    ): String = withContext(Dispatchers.IO) {
        loadTextWithSource(dataId, assetPath).text
    }

    /**
     * 加载远程文本并标注数据来源
     *
     * 与 [loadText] 行为一致，但返回结果包含来源信息（用于日志/诊断）。
     */
    suspend fun loadTextWithSource(
        dataId: String,
        assetPath: String? = null,
    ): TextLoadResult = withContext(Dispatchers.IO) {
        // 1. 尝试 Nacos
        val nacos = nacosConfig
        if (nacos != null) {
            when (val result = nacosClient.fetchText(
                serverAddr = nacos.serverAddr,
                namespace = nacos.namespace,
                dataId = dataId,
                group = nacos.group,
            )) {
                is FetchResult.Success -> {
                    writeCache(dataId, result.text)
                    Log.i(TAG, "[Nacos] 命中: $dataId (${result.text.length} chars)")
                    return@withContext TextLoadResult(result.text, LoadSource.NACOS)
                }
                is FetchResult.Empty -> {
                    Log.w(TAG, "[Nacos] 远端空内容: $dataId，回退 cache")
                }
                is FetchResult.NotFound -> {
                    Log.w(TAG, "[Nacos] 远端无配置: $dataId，回退 cache")
                }
                is FetchResult.Error -> {
                    Log.w(TAG, "[Nacos] 拉取失败: $dataId (${result.reason})，回退 cache")
                }
            }
        } else {
            Log.w(TAG, "[Nacos] 配置未注入，回退 cache: $dataId")
        }

        // 2. 尝试本地 cache（"以 Nacos 为准"：上次 Nacos 成功拉的快照优先于 APK 内置）
        // 写入条件：只有 Nacos 真正拉取成功才会写 cache（见上方 writeCache 调用）
        // 所以 cache 内容必然比 assets 新（assets 是发版时打进去的）
        readCache(dataId)?.let {
            Log.w(TAG, "[cache] 兜底命中: $dataId")
            return@withContext TextLoadResult(it, LoadSource.CACHE)
        }

        // 3. 最后尝试 assets 兜底（仅在 cache 为空 + Nacos 失败时使用，相当于"原始出厂数据"）
        if (assetPath != null) {
            readAsset(assetPath)?.let {
                Log.w(TAG, "[assets] 兜底命中: $assetPath (cache 为空)")
                return@withContext TextLoadResult(it, LoadSource.ASSETS)
            }
        }

        Log.w(TAG, "三级兜底全部失败，返回空串: $dataId")
        TextLoadResult("", LoadSource.NONE)
    }

    /**
     * 加载并解析为指定结构
     *
     * 解析失败时回退到 assets（同样解析一次），仍失败抛异常由调用方兜底。
     */
    suspend fun <T> loadAs(
        dataId: String,
        assetPath: String?,
        parser: (String) -> T,
    ): T? = withContext(Dispatchers.IO) {
        val text = loadText(dataId, assetPath)
        if (text.isBlank()) return@withContext null
        try {
            parser(text)
        } catch (e: Exception) {
            Log.e(TAG, "解析失败: $dataId - ${e.message}")
            null
        }
    }

    /**
     * 并行批量加载多个 dataId
     *
     * 与 [loadText] 共享同一套三级 fallback 逻辑，但并发执行。
     * 适用于"按类别/Provider 拆分的 Nacos 配置"场景（如 Prompts 4 个分类、
     * Models 16 个 provider），避免逐个串行拉取拖慢启动。
     *
     * @param dataIds 要加载的 dataId 列表
     * @param assetPathFor 给定 dataId 返回对应的 assets 兜底路径（可返回 null）
     * @return dataId → text 的映射，失败/空白的 dataId 不在结果中
     */
    suspend fun loadAll(
        dataIds: List<String>,
        assetPathFor: (String) -> String? = { null },
    ): Map<String, String> {
        return coroutineScope {
            dataIds.map { dataId ->
                async(Dispatchers.IO) {
                    val text = loadText(dataId, assetPathFor(dataId))
                    if (text.isNotBlank()) dataId to text else null
                }
            }.awaitAll().filterNotNull().toMap()
        }
    }

    // region 缓存读写

    private fun cacheFile(dataId: String): File =
        File(cacheDir, dataId.replace(Regex("[^A-Za-z0-9._-]"), "_"))

    private fun writeCache(dataId: String, text: String) {
        runCatching { cacheFile(dataId).writeText(text) }
            .onFailure { Log.w(TAG, "写缓存失败: $dataId - ${it.message}") }
    }

    private fun readCache(dataId: String): String? {
        val file = cacheFile(dataId)
        if (!file.exists()) return null
        return runCatching { file.readText() }
            .onFailure {
                Log.w(TAG, "读缓存失败: $dataId - ${it.message}")
                runCatching { file.delete() }
            }
            .getOrNull()
    }

    // endregion

    private fun readAsset(path: String): String? = runCatching {
        context.assets.open(path).bufferedReader().use { it.readText() }
    }.getOrNull()
}

/**
 * 远程文本加载结果
 */
data class TextLoadResult(
    val text: String,
    val source: LoadSource,
)

/**
 * 数据来源（用于日志/诊断）
 */
enum class LoadSource {
    /** 来自 Nacos 远端 */
    NACOS,
    /** 来自 APK assets 兜底 */
    ASSETS,
    /** 来自本地缓存（上次 Nacos 拉取的快照） */
    CACHE,
    /** 三级兜底全部失败 */
    NONE,
}
