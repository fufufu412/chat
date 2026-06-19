package com.example.chat.infra.config

import kotlinx.serialization.Serializable

/**
 * 应用配置数据类（类似 Spring Boot yaml 配置结构）
 *
 * 从 assets/config.yaml 读取默认值，Nacos 配置中心可动态覆盖
 */
@Serializable
data class AppConfig(
    val nacos: NacosConfig = NacosConfig(),
    val minio: MinioConfig = MinioConfig()
)

/**
 * Nacos 配置中心连接配置
 */
@Serializable
data class NacosConfig(
    val serverAddr: String = "39.106.125.131:8848",
    val namespace: String = "public",
    val group: String = "DEFAULT_GROUP",
    val dataId: String = "chat-app"
)

/**
 * MinIO 对象存储配置
 */
@Serializable
data class MinioConfig(
    val endpoint: String = "http://39.106.125.131:9000",
    val accessKey: String = "minioadmin",
    val secretKey: String = "minioadmin123",
    val bucketName: String = "moments"
)
