package com.example.chat.core.role

import android.content.Context
import android.util.Log
import org.json.JSONObject

/**
 * 模型上下文窗口映射表
 *
 * 配置数据从 assets/model_context_window/ 目录加载：
 * - index.json：providerFallback（Provider 级兜底值）
 * - {provider}/models.json：各厂商子目录下的扁平 modelId → contextWindow 映射
 *
 * 四级查找策略（优先级从高到低）：
 * 1. 用户自定义覆盖 — 用户手动配置，优先级最高
 * 2. 精确匹配 — 从 JSON 加载的已知模型 ID 映射
 * 3. 部分匹配 — modelId 包含已知 key（处理版本后缀）
 * 4. Provider 兜底 — 按 provider 提供合理默认值
 * 5. 全局兜底 — 8192（保守策略，对未知模型假定小窗口更安全）
 *
 * 更新模型信息只需修改 assets 下的 JSON 文件，无需改代码重新编译。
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

    /** 是否已从 assets 加载过配置 */
    @Volatile
    private var loaded = false

    /**
     * 从 assets 加载配置（应在 Application.onCreate 中调用）
     *
     * 加载策略：
     * 1. 读取 index.json 获取 providerFallback
     * 2. 扫描 CONFIG_DIR 下的所有子目录，加载每个子目录的 models.json
     * 3. 单个文件读取失败不影响其他文件
     * 4. 加载失败时使用空 Map + 全局兜底
     */
    fun loadFromAssets(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return

            try {
                val loadedExactMap = mutableMapOf<String, Int>()
                val loadedProviderFallback = mutableMapOf<String, Int>()

                // 1. 加载 index.json（providerFallback）
                val indexJson = readAssetJson(context, "$CONFIG_DIR/$INDEX_FILE")
                if (indexJson != null) {
                    val fallbackObj = indexJson.optJSONObject("providerFallback")
                    if (fallbackObj != null) {
                        for (key in fallbackObj.keys()) {
                            loadedProviderFallback[key] = fallbackObj.getInt(key)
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
                            loadedExactMap[modelId] = modelsJson.getInt(modelId)
                        }
                    }
                }

                exactMap = loadedExactMap
                providerFallback = loadedProviderFallback
                loaded = true
                Log.i(TAG, "配置加载完成：${loadedExactMap.size} 个模型，${loadedProviderFallback.size} 个 Provider 兜底")
            } catch (e: Exception) {
                Log.e(TAG, "加载配置失败", e)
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
}
