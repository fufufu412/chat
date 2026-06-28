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
    val emqx: EmqxConfig = EmqxConfig()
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
 * EMQX MQTT 消息服务配置
 */
@Serializable
data class EmqxConfig(
    @SerialName("server-addr") val serverAddr: String = "39.106.125.131",
    val port: Int = 1883,
    @SerialName("websocket-port") val websocketPort: Int = 8083,
    @SerialName("use-websocket") val useWebsocket: Boolean = true,
    @SerialName("client-id") val clientId: String = "chat-app-android",
    val username: String = "mobile",
    val password: String = "12345678",
    @SerialName("auto-connect") val autoConnect: Boolean = false,
    @SerialName("default-topics") val defaultTopics: List<String> = listOf(
        "chatapp/users/testuser/notification",
        "chatapp/users/testuser/command",
        "chatapp/users/testuser/event",
        "chatapp/users/testuser/permission",
    ),
)
