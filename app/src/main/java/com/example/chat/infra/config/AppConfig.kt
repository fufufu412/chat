package com.example.chat.infra.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 应用配置数据类（类似 Spring Boot yaml 配置结构）
 *
 * 从 assets/config.yaml 读取默认值，Nacos 配置中心可动态覆盖
 *
 * 字段命名约定：
 * yaml 文件保持 Spring Boot 风格的 kebab-case，Kotlin 字段为 camelCase，
 * 通过 @SerialName 显式映射，避免 kotlinx-serialization 默认严格匹配导致解析失败。
 */
@Serializable
data class AppConfig(
    val nacos: NacosConfig = NacosConfig(),
    val minio: MinioConfig = MinioConfig(),
    val chat: ChatConfig = ChatConfig()
)

/**
 * Nacos 配置中心连接配置
 */
@Serializable
data class NacosConfig(
    @SerialName("server-addr") val serverAddr: String = "39.106.125.131:8848",
    val namespace: String = "public",
    val group: String = "DEFAULT_GROUP",
    @SerialName("data-id") val dataId: String = "chat-app"
)

/**
 * MinIO 对象存储配置
 */
@Serializable
data class MinioConfig(
    val endpoint: String = "http://39.106.125.131:9000",
    @SerialName("access-key") val accessKey: String = "minioadmin",
    @SerialName("secret-key") val secretKey: String = "minioadmin123",
    @SerialName("bucket-name") val bucketName: String = "chat"
)

/**
 * 聊天 UI 相关配置
 */
@Serializable
data class ChatConfig(
    @SerialName("sentence-split") val sentenceSplit: SentenceSplitConfig = SentenceSplitConfig()
)

/**
 * Bot 回复分句配置（影响 [com.example.chat.core.chat.SentenceSplitter] 行为）。
 *
 * 字段为字符串：每个字符独立判定。分号 `；` / 省略号 `…` 默认不在 [terminators]，
 * 与原始硬编码行为一致。要恢复任何字符的拆分作用，把它加进 yaml 里即可。
 */
@Serializable
data class SentenceSplitConfig(
    /** 句末标点：遇到这些字符时切下一句 */
    val terminators: String = "。！？.!?",
    /** 句末标点之后允许吸入当前句的右侧标点（中英引号 / 括号） */
    @SerialName("closing-punct") val closingPunct: String = "\"'”’」』)）]】》"
)
