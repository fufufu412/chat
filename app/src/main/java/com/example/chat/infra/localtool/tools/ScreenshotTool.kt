package com.example.chat.infra.localtool.tools

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.example.chat.infra.localtool.anno.ToolParam
import com.example.chat.ui.floating.auth.ScreenCaptureAuthActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import androidx.core.graphics.scale

/**
 * 截图工具类
 * 提供屏幕截图功能，返回截图文件的 URI 路径
 */
class ScreenshotTool(private val context: Context) {

    companion object {
        private const val TAG = "ScreenshotTool"
        private const val DEFAULT_QUALITY = 60
        private const val MAX_WIDTH = 800
        private const val MAX_HEIGHT = 1600
    }

    /**
     * 截取当前屏幕并保存到文件
     *
     * @param quality 压缩质量 (0-100)，默认 60
     * @return 截图文件的 URI 路径，失败时返回错误信息
     */
    suspend fun captureScreen(
        @ToolParam("quality", defaultValue = "60") quality: Int = DEFAULT_QUALITY
    ): String = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            Log.i(TAG, "开始截屏")

            val safeQuality = quality.coerceIn(10, 100)

            ScreenCaptureAuthActivity.requestCapture(context) { bitmap ->
                if (bitmap != null) {
                    Log.i(TAG, "截屏成功，原始尺寸: ${bitmap.width}x${bitmap.height}")
                    try {
                        // 压缩图片尺寸
                        val scaledBitmap = scaleBitmap(bitmap)
                        bitmap.recycle()

                        // 保存到文件
                        val result = saveBitmapToFile(scaledBitmap, safeQuality)
                        scaledBitmap.recycle()

                        Log.i(TAG, "截图已保存: $result")
                        continuation.resume(result)
                    } catch (e: Exception) {
                        Log.e(TAG, "保存截图失败", e)
                        continuation.resume("错误: ${e.message}")
                    }
                } else {
                    Log.e(TAG, "截屏失败")
                    continuation.resume("错误: 截屏失败，可能是用户拒绝授权")
                }
            }

            continuation.invokeOnCancellation {
                Log.w(TAG, "截屏被取消")
                ScreenCaptureAuthActivity.clearCallbacks()
            }
        }
    }

    /**
     * 按比例缩放图片，保持宽高比
     */
    private fun scaleBitmap(source: Bitmap): Bitmap {
        val width = source.width
        val height = source.height

        val scaleWidth = if (width > MAX_WIDTH) MAX_WIDTH.toFloat() / width else 1f
        val scaleHeight = if (height > MAX_HEIGHT) MAX_HEIGHT.toFloat() / height else 1f
        val scale = minOf(scaleWidth, scaleHeight)

        if (scale >= 1f) {
            return source.copy(source.config ?: Bitmap.Config.ARGB_8888, false)
        }

        val newWidth = (width * scale).toInt()
        val newHeight = (height * scale).toInt()

        Log.d(TAG, "缩放图片: ${width}x${height} -> ${newWidth}x${newHeight}")

        return source.scale(newWidth, newHeight)
    }

    /**
     * 保存 Bitmap 到文件
     */
    private fun saveBitmapToFile(bitmap: Bitmap, quality: Int): String {
        val screenshotsDir = File(context.cacheDir, "screenshots")
        if (!screenshotsDir.exists()) {
            screenshotsDir.mkdirs()
        }

        val fileName = "screenshot_${System.currentTimeMillis()}.jpg"
        val file = File(screenshotsDir, fileName)

        FileOutputStream(file).use { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
        }

        return file.absolutePath
    }
}
