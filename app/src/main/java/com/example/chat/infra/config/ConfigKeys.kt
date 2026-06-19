package com.example.chat.infra.config

/**
 * Nacos 配置中心 dataId 常量集中管理
 *
 * 命名规范：chat-{模块名}
 * - chat-app       整体应用配置（Nacos/MinIO 连接信息）
 * - chat-prompts   Prompt 模板合集（单个 JSON 数组）
 * - chat-models    模型元数据（context window 等）
 *
 * 维护方式：见 README.md "配置管理 / Nacos 同步" 章节
 */
object ConfigKeys {
    /** Nacos 命名空间（"public" 等价空串，由 ConfigManager 内部处理） */
    const val NACOS_NAMESPACE_PUBLIC = "public"

    /** Nacos 默认分组 */
    const val NACOS_GROUP = "DEFAULT_GROUP"

    /** 整体应用配置（MinIO/Nacos 连接信息） */
    const val DATA_ID_APP_CONFIG = "chat-app"

    /** Prompt 模板合集：内容为 PromptTemplateDto 数组的 JSON 文本 */
    const val DATA_ID_PROMPTS = "chat-prompts"

    /** 模型元数据：内容为 { exactMap, providerFallback } 的 JSON 文本 */
    const val DATA_ID_MODELS = "chat-models"
}
