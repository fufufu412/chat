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
     * - callTimeout: 整体调用超时，略小于协程级 SubAgent 超时（180s）以便 OkHttp 先行清理
     * - readTimeout: LLM 处理大上下文（如 webSearch 结果）可能需要较长时间
     * - 协程取消时 OkHttp call 会被同步取消（见 DefaultLLMConnector）
     */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(connectionPool)
            // 整体调用超时（包含所有阶段）- 略小于协程级 180s 超时
            .callTimeout(150, TimeUnit.SECONDS)
            // 连接超时
            .connectTimeout(60, TimeUnit.SECONDS)
            // 读取超时 - LLM 大上下文场景需要充足时间
            .readTimeout(120, TimeUnit.SECONDS)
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
