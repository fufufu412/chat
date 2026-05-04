package com.example.chat.infra.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.chat.infra.cache.BitmapCache
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Image generation service interface
 */
interface ImageGenerationService {
    suspend fun generateImage(
        prompt: String,
        params: ImageParams = ImageParams(),
        referenceImages: List<String> = emptyList()
    ): Result<GeneratedImage>
}

/**
 * Image generation parameters
 */
data class ImageParams(
    val model: String = "doubao-seedream-4-5-251128",
    val apiKey: String = "",
    val baseUrl: String = "https://ark.cn-beijing.volces.com/api/v3",
    val size: String = "2K",
    val watermark: Boolean = false,
    val sequentialImageGeneration: String = "disabled",
    val responseFormat: String = "url"
)

/**
 * Generated image result
 */
data class GeneratedImage(
    val url: String,
    val revisedPrompt: String?
)

/**
 * Image generation service implementation (Doubao API)
 * Supports both text-to-image and image-to-image
 */
@Singleton
class DoubaoImageService @Inject constructor(
    private val context: Context,
    private val bitmapCache: BitmapCache,
    private val gson: Gson
) : ImageGenerationService {

    private val tag = "DoubaoImageService"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun generateImage(
        prompt: String,
        params: ImageParams,
        referenceImages: List<String>
    ): Result<GeneratedImage> = withContext(Dispatchers.IO) {
        try {
            val requestBody = buildRequestBody(prompt, params, referenceImages)
            val json = gson.toJson(requestBody)
            Log.d(tag, "Request: $json")

            val body = json.toRequestBody("application/json".toMediaTypeOrNull())
            val url = "${params.baseUrl.trimEnd('/')}/images/generations"

            val request = Request.Builder()
                .url(url)
                .post(body)
                .addHeader("Authorization", "Bearer ${params.apiKey}")
                .addHeader("Content-Type", "application/json")
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: "Empty response"
                Log.e(tag, "Error Response: $errorBody")
                return@withContext Result.failure(
                    Exception("HTTP ${response.code}: $errorBody")
                )
            }

            val responseBody = response.body?.string()
                ?: return@withContext Result.failure(Exception("Empty response"))

            Log.d(tag, "Response: $responseBody")

            val jsonResponse = gson.fromJson(responseBody, JsonObject::class.java)

            // Check for error in response
            if (jsonResponse.has("error")) {
                val error = jsonResponse.getAsJsonObject("error")
                val message = error.get("message")?.asString ?: "Unknown error"
                return@withContext Result.failure(Exception(message))
            }

            // Extract image URL from data array
            val dataArray = jsonResponse.getAsJsonArray("data")
            if (dataArray == null || dataArray.size() == 0) {
                return@withContext Result.failure(Exception("No image data in response"))
            }

            val firstImage = dataArray[0].asJsonObject
            val imageUrl = firstImage.get("url")?.asString
                ?: return@withContext Result.failure(Exception("No URL in response"))

            val revisedPrompt = firstImage.get("revised_prompt")?.asString

            Log.d(tag, "Image generated: $imageUrl")

            Result.success(GeneratedImage(
                url = imageUrl,
                revisedPrompt = revisedPrompt
            ))
        } catch (e: Exception) {
            Log.e(tag, "Image generation failed", e)
            Result.failure(e)
        }
    }

    private fun buildRequestBody(
        prompt: String,
        params: ImageParams,
        referenceImages: List<String>
    ): Map<String, Any> {
        val request = mutableMapOf<String, Any>(
            "model" to params.model,
            "prompt" to prompt,
            "sequential_image_generation" to params.sequentialImageGeneration,
            "response_format" to params.responseFormat,
            "size" to params.size,
            "stream" to false,
            "watermark" to params.watermark
        )

        // Add reference images for image-to-image (supports URL or Base64 data URIs)
        if (referenceImages.isNotEmpty()) {
            request["image"] = referenceImages
        }

        return request
    }

    /**
     * Check if prompt contains image generation intent keywords
     */
    fun isImageGenerationRequest(text: String): Boolean {
        val keywords = listOf(
            "生成图片", "画图", "创建图像", "生成图像",
            "生成一张图", "画一张", "帮我画", "画个",
            "generate image", "generate picture", "draw", "paint",
            "换背景", "生成同款", "以此图", "参考图",
            "图生图", "以图生图", "based on image"
        )
        return keywords.any { text.contains(it, ignoreCase = true) }
    }

    /**
     * Extract reference image URL from user message if present
     */
    fun extractReferenceImageUrl(text: String): String? {
        val urlPattern = Regex("https?://[^\\s]+\\.(?:jpg|jpeg|png|gif|webp)")
        val match = urlPattern.find(text)
        return match?.value
    }

    /**
     * Clean prompt by removing image URLs and extra whitespace
     */
    fun cleanPrompt(text: String): String {
        val urlPattern = Regex("https?://[^\\s]+\\.(?:jpg|jpeg|png|gif|webp)")
        return text
            .replace(urlPattern, "")
            .replace("\\s+".toRegex(), " ")
            .trim()
    }

    /**
     * Download and cache image
     */
    suspend fun downloadImage(url: String): Result<Bitmap> = withContext(Dispatchers.IO) {
        bitmapCache.get(url)?.let {
            return@withContext Result.success(it)
        }

        try {
            val request = Request.Builder()
                .url(url)
                .get()
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("Download failed: ${response.code}"))
            }

            val bytes = response.body?.bytes()
                ?: return@withContext Result.failure(Exception("Empty response"))

            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return@withContext Result.failure(Exception("Failed to decode bitmap"))

            bitmapCache.put(url, bitmap)
            Result.success(bitmap)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Convert bitmap to base64
     */
    fun bitmapToBase64(bitmap: Bitmap, quality: Int = 90): String {
        val outputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
        return Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
    }

    /**
     * Convert a local resource image to Base64 data URI format.
     * Supports resources in res/raw/ or res/resources/ folder.
     * @param resourceName file name with extension, e.g. "body.jpeg", "face.jpg", "cloth.jpg"
     * @return Base64 data URI string like "data:image/jpeg;base64,<base64_data>", or null if not found
     */
    fun resourceToBase64(resourceName: String): String? {
        return try {
            // Try res/raw/ first (standard Android raw resources)
            val nameWithoutExt = resourceName.substringBeforeLast(".")
            val rawId = context.resources.getIdentifier(nameWithoutExt, "raw", context.packageName)
            if (rawId != 0) {
                val inputStream = context.resources.openRawResource(rawId)
                val bytes = inputStream.readBytes()
                inputStream.close()
                return base64FromBytes(resourceName, bytes)
            }

            // Fallback: read directly from res/resources/ directory inside APK
            // sourceDir = /data/app/<package>/base.apk, resources at base.apk!/res/resources/
            val apkPath = context.applicationInfo.sourceDir
            val resourcePath = "$apkPath!/res/drawable/$resourceName"
            // Use zip entry access via APK's resource jar
            val resourceZipPath = "res/drawable/$resourceName"
            val zipFile = java.util.zip.ZipFile(apkPath)
            try {
                val entry = zipFile.getEntry(resourceZipPath)
                if (entry != null) {
                    val inputStream = zipFile.getInputStream(entry)
                    val bytes = inputStream.readBytes()
                    inputStream.close()
                    return base64FromBytes(resourceName, bytes)
                }
            } finally {
                zipFile.close()
            }

            Log.w(tag, "Resource not found: $resourceName (tried raw and res/drawable/)")
            null
        } catch (e: Exception) {
            Log.e(tag, "Failed to convert resource to Base64: $resourceName", e)
            null
        }
    }

    private fun base64FromBytes(resourceName: String, bytes: ByteArray): String {
        val format = when {
            resourceName.endsWith(".png", ignoreCase = true) -> "png"
            resourceName.endsWith(".jpg", ignoreCase = true) -> "jpeg"
            resourceName.endsWith(".jpeg", ignoreCase = true) -> "jpeg"
            else -> "png"
        }
        val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return "data:image/$format;base64,$base64"
    }

    /**
     * Convert a list of resource names to Base64 data URIs.
     * @param resourceNames list of file names with extensions
     * @return list of Base64 data URI strings
     */
    fun resourcesToBase64List(resourceNames: List<String>): List<String> {
        return resourceNames.mapNotNull { resourceToBase64(it) }
    }

    /**
     * Convert a local image file to Base64 data URI format.
     * @param localPath local file path (absolute path)
     * @return Base64 data URI string like "data:image/jpeg;base64,<base64_data>", or null if failed
     */
    fun localImageToBase64(localPath: String): String? {
        return try {
            val file = java.io.File(localPath)
            if (!file.exists()) {
                Log.w(tag, "Local image file not found: $localPath")
                return null
            }
            val bytes = file.readBytes()
            base64FromBytes(file.name, bytes)
        } catch (e: Exception) {
            Log.e(tag, "Failed to convert local image to Base64: $localPath", e)
            null
        }
    }

    /**
     * Convert a list of local image paths to Base64 data URIs.
     * @param localPaths list of local file paths
     * @return list of Base64 data URI strings
     */
    fun localImagesToBase64List(localPaths: List<String>): List<String> {
        return localPaths.mapNotNull { localImageToBase64(it) }
    }
}
