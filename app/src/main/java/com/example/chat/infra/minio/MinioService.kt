package com.example.chat.infra.minio

import android.util.Log
import com.example.chat.infra.config.ConfigManager
import com.example.chat.infra.config.MinioConfig
import io.minio.GetPresignedObjectUrlArgs
import io.minio.MakeBucketArgs
import io.minio.MinioClient
import io.minio.PutObjectArgs
import io.minio.http.Method
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "MinioService"

/**
 * MinIO 对象存储服务
 *
 * 封装文件上传、签名 URL 获取等核心操作
 * 所有方法使用 suspend + withContext(Dispatchers.IO) 避免阻塞主线程
 */
@Singleton
class MinioService @Inject constructor(
    private val configManager: ConfigManager
) {
    // MinIO 客户端（懒加载，配置就绪后创建）
    @Volatile
    private var client: MinioClient? = null

    // 当前配置快照（用于检测配置变更时重建客户端）
    @Volatile
    private var currentConfig: MinioConfig? = null

    /**
     * 签名 URL 缓存条目。
     *
     * <p>MinIO 签名 URL 有有效期（默认 1 小时），在有效期内 URL 是稳定可复用的。
     * 用 LRU + TTL 缓存避免每次进入朋友圈都重新生成签名 URL 触发网络/签名计算。
     */
    private data class CachedPresignedUrl(
        val url: String,
        /** URL 失效时间（millis since epoch） */
        val expireAt: Long
    )

    /**
     * 签名 URL LRU 缓存（按 objectName 索引）。
     *
     * <p>容量 500：朋友圈 100 条帖子 × 9 图 ≈ 900 个 object，但 90% 用户场景远低于此。
     * 超过容量按 LRU 淘汰最久未访问的条目。
     *
     * <p>`accessOrder = true` 让 `get()` 命中时把条目移到队尾（最近使用），
     * `removeEldestEntry` 返回 true 时淘汰队头（最久未用）。
     */
    private val presignedUrlCache = object : LinkedHashMap<String, CachedPresignedUrl>(
        /* initialCapacity = */ 128,
        /* loadFactor = */ 0.75f,
        /* accessOrder = */ true
    ) {
        override fun removeEldestEntry(eldest: Map.Entry<String, CachedPresignedUrl>?): Boolean {
            return size > MAX_PRESIGNED_URL_CACHE_SIZE
        }
    }

    companion object {
        private const val MAX_PRESIGNED_URL_CACHE_SIZE = 500
        /**
         * 提前 60s 把 URL 视为过期，避免用户拿到 URL 时刚好过期
         */
        private const val PRESIGNED_URL_EXPIRY_BUFFER_SECONDS = 60
    }

    /**
     * 获取或创建 MinioClient
     * 配置变更时自动重建
     */
    private fun getClient(): MinioClient {
        val config = configManager.getMinioConfig()
        if (client == null || currentConfig != config) {
            Log.i(TAG, "创建 MinioClient，endpoint: ${config.endpoint}")
            client = MinioClient.builder()
                .endpoint(config.endpoint)
                .credentials(config.accessKey, config.secretKey)
                .build()
            currentConfig = config
        }
        return client!!
    }

    /**
     * 确保存储桶存在，不存在则创建
     */
    suspend fun ensureBucketExists() = withContext(Dispatchers.IO) {
        try {
            val config = configManager.getMinioConfig()
            val exists = getClient().bucketExists(
                io.minio.BucketExistsArgs.builder()
                    .bucket(config.bucketName)
                    .build()
            )
            if (!exists) {
                getClient().makeBucket(
                    MakeBucketArgs.builder()
                        .bucket(config.bucketName)
                        .build()
                )
                Log.i(TAG, "存储桶已创建: ${config.bucketName}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "确保存储桶存在失败: ${e.message}", e)
            throw e
        }
    }

    /**
     * 上传文件到 MinIO
     *
     * @param localPath 本地文件路径
     * @param objectName MinIO 对象名（如 "moments/user1/uuid.jpg"）
     * @return 上传成功返回对象名
     */
    suspend fun uploadFile(localPath: String, objectName: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val config = configManager.getMinioConfig()
            val file = File(localPath)
            if (!file.exists()) {
                return@withContext Result.failure(Exception("文件不存在: $localPath"))
            }

            // 根据文件扩展名确定 Content-Type
            val contentType = guessContentType(file.name)

            getClient().putObject(
                PutObjectArgs.builder()
                    .bucket(config.bucketName)
                    .`object`(objectName)
                    .stream(file.inputStream(), file.length(), -1)
                    .contentType(contentType)
                    .build()
            )

            Log.i(TAG, "文件上传成功: $objectName (${file.length()} bytes)")
            Result.success(objectName)
        } catch (e: Exception) {
            Log.e(TAG, "文件上传失败: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * 获取文件的预签名访问 URL（带 LRU + TTL 缓存）。
     *
     * <p>缓存策略：
     * <ul>
     *   <li>命中且未过期：直接返回缓存的 URL，零网络请求</li>
     *   <li>命中但已过期：重新生成，刷新缓存</li>
     *   <li>未命中：调用 MinIO 生成，写入缓存</li>
     * </ul>
     *
     * <p>缓存默认按 1 小时有效期管理（提前 60s 视为过期）。
     * 配置变更（`getClient()` 检测到 `currentConfig != config`）时缓存仍有效，
     * 因为 URL 本身不依赖当前 config，但 bucket 名变了就会失效——这种情况由上层处理。
     *
     * @param objectName MinIO 对象名
     * @param expirySeconds URL 有效期（秒），默认 1 小时
     * @return 签名 URL
     */
    suspend fun getPresignedUrl(objectName: String, expirySeconds: Int = 3600): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()

        // 1. 缓存命中且未过期：直接返回
        synchronized(presignedUrlCache) {
            val cached = presignedUrlCache[objectName]
            if (cached != null && cached.expireAt > now) {
                return@withContext cached.url
            }
        }

        // 2. 缓存未命中或已过期：调用 MinIO 生成
        val url = try {
            val config = configManager.getMinioConfig()
            getClient().getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(config.bucketName)
                    .`object`(objectName)
                    .expiry(expirySeconds, TimeUnit.SECONDS)
                    .build()
            )
        } catch (e: Exception) {
            Log.e(TAG, "获取签名 URL 失败: ${e.message}", e)
            throw e
        }

        // 3. 写入缓存：实际 TTL = expirySeconds - 60s buffer
        //   buffer 保证：用户拿到 URL 时还有至少 60s 有效期可用
        val effectiveTtlSeconds = (expirySeconds - PRESIGNED_URL_EXPIRY_BUFFER_SECONDS).coerceAtLeast(60)
        val expireAt = now + effectiveTtlSeconds * 1000L
        synchronized(presignedUrlCache) {
            presignedUrlCache[objectName] = CachedPresignedUrl(url, expireAt)
        }

        return@withContext url
    }

    /**
     * 清空签名 URL 缓存（用于配置变更、登出等场景）。
     */
    fun clearPresignedUrlCache() {
        synchronized(presignedUrlCache) {
            presignedUrlCache.clear()
        }
        Log.i(TAG, "签名 URL 缓存已清空")
    }

    /**
     * 上传文件并返回签名 URL（便捷方法）
     */
    suspend fun uploadAndGetUrl(localPath: String, objectName: String): Result<String> {
        val uploadResult = uploadFile(localPath, objectName)
        return if (uploadResult.isSuccess) {
            try {
                val url = getPresignedUrl(objectName)
                Result.success(url)
            } catch (e: Exception) {
                Result.failure(e)
            }
        } else {
            uploadResult
        }
    }

    /**
     * 根据文件名猜测 Content-Type
     */
    private fun guessContentType(fileName: String): String {
        return when {
            fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
            fileName.endsWith(".png", true) -> "image/png"
            fileName.endsWith(".gif", true) -> "image/gif"
            fileName.endsWith(".webp", true) -> "image/webp"
            fileName.endsWith(".mp4", true) -> "video/mp4"
            fileName.endsWith(".avi", true) -> "video/avi"
            fileName.endsWith(".mov", true) -> "video/quicktime"
            else -> "application/octet-stream"
        }
    }
}
