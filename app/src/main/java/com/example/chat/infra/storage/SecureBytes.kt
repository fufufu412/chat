package com.example.chat.infra.storage

import java.io.Closeable

/**
 * 可安全擦除的字节数组包装器
 * 替代 String，支持主动 fill(0) 清除内存
 *
 * 使用方式：
 * ```kotlin
 * SecureBytes.from("api-key").use { bytes ->
 *     // 使用 bytes
 *     doSomething(bytes)
 * } // 自动清除
 * ```
 *
 * 或手动管理：
 * ```kotlin
 * val secureBytes = SecureBytes.from("api-key")
 * try {
 *     doSomething(secureBytes.bytes)
 * } finally {
 *     secureBytes.clear()
 * }
 * ```
 */
class SecureBytes private constructor(private var data: ByteArray?) : Closeable {

    /**
     * 获取字节数组
     * 注意：不要存储此引用，使用后应立即清除
     */
    val bytes: ByteArray
        get() = data ?: throw IllegalStateException("SecureBytes has been cleared")

    /**
     * 获取字符串（每次创建新 String）
     * 注意：返回的 String 无法被擦除，仅在必要时使用
     */
    fun asString(): String {
        return String(bytes, Charsets.UTF_8)
    }

    /**
     * 转换为 CharArray（可擦除）
     */
    fun asCharArray(): CharArray {
        return bytes.map { it.toInt().toChar() }.toCharArray()
    }

    /**
     * 清除内存中的数据
     * 用 0 填充字节数组并释放引用
     */
    fun clear() {
        data?.fill(0)
        data = null
    }

    /**
     * Closeable 接口实现，支持 try-with-resources
     */
    override fun close() {
        clear()
    }

    /**
     * 检查是否已被清除
     */
    val isCleared: Boolean
        get() = data == null

    companion object {
        /**
         * 从字符串创建 SecureBytes
         */
        fun from(string: String): SecureBytes {
            return SecureBytes(string.toByteArray(Charsets.UTF_8))
        }

        /**
         * 从 ByteArray 创建 SecureBytes（会复制数组）
         */
        fun from(bytes: ByteArray): SecureBytes {
            return SecureBytes(bytes.copyOf())
        }

        /**
         * 从 CharArray 创建 SecureBytes
         */
        fun from(chars: CharArray): SecureBytes {
            return SecureBytes(chars.map { it.code.toByte() }.toByteArray())
        }
    }
}

/**
 * 扩展函数：安全使用 SecureBytes
 * 使用后自动清除
 */
inline fun <T> SecureBytes.use(block: (ByteArray) -> T): T {
    return try {
        block(bytes)
    } finally {
        clear()
    }
}

/**
 * 扩展函数：安全使用 SecureBytes 并返回字符串结果
 * 注意：返回的 String 无法被擦除
 */
inline fun SecureBytes.useAsString(block: (String) -> Unit) {
    try {
        block(asString())
    } finally {
        clear()
    }
}
