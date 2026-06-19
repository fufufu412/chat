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
     * 获取文件的预签名访问 URL
     *
     * @param objectName MinIO 对象名
     * @param expirySeconds URL 有效期（秒），默认 1 小时
     * @return 签名 URL
     */
    suspend fun getPresignedUrl(objectName: String, expirySeconds: Int = 3600): String = withContext(Dispatchers.IO) {
        try {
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
