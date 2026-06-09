package com.example.chat.infra.cli.termux

import android.content.Context
import android.util.Log
import java.io.File

/**
 * .env 文件加载器
 *
 * 从 app 的 files 目录加载 `.env` 文件，解析为键值对。
 * Python 脚本执行时自动注入到进程环境变量。
 *
 * 存储位置：
 * - 模板：assets/env_example（AAPT 不支持以点开头的文件名）
 * - 运行时配置：context.filesDir/.env
 */
object EnvLoader {

    private const val TAG = "EnvLoader"
    private const val ENV_FILE = ".env"
    private const val ENV_TEMPLATE_ASSET = "env_example"

    @Volatile
    private var cached: Map<String, String>? = null

    fun load(context: Context): Map<String, String> {
        cached?.let { return it }

        val envFile = File(context.filesDir, ENV_FILE)
        if (!envFile.exists()) {
            Log.d(TAG, ".env 文件不存在: ${envFile.absolutePath}")
            return emptyMap()
        }

        return try {
            val env = mutableMapOf<String, String>()
            envFile.readLines(Charsets.UTF_8).forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach

                val eqIndex = trimmed.indexOf('=')
                if (eqIndex <= 0) return@forEach

                val key = trimmed.substring(0, eqIndex).trim()
                var value = trimmed.substring(eqIndex + 1).trim()
                    .replace("\r", "")
                    .replace("﻿", "")

                if ((value.startsWith("\"") && value.endsWith("\"")) ||
                    (value.startsWith("'") && value.endsWith("'"))
                ) {
                    value = value.substring(1, value.length - 1)
                }

                if (key.isNotEmpty()) {
                    env[key] = value
                }
            }
            cached = env
            Log.d(TAG, "加载 .env: ${env.size} 个变量")
            env
        } catch (e: Exception) {
            Log.w(TAG, "读取 .env 失败: ${e.message}")
            emptyMap()
        }
    }

    fun invalidateCache() {
        cached = null
    }

    fun getEnvPath(context: Context): String {
        return File(context.filesDir, ENV_FILE).absolutePath
    }

    fun readEnvContent(context: Context): String {
        val envFile = File(context.filesDir, ENV_FILE)
        return if (envFile.exists()) {
            try {
                envFile.readText(Charsets.UTF_8)
            } catch (e: Exception) {
                Log.w(TAG, "读取 .env 内容失败: ${e.message}")
                ""
            }
        } else {
            ""
        }
    }

    fun writeEnvContent(context: Context, content: String): Boolean {
        return try {
            val envFile = File(context.filesDir, ENV_FILE)
            envFile.writeText(content, Charsets.UTF_8)
            invalidateCache()
            Log.d(TAG, "已更新 .env: ${envFile.absolutePath}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "写入 .env 失败: ${e.message}")
            false
        }
    }

    fun createDefaultIfAbsent(context: Context): Boolean {
        val envFile = File(context.filesDir, ENV_FILE)
        if (envFile.exists()) return false
        return extractTemplate(context, envFile)
    }

    fun resetToDefault(context: Context): Boolean {
        val envFile = File(context.filesDir, ENV_FILE)
        return extractTemplate(context, envFile)
    }

    private fun extractTemplate(context: Context, targetFile: File): Boolean {
        return try {
            targetFile.parentFile?.mkdirs()
            context.assets.open(ENV_TEMPLATE_ASSET).use { input ->
                targetFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            invalidateCache()
            Log.d(TAG, "已从 $ENV_TEMPLATE_ASSET 提取到: ${targetFile.absolutePath}")
            true
        } catch (e: Exception) {
            Log.d(TAG, "无 $ENV_TEMPLATE_ASSET 或提取失败: ${e.message}")
            false
        }
    }
}
