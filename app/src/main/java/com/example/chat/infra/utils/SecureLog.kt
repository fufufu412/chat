package com.example.chat.infra.utils

import android.util.Log
import com.example.chat.BuildConfig

/**
 * 安全日志工具
 *
 * 功能：
 * 1. Release 版本自动禁用日志
 * 2. 自动脱敏敏感信息（API Key、Token 等）
 *
 * 使用方式：
 * ```kotlin
 * SecureLog.d("MyTag", "API response: $response")
 * SecureLog.e("MyTag", "Error occurred", exception)
 * ```
 */
object SecureLog {

    private const val TAG = "ChatApp"

    // 敏感信息的正则表达式模式
    private val SENSITIVE_PATTERNS = listOf(
        // API Key 格式 (sk-xxx, api-key=xxx 等)
        Regex("(api[_-]?key|apikey)[=:][\\s]*[\\w\\-]{20,}", RegexOption.IGNORE_CASE),
        // Bearer Token
        Regex("Bearer[\\s]+[\\w\\-\\._]+", RegexOption.IGNORE_CASE),
        // OpenAI/DeepSeek API Key 格式
        Regex("sk-[a-zA-Z0-9]{20,}"),
        // Token 格式
        Regex("(token|access_token|refresh_token)[=:][\\s]*[\\w\\-\\._]+", RegexOption.IGNORE_CASE),
        // Secret 格式
        Regex("(secret|secret_key|secretkey)[=:][\\s]*[\\w\\-]+", RegexOption.IGNORE_CASE),
        // Password 格式
        Regex("(password|passwd|pwd)[=:][\\s]*\\S+", RegexOption.IGNORE_CASE),
        // Authorization header
        Regex("Authorization[=:][\\s]*\\S+", RegexOption.IGNORE_CASE),
        // 手机号
        Regex("1[3-9]\\d{9}"),
        // 邮箱
        Regex("[\\w.+-]+@[\\w.-]+\\.[a-zA-Z]{2,}"),
        // 身份证号
        Regex("\\d{17}[\\dXx]"),
        // 银行卡号
        Regex("\\d{16,19}")
    )

    /**
     * Debug 日志
     * 仅在 DEBUG 模式输出，自动脱敏
     */
    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(tag, sanitize(message))
        }
    }

    /**
     * Debug 日志（使用默认 TAG）
     */
    fun d(message: String) {
        d(TAG, message)
    }

    /**
     * Info 日志
     * 仅在 DEBUG 模式输出，自动脱敏
     */
    fun i(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.i(tag, sanitize(message))
        }
    }

    /**
     * Info 日志（使用默认 TAG）
     */
    fun i(message: String) {
        i(TAG, message)
    }

    /**
     * Warning 日志
     * 仅在 DEBUG 模式输出，自动脱敏
     */
    fun w(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.w(tag, sanitize(message))
        }
    }

    /**
     * Warning 日志（使用默认 TAG）
     */
    fun w(message: String) {
        w(TAG, message)
    }

    /**
     * Error 日志
     * 仅在 DEBUG 模式输出，自动脱敏
     */
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            val sanitizedMessage = sanitize(message)
            if (throwable != null) {
                Log.e(tag, sanitizedMessage, throwable)
            } else {
                Log.e(tag, sanitizedMessage)
            }
        }
    }

    /**
     * Error 日志（使用默认 TAG）
     */
    fun e(message: String, throwable: Throwable? = null) {
        e(TAG, message, throwable)
    }

    /**
     * Verbose 日志
     * 仅在 DEBUG 模式输出，自动脱敏
     */
    fun v(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.v(tag, sanitize(message))
        }
    }

    /**
     * Verbose 日志（使用默认 TAG）
     */
    fun v(message: String) {
        v(TAG, message)
    }

    /**
     * 脱敏处理
     * 替换敏感信息为占位符
     */
    private fun sanitize(message: String): String {
        var result = message
        SENSITIVE_PATTERNS.forEach { pattern ->
            result = result.replace(pattern, "[REDACTED]")
        }
        return result
    }

    /**
     * 检查是否为敏感信息
     * 用于判断是否应该记录日志
     */
    fun containsSensitiveData(message: String): Boolean {
        return SENSITIVE_PATTERNS.any { it.containsMatchIn(message) }
    }

    /**
     * 格式化 JSON 并脱敏
     */
    fun formatJson(json: String): String {
        return try {
            val sanitized = sanitize(json)
            // 简单的 JSON 格式化
            sanitized
                .replace(",\"", ",\n\"")
                .replace("{", "{\n")
                .replace("}", "\n}")
        } catch (e: Exception) {
            sanitize(json)
        }
    }
}

/**
 * 扩展函数：安全日志
 */
fun Any.logD(message: String) {
    SecureLog.d(this::class.simpleName ?: "Unknown", message)
}

fun Any.logI(message: String) {
    SecureLog.i(this::class.simpleName ?: "Unknown", message)
}

fun Any.logW(message: String) {
    SecureLog.w(this::class.simpleName ?: "Unknown", message)
}

fun Any.logE(message: String, throwable: Throwable? = null) {
    SecureLog.e(this::class.simpleName ?: "Unknown", message, throwable)
}
