package com.example.chat.infra.llm

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 全局共享的 OkHttpClient 单例
 *
 * 所有 LLM Provider 复用同一个连接池，避免重复创建 TCP 连接和 TLS 握手。
 * - 连接池：最多 8 个空闲连接，存活 2 分钟
 * - connectTimeout: 30s
 * - readTimeout: 120s
 * - writeTimeout: 60s
 */
object SharedHttpClient {

    val instance: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}
