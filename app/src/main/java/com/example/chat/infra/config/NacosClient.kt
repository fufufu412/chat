package com.example.chat.infra.config

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NacosClient"
private const val NACOS_TIMEOUT_SECONDS = 5L

/**
 * Nacos OpenAPI v1 客户端（极简封装）
 *
 * 端点：GET http://{serverAddr}/nacos/v1/cs/configs?dataId=&group=&tenant=
 * - 200：响应体即为配置内容
 * - 404：配置不存在（远端无该 dataId）
 * - 其它：视为远端故障
 *
 * 不使用 nacos-client SDK：
 * - 该 SDK 启动时通过 log4j2 ServiceLoader 触发 LambdaMetafactory.metafactory，
 *   Android 无此方法导致 getConfig 异常被静默吞掉返回 null
 *
 * 状态码语义通过 sealed class [FetchResult] 暴露，由调用方决定如何 fallback。
 */
@Singleton
class NacosClient @Inject constructor() {

    @Volatile
    private var client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(NACOS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(NACOS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * 拉取一个 dataId 的原始文本
     *
     * @param serverAddr Nacos 服务地址（host:port），由调用方从 AppConfig 提供
     * @param namespace 命名空间 ID（"public" 内部用空串表示）
     * @param dataId 配置 ID
     * @param group 配置分组
     */
    suspend fun fetchText(
        serverAddr: String,
        namespace: String,
        dataId: String,
        group: String = ConfigKeys.NACOS_GROUP,
    ): FetchResult = withContext(Dispatchers.IO) {
        val tenant = if (namespace.equals(ConfigKeys.NACOS_NAMESPACE_PUBLIC, ignoreCase = true)) {
            ""
        } else {
            namespace
        }

        val url = buildString {
            append("http://").append(serverAddr).append("/nacos/v1/cs/configs")
            append("?dataId=").append(URLEncoder.encode(dataId, "UTF-8"))
            append("&group=").append(URLEncoder.encode(group, "UTF-8"))
            append("&tenant=").append(URLEncoder.encode(tenant, "UTF-8"))
        }

        val request = Request.Builder().url(url).get().build()

        try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> {
                        val body = response.body?.string().orEmpty()
                        if (body.isBlank()) {
                            Log.w(TAG, "$dataId 返回空内容")
                            FetchResult.Empty
                        } else {
                            FetchResult.Success(body)
                        }
                    }
                    404 -> {
                        Log.w(TAG, "Nacos 远端无该配置（404）: $dataId")
                        FetchResult.NotFound
                    }
                    else -> {
                        FetchResult.Error("Nacos HTTP ${response.code}: ${response.message}")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Nacos 拉取异常: $dataId - ${e.message}")
            FetchResult.Error(e.message ?: "unknown error")
        }
    }

    /**
     * 关闭底层 HTTP 连接池（应用退出时调用）
     */
    fun shutdown() {
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { client.connectionPool.evictAll() }
    }
}

/**
 * Nacos 拉取结果
 */
sealed class FetchResult {
    /** 200 且非空 */
    data class Success(val text: String) : FetchResult()
    /** 200 但响应体为空 */
    data object Empty : FetchResult()
    /** 404：远端没有这个 dataId */
    data object NotFound : FetchResult()
    /** 网络异常 / 5xx / 解析失败 */
    data class Error(val reason: String) : FetchResult()
}
