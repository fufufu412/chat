package com.example.chat.ui.floating.util

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 临时文件清理工具
 *
 * 负责清理悬浮窗模块产生的临时文件（截图、待发送图片等）
 */
object TempFileCleaner {
    private const val TAG = "TempFileCleaner"

    /** 临时文件前缀 */
    private val TEMP_FILE_PREFIXES = listOf(
        "screenshot_",
        "pending_image_"
    )

    /** 临时文件最大存活时间 (ms) — 默认 1 小时 */
    private const val MAX_AGE_MS = 60 * 60 * 1000L

    /**
     * 清理过期的临时文件
     *
     * @param context 上下文
     * @param maxAgeMs 文件最大存活时间（毫秒），默认 1 小时
     */
    fun cleanExpired(context: Context, maxAgeMs: Long = MAX_AGE_MS) {
        val cacheDir = context.cacheDir ?: return
        val now = System.currentTimeMillis()
        var cleanedCount = 0

        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && isTempFile(file.name)) {
                val age = now - file.lastModified()
                if (age > maxAgeMs) {
                    if (file.delete()) {
                        cleanedCount++
                    }
                }
            }
        }

        if (cleanedCount > 0) {
            Log.d(TAG, "清理了 $cleanedCount 个过期临时文件")
        }
    }

    /**
     * 清理所有临时文件
     */
    fun cleanAll(context: Context) {
        val cacheDir = context.cacheDir ?: return
        var cleanedCount = 0

        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && isTempFile(file.name)) {
                if (file.delete()) {
                    cleanedCount++
                }
            }
        }

        if (cleanedCount > 0) {
            Log.d(TAG, "清理了 $cleanedCount 个临时文件")
        }
    }

    /**
     * 判断文件名是否为悬浮窗临时文件
     */
    private fun isTempFile(fileName: String): Boolean {
        return TEMP_FILE_PREFIXES.any { fileName.startsWith(it) }
    }
}
