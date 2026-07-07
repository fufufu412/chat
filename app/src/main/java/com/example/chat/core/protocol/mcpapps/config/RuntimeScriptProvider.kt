package com.example.chat.core.protocol.mcpapps.config

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * MCP Apps Runtime 脚本提供器
 *
 * 职责：
 * - 从 assets/mcp-apps/runtime.js 加载 Runtime 脚本（带缓存）
 * - 根据 instanceId 生成唯一 origin（隔离 localStorage）
 */
object RuntimeScriptProvider {

    private const val TAG = "RuntimeScriptProvider"
    private const val DEFAULT_ORIGIN = "https://mcp-apps.local"
    private const val RUNTIME_JS_PATH = "mcp-apps/runtime.js"

    @Volatile
    private var cachedScript: String? = null

    /**
     * 获取 Runtime 脚本（suspend，IO 移到 IO 线程）
     * 首次调用时从 assets 读取并缓存，后续直接返回缓存值（同步读 volatile）
     */
    suspend fun get(context: Context): String {
        cachedScript?.let { return it }
        return withContext(Dispatchers.IO) {
            cachedScript ?: run {
                val script = try {
                    context.assets.open(RUNTIME_JS_PATH)
                        .bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load $RUNTIME_JS_PATH from assets", e)
                    "// runtime.js not found"
                }
                script.also { cachedScript = it }
            }
        }
    }

    /**
     * 将 instanceId 编码为 RFC 1123 兼容的 hostname
     * 使用 hex 编码，保证不含非法字符（下划线、特殊符号等）
     */
    private fun toOriginHostname(instanceId: String): String {
        val hex = instanceId.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        return "mcpapp-$hex.internal"
    }

    /**
     * 根据 instanceId 生成唯一 origin
     * @param instanceId 实例 ID，用于隔离 localStorage
     * @return 唯一 origin URL（如 "https://mcpapp-<hex>.internal/"）
     */
    fun originForInstance(instanceId: String): String {
        return "https://${toOriginHostname(instanceId)}/"
    }

    /**
     * 默认 origin（无 instanceId 时使用）
     */
    fun defaultOrigin(): String = DEFAULT_ORIGIN
}
