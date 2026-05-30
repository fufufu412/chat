package com.example.chat.infra.llm

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object SharedHttpClient {

    private val connectionPool = ConnectionPool(10, 3, TimeUnit.MINUTES)

    /**
     * 共享 OkHttpClient 实例
     *
     * 超时配置原则：
     * - callTimeout: 整体调用超时（包含连接、请求、响应），应略大于业务层超时
     * - 业务层 withTimeout 通常为 30s，这里设为 60s 作为安全边界
     * - 这样当业务层超时取消时，OkHttp 也能自动清理超时连接
     */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(connectionPool)
            // 整体调用超时（包含所有阶段）- 略大于业务层 30s 超时
            .callTimeout(60, TimeUnit.SECONDS)
            // 连接超时
            .connectTimeout(30, TimeUnit.SECONDS)
            // 读取超时（单个读取操作）
            .readTimeout(60, TimeUnit.SECONDS)
            // 写入超时
            .writeTimeout(30, TimeUnit.SECONDS)
            // 失败时重试
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * 清理连接池中所有空闲连接
     *
     * 当用户切换 API provider/baseUrl 时调用，
     * 立即释放旧地址的空闲连接，避免无效连接占用池容量。
     */
    fun evictAll() {
        connectionPool.evictAll()
    }
}
