package com.example.chat.core.role

import android.content.Context
import android.util.Log
import com.example.chat.infra.config.ConfigKeys
import com.example.chat.infra.config.RemoteTextLoader
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * 模型上下文窗口映射表
 *
 * 配置数据加载策略（优先级从高到低）：
 * 1. Nacos 配置中心 dataId=[ConfigKeys.DATA_ID_MODELS]（远程运维下发）
 * 2. assets/model_context_window/ 目录（APK 打包兜底）
 *    - index.json：providerFallback（Provider 级兜底值）
 *    - {provider}/models.json：各厂商子目录下的扁平 modelId → contextWindow 映射
 *
 * 四级查找策略（优先级从高到低）：
 * 1. 用户自定义覆盖 — 用户手动配置，优先级最高
 * 2. 精确匹配 — 从 JSON 加载的已知模型 ID 映射
 * 3. 部分匹配 — modelId 包含已知 key（处理版本后缀）
 * 4. Provider 兜底 — 按 provider 提供合理默认值
 * 5. 全局兜底 — 8192（保守策略，对未知模型假定小窗口更安全）
 *
 * Nacos 上传格式：
 * ```
 * {
 *   "exactMap": { "gpt-4o": 128000, "claude-sonnet-4-6": 200000, ... },
 *   "providerFallback": { "openai": 128000, "anthropic": 200000, ... }
 * }
 * ```
 *
 * 更新模型信息只需修改 Nacos 配置或 assets JSON 文件，无需改代码重新编译。
 */
object ModelContextWindowMap {

    private const val TAG = "ModelContextWindowMap"
    private const val CONFIG_DIR = "model_context_window"
    private const val INDEX_FILE = "index.json"
    private const val MODELS_FILE = "models.json"

    /** 全局兜底：对未知模型假定小窗口更安全，溢出由错误重试兜底 */
    private const val GLOBAL_FALLBACK = 8_192

    /** 用户自定义覆盖（最高优先级，从 SharedPreferences 持久化读取） */
    private val userOverrides = mutableMapOf<String, Int>()

    /** 精确匹配：modelId → 上下文窗口 token 数（从 JSON 加载） */
    private var exactMap: Map<String, Int> = emptyMap()

    /** Provider 级兜底（从 JSON 加载） */
    private var providerFallback: Map<String, Int> = emptyMap()

    /** 推理模型集合：modelId → 是否为推理模型（从 JSON 加载 + 关键字兜底） */
    private var thinkingModels: Set<String> = emptySet()

    /** 是否已从 assets 加载过配置 */
    @Volatile
    private var loaded = false

    /** 注入的 RemoteTextLoader（在 Application 启动时由 ConfigManager 初始化后回调） */
    @Volatile
    private var remoteTextLoader: RemoteTextLoader? = null

    /**
     * 由 ChatApplication 在启动时调用：仅注入 RemoteTextLoader 引用，并触发一次加载
     *
     * 时序说明：
     * 1. ChatApplication.onCreate 调用本方法（此时 ConfigManager 尚未初始化，
     *    RemoteTextLoader 未注入 Nacos 连接信息，会自动回退到 assets）
     * 2. AppInitializer.initialize 完成 ConfigManager 初始化后，调用 [retryLoad]
     *    重新走 Nacos 通道拿远端配置
     *
     * 该方法幂等：可多次调用，只有第一次会执行实际加载。
     */
    fun init(context: Context, loader: RemoteTextLoader) {
        remoteTextLoader = loader
        if (!loaded) {
            loadFromAssets(context)
        }
    }

    /**
     * 兼容旧调用：仅传 context 时回退到 assets 路径（不拉 Nacos）
     */
    fun loadFromAssets(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return

            try {
                val loadedExactMap = mutableMapOf<String, Int>()
                val loadedProviderFallback = mutableMapOf<String, Int>()
                val loadedThinkingModels = mutableSetOf<String>()

                // 1. 尝试 Nacos 远端配置
                val nacosLoaded = tryLoadFromNacos(loadedExactMap, loadedProviderFallback, loadedThinkingModels)
                if (nacosLoaded) {
                    exactMap = loadedExactMap
                    providerFallback = loadedProviderFallback
                    thinkingModels = loadedThinkingModels
                    loaded = true
                    Log.i(TAG, "Nacos 配置加载完成：${loadedExactMap.size} 个模型，${loadedProviderFallback.size} 个 Provider 兜底，${loadedThinkingModels.size} 个推理模型")
                    return
                }

                // 2. assets 兜底
                loadFromAssetsFallback(context, loadedExactMap, loadedProviderFallback, loadedThinkingModels)

                exactMap = loadedExactMap
                providerFallback = loadedProviderFallback
                thinkingModels = loadedThinkingModels
                loaded = true
                Log.i(TAG, "assets 配置加载完成：${loadedExactMap.size} 个模型，${loadedProviderFallback.size} 个 Provider 兜底，${loadedThinkingModels.size} 个推理模型")
            } catch (e: Exception) {
                Log.e(TAG, "加载配置失败", e)
            }
        }
    }

    /**
     * 重新走 Nacos 通道拉取（用于 ConfigManager 初始化完成后触发）
     *
     * 如果 Nacos 拉取成功或解析成功，覆盖现有 maps；否则保持原状。
     * 总是重新尝试 Nacos（无论之前是否从 assets 加载过），便于"远端配置生效"。
     */
    fun retryLoad() {
        synchronized(this) {
            val loader = remoteTextLoader ?: return
            val newExact = mutableMapOf<String, Int>()
            val newFallback = mutableMapOf<String, Int>()
            val newThinkingModels = mutableSetOf<String>()
            if (tryLoadFromNacos(newExact, newFallback, newThinkingModels)) {
                exactMap = newExact
                providerFallback = newFallback
                thinkingModels = newThinkingModels
                loaded = true
                Log.i(TAG, "Nacos 重新加载完成：${newExact.size} 个模型，${newFallback.size} 个 Provider 兜底，${newThinkingModels.size} 个推理模型")
            }
        }
    }

    /**
     * 尝试从 Nacos 拉取模型元数据，命中且解析成功时填充到 outMap/outFallback 并返回 true
     *
     * Nacos 上传格式：按 provider 拆分 + 1 个 index：
     * - chat-models.index          → { "providerFallback": { "openai": 128000, ... } }
     * - chat-models.openai         → { "gpt-4o": 128000, "gpt-4.1": 1000000, ... }
     * - chat-models.anthropic      → { "claude-*-*-*": 200000, ... }
     * - chat-models.{provider}     → 各 provider 的扁平 modelId → contextWindow
     *
     * 16 + 1 个 dataId 并行拉取，缺失的 provider 自动回退 assets 对应子目录的 models.json。
     */
    private fun tryLoadFromNacos(
        outMap: MutableMap<String, Int>,
        outFallback: MutableMap<String, Int>,
        outThinkingModels: MutableSet<String>,
    ): Boolean {
        val loader = remoteTextLoader ?: return false
        val results = runBlocking {
            loader.loadAll(
                dataIds = ConfigKeys.ALL_MODELS_DATA_IDS,
                assetPathFor = { dataId ->
                    if (dataId == ConfigKeys.DATA_ID_MODELS_INDEX) {
                        "$CONFIG_DIR/$INDEX_FILE"
                    } else {
                        val provider = dataId.removePrefix("${ConfigKeys.DATA_ID_MODELS_PREFIX}.")
                        "$CONFIG_DIR/$provider/$MODELS_FILE"
                    }
                },
            )
        }
        if (results.isEmpty()) {
            Log.i(TAG, "Nacos 无任何 models 配置命中，回退 assets")
            return false
        }

        var hasData = false
        results.forEach { (dataId, text) ->
            try {
                val obj = JSONObject(text)
                if (dataId == ConfigKeys.DATA_ID_MODELS_INDEX) {
                    // index：取 providerFallback + thinkingModels
                    val fallbackObj = obj.optJSONObject("providerFallback")
                    if (fallbackObj != null) {
                        for (key in fallbackObj.keys()) {
                            outFallback[key] = fallbackObj.getInt(key)
                        }
                    }
                    val thinkingArr = obj.optJSONArray("thinkingModels")
                    if (thinkingArr != null) {
                        for (i in 0 until thinkingArr.length()) {
                            outThinkingModels.add(thinkingArr.getString(i))
                        }
                    }
                } else {
                    // provider：扁平 modelId → contextWindow
                    for (key in obj.keys()) {
                        outMap[key] = obj.getInt(key)
                    }
                }
                hasData = true
            } catch (e: Exception) {
                Log.w(TAG, "$dataId 解析失败: ${e.message}")
            }
        }

        return hasData
    }

    /**
     * 从 assets 目录扫描加载模型元数据（兜底路径）
     */
    private fun loadFromAssetsFallback(
        context: Context,
        outMap: MutableMap<String, Int>,
        outFallback: MutableMap<String, Int>,
        outThinkingModels: MutableSet<String>,
    ) {
        // 1. 加载 index.json（providerFallback + thinkingModels）
        val indexJson = readAssetJson(context, "$CONFIG_DIR/$INDEX_FILE")
        if (indexJson != null) {
            val fallbackObj = indexJson.optJSONObject("providerFallback")
            if (fallbackObj != null) {
                for (key in fallbackObj.keys()) {
                    outFallback[key] = fallbackObj.getInt(key)
                }
            }
            val thinkingArr = indexJson.optJSONArray("thinkingModels")
            if (thinkingArr != null) {
                for (i in 0 until thinkingArr.length()) {
                    outThinkingModels.add(thinkingArr.getString(i))
                }
            }
        }

        // 2. 扫描 CONFIG_DIR 下的所有子目录，加载 {provider}/models.json
        val subDirs = context.assets.list(CONFIG_DIR) ?: emptyArray()
        for (subDir in subDirs) {
            // assets.list 会把同级的 index.json 这类文件也列出来，这里只处理子目录
            if (subDir.endsWith(".json")) continue
            val modelsJson = readAssetJson(context, "$CONFIG_DIR/$subDir/$MODELS_FILE")
            if (modelsJson != null) {
                for (modelId in modelsJson.keys()) {
                    outMap[modelId] = modelsJson.getInt(modelId)
                }
            }
        }
    }

    /**
     * 读取 assets 下的 JSON 文件
     */
    private fun readAssetJson(context: Context, path: String): JSONObject? {
        return try {
            val json = context.assets.open(path).bufferedReader().use { it.readText() }
            JSONObject(json)
        } catch (e: Exception) {
            Log.w(TAG, "读取配置文件失败: $path", e)
            null
        }
    }

    /**
     * 获取模型的上下文窗口大小
     *
     * @param modelId 模型 ID（如 "gpt-4o"、"deepseek-chat"）
     * @param provider 提供商（如 "openai"、"deepseek"）
     * @return 上下文窗口 token 数
     */
    fun getContextWindow(modelId: String, provider: String): Int {
        // 1. 用户自定义覆盖
        userOverrides[modelId]?.let { return it }

        // 2. 精确匹配
        exactMap[modelId]?.let { return it }

        // 3. 部分匹配（处理版本后缀如 gpt-4o-2024-05-13、doubao-pro-32k-240615）
        for ((key, value) in exactMap) {
            if (modelId.startsWith(key) || modelId.contains(key)) return value
        }

        // 4. Provider 兜底
        providerFallback[provider]?.let { return it }

        // 5. 全局兜底
        return GLOBAL_FALLBACK
    }

    /**
     * 设置用户自定义覆盖
     */
    fun setUserOverride(modelId: String, contextWindow: Int) {
        userOverrides[modelId] = contextWindow
    }

    /**
     * 移除用户自定义覆盖
     */
    fun removeUserOverride(modelId: String) {
        userOverrides.remove(modelId)
    }

    /**
     * 获取当前所有用户自定义覆盖（用于持久化）
     */
    fun getUserOverrides(): Map<String, Int> = userOverrides.toMap()

    /**
     * 批量加载用户自定义覆盖（从持久化存储恢复）
     */
    fun loadUserOverrides(overrides: Map<String, Int>) {
        userOverrides.clear()
        userOverrides.putAll(overrides)
    }

    /**
     * 判断模型是否为推理模型（输出中包含 thinking/reasoning token）
     *
     * 查找策略（优先级从高到低）：
     * 1. 精确匹配 — thinkingModels 集合中的 modelId
     * 2. 部分匹配 — modelId 包含已知推理模型关键字
     *
     * 兜底关键字：MiniMax-M1、MiniMax-M3、deepseek-reasoner、deepseek-r1、qwq、qwen3、
     *            QwQ、Qwen3 等（不区分大小写匹配）
     *
     * @param modelId 模型 ID（如 "MiniMax-M1"、"deepseek-reasoner"）
     * @param provider 提供商（如 "minimax"、"deepseek"）
     * @return 是否为推理模型
     */
    fun isThinkingModel(modelId: String, provider: String): Boolean {
        // 1. 精确匹配
        if (modelId in thinkingModels) return true

        // 2. 部分匹配（thinkingModels 集合中的 key 是 modelId 的子串）
        for (known in thinkingModels) {
            if (modelId.contains(known, ignoreCase = true)) return true
        }

        // 3. 关键字兜底（覆盖未在配置中声明但已知是推理模型的情况）
        val lower = modelId.lowercase()
        return lower.contains("minimax-m1") ||
               lower.contains("minimax-m3") ||
               lower.contains("deepseek-reasoner") ||
               lower.contains("deepseek-r1") ||
               lower.contains("qwq") ||
               lower.contains("qwen3") ||
               lower.contains("o1-mini") ||
               lower.contains("o1-preview") ||
               lower.contains("o3-mini") ||
               lower.contains("o3") ||
               lower.contains("claude-opus-4") ||
               lower.contains("claude-sonnet-4") ||
               lower.contains("gemini-2.5-pro") ||
               lower.contains("gemini-2.5-flash")
    }
}
