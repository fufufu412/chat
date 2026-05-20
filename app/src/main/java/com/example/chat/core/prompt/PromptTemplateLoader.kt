package com.example.chat.core.prompt

import android.content.Context
import android.util.Log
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
 * 从 assets/prompts/ 目录加载模板文件
 * 支持两种格式：
 * 1. .json 文件 - 单个模板定义
 * 2. .jsonl 文件 - 多个模板定义（每行一个 JSON）
 */
@Singleton
class PromptTemplateLoader @Inject constructor(
    private val context: Context,
    private val gson: Gson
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

            val assets = context.assets.list(PROMPTS_DIR)
            if (assets == null || assets.isEmpty()) {
                Log.w(TAG, "No prompts directory found in assets")
                return@withContext Result.success(Unit)
            }

            // 加载所有模板文件
            assets.forEach { fileName ->
                when {
                    isToolsFile(fileName) -> {
                        Log.d(TAG, "Skipping tools file: $fileName")
                    }
                    fileName.endsWith(TEMPLATE_SUFFIX) -> {
                        loadSingleTemplate(fileName)
                    }
                    fileName.endsWith(TEMPLATES_SUFFIX) -> {
                        loadMultipleTemplates(fileName)
                    }
                    else -> {
                        Log.d(TAG, "Skipping non-template file: $fileName")
                    }
                }
            }

            Log.i(TAG, "Loaded ${templateCache.size} prompt templates")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize prompt templates", e)
            Result.failure(e)
        }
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
     * 加载单个模板文件
     */
    private fun loadSingleTemplate(fileName: String) {
        // 跳过工具定义文件
        if (isToolsFile(fileName)) {
            Log.d(TAG, "Skipping tools file: $fileName")
            return
        }

        // 只处理模板文件
        if (!isTemplateFile(fileName)) {
            Log.d(TAG, "Skipping non-template file: $fileName")
            return
        }

        try {
            val filePath = "$PROMPTS_DIR/$fileName"
            val json = context.assets.open(filePath).bufferedReader().use { it.readText() }
            val template = parseTemplate(json)

            if (template != null) {
                cacheTemplate(template)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load template: $fileName", e)
        }
    }

    /**
     * 加载多个模板文件
     */
    private fun loadMultipleTemplates(fileName: String) {
        try {
            val filePath = "$PROMPTS_DIR/$fileName"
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
            Log.e(TAG, "Failed to load templates: $fileName", e)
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

        // 缓存模板
        templateCache[template.id] = template

        // 更新分类索引
        categoryIndex.getOrPut(template.category) { mutableListOf() }.add(template.id)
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
            return null
        }

        // category 已经通过上面的检查是非空的
        val categoryValue: String = category!!

        val resolvedCategory = try {
            PromptCategory.valueOf(categoryValue.uppercase())
        } catch (e: IllegalArgumentException) {
            // category 值不在枚举范围内
            null
        }

        if (resolvedCategory == null) {
            return null
        }

        return PromptTemplate(
            id = id,
            name = name,
            description = description,
            category = resolvedCategory,
            version = version,
            template = template,
            variables = variables.map { it.toPromptVariable() },
            metadata = metadata?.toPromptMetadata() ?: PromptMetadata()
        )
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
