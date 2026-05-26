package com.example.chat.infra.llm

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object SharedHttpClient {

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // 连接池：最多 10 个空闲连接，保持 3 分钟
            .connectionPool(ConnectionPool(10, 3, TimeUnit.MINUTES))
            // 连接超时
            .connectTimeout(30, TimeUnit.SECONDS)
            // 读取超时（LLM 响应可能较慢）
            .readTimeout(120, TimeUnit.SECONDS)
            // 写入超时
            .writeTimeout(30, TimeUnit.SECONDS)
            // 失败时重试
            .retryOnConnectionFailure(true)
            .build()
    }
}
