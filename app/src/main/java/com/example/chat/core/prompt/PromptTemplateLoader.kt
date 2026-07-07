package com.example.chat.core.prompt

import android.content.Context
import android.util.Log
import com.example.chat.infra.config.ConfigKeys
import com.example.chat.infra.config.RemoteTextLoader
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt 模板加载器
 *
 * 加载策略（优先级从高到低）：
 * 1. Nacos 配置中心 dataId=[ConfigKeys.DATA_ID_PROMPTS]（远程运维下发，无需发版）
 * 2. assets/prompts/ 目录（APK 打包兜底）
 *
 * 支持两种文件格式（assets 兜底路径）：
 * 1. .json 文件 - 单个模板定义
 * 2. .jsonl 文件 - 多个模板定义（每行一个 JSON）
 *
 * Nacos 路径格式：单个 JSON 数组，元素为 [PromptTemplateDto]
 */
@Singleton
class PromptTemplateLoader @Inject constructor(
    private val context: Context,
    private val gson: Gson,
    private val remoteTextLoader: RemoteTextLoader,
) {
    companion object {
        private const val TAG = "PromptTemplateLoader"
        private const val PROMPTS_DIR = "prompts"
        private const val TEMPLATE_SUFFIX = "_template.json"
        private const val TEMPLATES_SUFFIX = "_templates.jsonl"
        private const val TOOLS_SUFFIX = "_tools.json"
    }

    /**
     * 判断是否为模板文件
     */
    private fun isTemplateFile(fileName: String): Boolean {
        return fileName.endsWith(TEMPLATE_SUFFIX) || fileName.endsWith(TEMPLATES_SUFFIX)
    }

    /**
     * 判断是否为工具定义文件
     */
    private fun isToolsFile(fileName: String): Boolean {
        return fileName.endsWith(TOOLS_SUFFIX)
    }

    // 模板缓存
    private val templateCache = mutableMapOf<String, PromptTemplate>()

    // 分类索引
    private val categoryIndex = mutableMapOf<PromptCategory, MutableList<String>>()

    /**
     * 初始化加载所有模板
     */
    suspend fun initialize(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            templateCache.clear()
            categoryIndex.clear()

            // 第一步：尝试从 Nacos 拉取（远程运维热更）
            val nacosLoaded = tryLoadFromNacos()
            if (nacosLoaded) {
                Log.i(TAG, "Loaded ${templateCache.size} prompt templates from Nacos")
                return@withContext Result.success(Unit)
            }

            // 第二步：assets 目录兜底
            val allFiles = listFilesRecursive(PROMPTS_DIR)
            if (allFiles.isEmpty()) {
                Log.w(TAG, "No prompts found in Nacos or assets/$PROMPTS_DIR")
                return@withContext Result.success(Unit)
            }

            // 加载所有模板文件（递归扫描子目录）
            allFiles.forEach { filePath ->
                val fileName = filePath.substringAfterLast("/")
                when {
                    isToolsFile(fileName) -> {
                        Log.d(TAG, "Skipping tools file: $filePath")
                    }
                    fileName.endsWith(TEMPLATE_SUFFIX) -> {
                        loadSingleTemplate(filePath)
                    }
                    fileName.endsWith(TEMPLATES_SUFFIX) -> {
                        loadMultipleTemplates(filePath)
                    }
                    else -> {
                        Log.d(TAG, "Skipping non-template file: $filePath")
                    }
                }
            }

            Log.i(TAG, "Loaded ${templateCache.size} prompt templates from assets")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize prompt templates", e)
            Result.failure(e)
        }
    }

    /**
     * 尝试从 Nacos 加载模板合集（按 category 拆分并行拉取）
     *
     * Nacos 上传格式：每个 category 一个 dataId，内容为 PromptTemplateDto 数组：
     * - chat-prompts.agent       → agent 目录下的模板数组
     * - chat-prompts.analysis    → analysis 目录下的模板数组
     * - chat-prompts.chat        → chat 目录下的模板数组（13 条）
     * - chat-prompts.scheduler   → scheduler 目录下的模板数组
     *
     * 拉取策略：4 个 category 并行拉取，全部失败时回退 assets。
     * 至少一个 category 命中即视为"部分命中"，会与 assets 兜底合并（已存在的 id 优先远端）。
     *
     * @return true 表示至少有 1 个 category 命中
     */
    private suspend fun tryLoadFromNacos(): Boolean {
        val dataIds = ConfigKeys.PROMPT_CATEGORIES.map { ConfigKeys.promptsDataId(it) }
        // 各 category 单独走 Nacos：失败时该 category 回退 assets 的对应子目录
        val assetPathFor: (String) -> String? = { dataId ->
            val category = dataId.removePrefix("${ConfigKeys.DATA_ID_PROMPTS_PREFIX}.")
            "$PROMPTS_DIR/$category"  // assets/prompts/{category}/ 由 listFilesRecursive 兜底
        }
        val results = remoteTextLoader.loadAll(dataIds, assetPathFor)
        if (results.isEmpty()) {
            Log.i(TAG, "Nacos 无任何 prompts category 命中，回退 assets")
            return false
        }

        val type = object : TypeToken<List<PromptTemplateDto>>() {}.type
        var totalLoaded = 0
        var failedCategories = 0
        results.forEach { (dataId, text) ->
            try {
                val dtos: List<PromptTemplateDto> = gson.fromJson(text, type) ?: emptyList()
                if (dtos.isEmpty()) {
                    Log.w(TAG, "$dataId 解析为空数组，跳过")
                    return@forEach
                }
                dtos.forEach { dto ->
                    val template = dto.toPromptTemplate() ?: return@forEach
                    cacheTemplate(template)
                    totalLoaded++
                }
                Log.i(TAG, "$dataId 命中：${dtos.size} 条")
            } catch (e: Exception) {
                failedCategories++
                Log.w(TAG, "$dataId 解析失败: ${e.message}")
            }
        }

        if (totalLoaded == 0) {
            Log.w(TAG, "Nacos prompts 全部 category 解析失败，回退 assets")
            return false
        }
        Log.i(TAG, "Nacos prompts 共加载 $totalLoaded 条（失败 $failedCategories 个 category）")
        return true
    }

    /**
     * 递归列出 assets 目录下所有文件的完整相对路径
     */
    private fun listFilesRecursive(dir: String): List<String> {
        val result = mutableListOf<String>()
        val items = context.assets.list(dir) ?: return result
        for (item in items) {
            val path = "$dir/$item"
            if (item.contains('.')) {
                // 有扩展名 → 文件
                result.add(path)
            } else {
                // 无扩展名 → 子目录，递归
                result.addAll(listFilesRecursive(path))
            }
        }
        return result
    }

    /**
     * 获取模板
     */
    fun getTemplate(id: String): PromptTemplate? {
        return templateCache[id]
    }

    /**
     * 获取分类下所有模板
     */
    fun getTemplatesByCategory(category: PromptCategory): List<PromptTemplate> {
        val ids = categoryIndex[category] ?: return emptyList()
        return ids.mapNotNull { templateCache[it] }
    }

    /**
     * 获取所有模板
     */
    fun getAllTemplates(): List<PromptTemplate> {
        return templateCache.values.toList()
    }

    /**
     * 重新加载模板（热更新）
     */
    suspend fun reload(): Result<Unit> {
        return initialize()
    }

    /**
     * 仅重试 Nacos 通道（不重置现有 templates）
     *
     * 用于修复"initialize 早于 ConfigManager 完成"导致的时序问题：
     * - 第一次 initialize 时 NacosConfig 尚未注入，prompts 走 assets
     * - ConfigManager 完成后调本方法，重新走 Nacos，覆盖现有 templates
     *
     * 设计：不 clear 现有 templates，Nacos 命中的相同 id 会通过 cacheTemplate 直接覆盖
     *       categoryIndex 不会膨胀（见 cacheTemplate 内 isNew 判断）
     *
     * @return true 表示 Nacos 至少有一个 category 命中
     */
    suspend fun retryLoadFromNacosOnly(): Boolean {
        val hit = tryLoadFromNacos()
        if (hit) {
            Log.i(TAG, "Nacos 重新加载完成：当前 ${templateCache.size} 个模板")
        }
        return hit
    }

    /**
     * 加载单个模板文件
     * @param filePath 完整相对路径，如 "prompts/chat/chat_system_template.json"
     */
    private fun loadSingleTemplate(filePath: String) {
        val fileName = filePath.substringAfterLast("/")

        // 跳过工具定义文件
        if (isToolsFile(fileName)) {
            Log.d(TAG, "Skipping tools file: $filePath")
            return
        }

        // 只处理模板文件
        if (!isTemplateFile(fileName)) {
            Log.d(TAG, "Skipping non-template file: $filePath")
            return
        }

        try {
            val json = context.assets.open(filePath).bufferedReader().use { it.readText() }
            val template = parseTemplate(json)

            if (template != null) {
                cacheTemplate(template)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load template: $filePath", e)
        }
    }

    /**
     * 加载多个模板文件
     * @param filePath 完整相对路径，如 "prompts/chat/chat_templates.jsonl"
     */
    private fun loadMultipleTemplates(filePath: String) {
        try {
            context.assets.open(filePath).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.isNotBlank()) {
                        val template = parseTemplate(line)
                        if (template != null) {
                            cacheTemplate(template)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load templates: $filePath", e)
        }
    }

    /**
     * 解析模板 JSON
     */
    private fun parseTemplate(json: String): PromptTemplate? {
        return try {
            val dto = gson.fromJson(json, PromptTemplateDto::class.java)
            dto.toPromptTemplate()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse template json: ${json.take(100)}", e)
            null
        }
    }

    /**
     * 缓存模板
     */
    private fun cacheTemplate(template: PromptTemplate) {
        // 验证模板
        val validation = template.validate()
        if (!validation.isValid) {
            Log.w(TAG, "Template ${template.id} validation failed: ${validation.errors}")
            return
        }
        Log.d(TAG, "Template ${template.id} validation passed")

        // 检查是否已废弃
        if (template.metadata.deprecated) {
            Log.w(TAG, "Template ${template.id} is deprecated: ${template.metadata.deprecatedMessage}")
        }

        // 区分新增 vs 更新：只有新增时才追加到 categoryIndex，避免 retry 路径下分类索引膨胀
        val isNew = !templateCache.containsKey(template.id)

        // 缓存模板（远端 version 优先于现有，相同 id 直接覆盖）
        templateCache[template.id] = template

        // 更新分类索引（仅新增时追加）
        if (isNew) {
            categoryIndex.getOrPut(template.category) { mutableListOf() }.add(template.id)
        }
    }

    /**
     * 检查模板是否存在
     */
    fun hasTemplate(id: String): Boolean {
        return templateCache.containsKey(id)
    }

    /**
     * 获取模板统计信息
     */
    fun getStats(): TemplateStats {
        return TemplateStats(
            totalTemplates = templateCache.size,
            categoryCounts = categoryIndex.mapValues { it.value.size },
            deprecatedCount = templateCache.values.count { it.metadata.deprecated }
        )
    }
}

/**
 * 模板 DTO（用于 JSON 解析）
 */
data class PromptTemplateDto(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("description") val description: String = "",
    @SerializedName("category") val category: String?,
    @SerializedName("version") val version: String = "1.0.0",
    @SerializedName("template") val template: String,
    @SerializedName("variables") val variables: List<PromptVariableDto> = emptyList(),
    @SerializedName("metadata") val metadata: PromptMetadataDto? = null
) {
    fun toPromptTemplate(): PromptTemplate? {
        // 验证必要字段（category 可能为 null）
        if (id.isBlank() || category.isNullOrBlank()) {
            android.util.Log.w("PromptTemplateLoader", "DIAG: toPromptTemplate rejected - id='$id', category='$category'")
            return null
        }

        // category 已经通过上面的检查是非空的
        val categoryValue: String = category!!

        val resolvedCategory = try {
            PromptCategory.valueOf(categoryValue.uppercase())
        } catch (e: IllegalArgumentException) {
            // category 值不在枚举范围内
            android.util.Log.w("PromptTemplateLoader", "DIAG: toPromptTemplate rejected - unknown category '$categoryValue'")
            null
        }

        if (resolvedCategory == null) {
            return null
        }

        return try {
            PromptTemplate(
                id = id,
                name = name,
                description = description,
                category = resolvedCategory,
                version = version,
                template = template,
                variables = variables.map { it.toPromptVariable() },
                metadata = metadata?.toPromptMetadata() ?: PromptMetadata()
            )
        } catch (e: Exception) {
            android.util.Log.w("PromptTemplateLoader", "DIAG: toPromptTemplate failed at PromptTemplate construction: ${e.message}", e)
            null
        }
    }
}

data class PromptVariableDto(
    @SerializedName("name") val name: String,
    @SerializedName("type") val type: String = "STRING",
    @SerializedName("required") val required: Boolean = true,
    @SerializedName("defaultValue") val defaultValue: String? = null,
    @SerializedName("description") val description: String = ""
) {
    fun toPromptVariable(): PromptVariable {
        return PromptVariable(
            name = name,
            type = VariableType.valueOf(type.uppercase()),
            required = required,
            defaultValue = defaultValue,
            description = description
        )
    }
}

data class PromptMetadataDto(
    @SerializedName("author") val author: String = "",
    @SerializedName("createdAt") val createdAt: Long? = null,
    @SerializedName("updatedAt") val updatedAt: Long? = null,
    @SerializedName("tags") val tags: List<String> = emptyList(),
    @SerializedName("deprecated") val deprecated: Boolean = false,
    @SerializedName("deprecatedMessage") val deprecatedMessage: String? = null
) {
    fun toPromptMetadata(): PromptMetadata {
        val now = System.currentTimeMillis()
        return PromptMetadata(
            author = author,
            createdAt = createdAt ?: now,
            updatedAt = updatedAt ?: now,
            tags = tags,
            deprecated = deprecated,
            deprecatedMessage = deprecatedMessage
        )
    }
}

/**
 * 模板统计信息
 */
data class TemplateStats(
    val totalTemplates: Int,
    val categoryCounts: Map<PromptCategory, Int>,
    val deprecatedCount: Int
)
