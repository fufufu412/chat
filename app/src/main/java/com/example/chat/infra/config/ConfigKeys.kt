package com.example.chat.infra.config

/**
 * Nacos 配置中心 dataId 常量集中管理
 *
 * 命名规范：chat-{模块名}.{子分类}
 * - chat-app                            整体应用配置
 * - chat-prompts.{category}             Prompt 模板合集（按类别拆开，便于 Nacos 端单类别编辑）
 * - chat-models.index                   模型元数据 index（providerFallback）
 * - chat-models.{provider}              各 provider 的 modelId → contextWindow 映射
 *
 * 维护方式：见 docs/CONFIG_LAYER.md "配置管理 / Nacos 同步" 章节
 */
object ConfigKeys {
    /** Nacos 命名空间（"public" 等价空串，由 ConfigManager 内部处理） */
    const val NACOS_NAMESPACE_PUBLIC = "public"

    /** Nacos 默认分组 */
    const val NACOS_GROUP = "DEFAULT_GROUP"

    /** 整体应用配置（MinIO/Nacos 连接信息） */
    const val DATA_ID_APP_CONFIG = "chat-app"

    // ============ Prompts（按 category 拆） ============

    /** Prompts dataId 前缀 */
    const val DATA_ID_PROMPTS_PREFIX = "chat-prompts"

    /**
     * Prompt 分类列表（与 assets/prompts/ 下含 _template.json 的子目录对应）
     *
     * memory 子目录下的 .md 文件由 MemoryAgent 独立加载（不走 PromptTemplateLoader），
     * 不在本列表中；本列表只覆盖 PromptTemplateLoader 处理的 _template.json。
     */
    val PROMPT_CATEGORIES: List<String> = listOf(
        "agent",      // ReAct 引擎的 system prompt 拆层（工作方式 / 当前环境等）
        "analysis",   // 情感分析 / 图片增强
        "response",   // 响应润色 / 表情包 / fast_finish
        "scheduler",  // 行程调度
    )

    /** 构造 Prompts dataId */
    fun promptsDataId(category: String): String = "$DATA_ID_PROMPTS_PREFIX.$category"

    // ============ Models（按 provider 拆 + 1 个 index） ============

    /** Models dataId 前缀 */
    const val DATA_ID_MODELS_PREFIX = "chat-models"

    /** Models index dataId（提供 providerFallback 兜底） */
    const val DATA_ID_MODELS_INDEX = "chat-models.index"

    /**
     * 模型 provider 列表（与 assets/model_context_window/ 下的子目录对应）
     *
     * 每个 provider 对应一个 Nacos dataId，内容为扁平 modelId → contextWindow 映射。
     */
    val MODEL_PROVIDERS: List<String> = listOf(
        "anthropic",
        "baichuan",
        "deepseek",
        "doubao",
        "local",
        "minimax",
        "moonshot",
        "openai",
        "qwen",
        "siliconflow",
        "spark",
        "stepfun",
        "xiaomi",
        "yi",
        "zhipu",
    )

    /** 构造 Models dataId（provider 名） */
    fun modelsDataId(provider: String): String = "$DATA_ID_MODELS_PREFIX.$provider"

    /** 所有 Models dataId 列表（含 index + 全部 provider） */
    val ALL_MODELS_DATA_IDS: List<String> = listOf(DATA_ID_MODELS_INDEX) +
        MODEL_PROVIDERS.map { modelsDataId(it) }
}
