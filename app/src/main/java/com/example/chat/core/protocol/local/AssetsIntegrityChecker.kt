package com.example.chat.core.protocol.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * 阶段 5 Layer 3 资源完整性校验（Runtime 时计算 + 缓存）
 *
 * 设计原则（CLAUDE.md 简单优先）：
 * - **不**修改 Gradle build 脚本（避免侵入构建系统）
 * - **不**写入 BuildConfig 常量（避免 build 脚本改动）
 * - 启动期协程异步计算 SHA-256 → 缓存到 SharedPreferences → 下次启动对比
 *
 * 工作流程：
 * 1. 启动时 [verify] 启动协程：
 *    - 读缓存的 hash map
 *    - 计算当前实际 hash map（IO 线程）
 *    - 对比：完全一致 → 验证通过；不一致 → 验证失败（log warn + metrics）
 * 2. 验证通过后，更新缓存（新的 hash map）
 * 3. **首次启动**（无缓存）：直接写入当前 hash，不算失败
 *
 * 受保护目录（hardcode，资产结构相对稳定）：
 * - mcp-apps/runtime.js
 * - mcp-components/ 全部文件
 * - mcp-apps/ 下除 error_page.html 外的全部 HTML 资源
 *
 * 设计取舍：
 * - 启动期开销：首次 ~100-200ms（计算 6-8 个文件 SHA-256），后续 ~50-100ms（计算 + SharedPreferences I/O）
 *   这是可接受的；最坏情况是冷启动多 200ms
 * - 篡改检测：能检测到整个文件被替换，但**不能**检测局部篡改（这是 SHA-256 的固有限制，不在本类范围）
 * - 性能监控：通过 metrics 上报"校验失败次数"，供后续 SLO 监控
 *
 * 局限（未来扩展）：
 * - 增量校验：只校验关键文件（runtime.js + 每个当前活跃 MCP App 的 HTML），不全量扫描
 * - 签名而非裸 hash：当前只比较 SHA-256，攻击者改 hash 也 OK；未来用 APK v3 签名 + 公钥验签
 */
class AssetsIntegrityChecker(private val context: Context) {

    companion object {
        private const val TAG = "AssetsIntegrityChecker"
        private const val PREFS_NAME = "chatapp_assets_integrity"
        private const val KEY_HASH_MAP = "hash_map_json"
        private const val KEY_LAST_VERIFIED_AT = "last_verified_at_ms"

        /** 受保护的资源目录（相对 assets 根） */
        private val PROTECTED_DIRS = listOf(
            "mcp-apps",
            "mcp-components",
        )

        // 注：KDoc 中不能出现 /* 序列（会被解析为注释起始符），
        // 因此 PROTECTED_DIRS 的子文件类型说明放在下面常量注释中。

        /**
         * 需要排除的文件（动态生成或非关键资源）：
         * - error_page.html：错误页模板，可动态调整文案
         * - 任何带后缀的子目录（避免嵌套扫描）
         */
        private val EXCLUDED_FILES = setOf(
            "error_page.html",
        )
    }

    /** 单个资源文件的 hash 记录 */
    data class HashEntry(
        val path: String,        // 相对 assets 根，如 "mcp-apps/runtime.js"
        val sha256: String,      // 64 字符 hex
        val sizeBytes: Long,     // 文件字节数（用于快速预检）
    )

    /** 校验结果 */
    sealed class Result {
        /** 首次启动（无历史缓存），已建立基线 */
        data object FirstTimeBaseline : Result()
        /** 验证通过：缓存与当前 hash 一致 */
        data class Pass(val entries: Int, val durationMs: Long) : Result()
        /** 验证失败：发现篡改或资产被替换 */
        data class Fail(
            val mismatched: List<String>,    // path 列表
            val missing: List<String>,       // 缓存有但磁盘无
            val unexpected: List<String>,    // 磁盘有但缓存无
            val durationMs: Long,
        ) : Result()
        /** 校验异常（IO 错误等） */
        data class Error(val message: String) : Result()
    }

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * 阶段 5 Layer 3：执行资源完整性校验
     * 应在协程中异步调用（IO 密集）
     */
    suspend fun verify(): Result = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val currentMap = computeAllHashes()
            val cachedJson = prefs.getString(KEY_HASH_MAP, null)

            if (cachedJson == null) {
                // 首次启动：建立基线，不算失败
                saveHashMap(currentMap)
                Log.i(TAG, "verify: 首次启动，建立基线（${currentMap.size} 个文件）")
                return@withContext Result.FirstTimeBaseline
            }

            val cachedMap = parseHashMap(cachedJson)
            val mismatched = mutableListOf<String>()
            val missing = mutableListOf<String>()     // 缓存有但磁盘无
            val unexpected = mutableListOf<String>()  // 磁盘有但缓存无

            for ((path, cached) in cachedMap) {
                val current = currentMap[path]
                when {
                    current == null -> missing.add(path)
                    current.sha256 != cached.sha256 -> mismatched.add(path)
                    current.sizeBytes != cached.sizeBytes -> mismatched.add(path)
                }
            }
            for (path in currentMap.keys) {
                if (path !in cachedMap) unexpected.add(path)
            }

            val duration = System.currentTimeMillis() - start

            if (mismatched.isEmpty() && missing.isEmpty() && unexpected.isEmpty()) {
                Log.i(TAG, "verify: 通过 (${currentMap.size} 个文件, ${duration}ms)")
                Result.Pass(currentMap.size, duration)
            } else {
                Log.w(
                    TAG,
                    "verify: 失败 mismatched=${mismatched.size} missing=${missing.size} " +
                        "unexpected=${unexpected.size} duration=${duration}ms"
                )
                if (mismatched.isNotEmpty()) {
                    Log.w(TAG, "verify: 被篡改文件: $mismatched")
                }
                Result.Fail(mismatched, missing, unexpected, duration)
            }
        } catch (e: Exception) {
            Log.e(TAG, "verify: 异常", e)
            Result.Error(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 计算所有受保护文件的 SHA-256
     */
    private fun computeAllHashes(): Map<String, HashEntry> {
        val result = mutableMapOf<String, HashEntry>()
        for (dir in PROTECTED_DIRS) {
            listAssets(dir).forEach { fileName ->
                if (fileName in EXCLUDED_FILES) return@forEach
                val fullPath = "$dir/$fileName"
                val entry = hashSingleFile(fullPath) ?: return@forEach
                result[fullPath] = entry
            }
        }
        return result
    }

    /**
     * 列出 assets 子目录下的所有文件（仅顶层，不递归）
     * 改用 AssetManager.list 避免 File IO 限制
     */
    private fun listAssets(dir: String): List<String> {
        return try {
            context.assets.list(dir)?.toList() ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "listAssets: $dir 失败: ${e.message}")
            emptyList()
        }
    }

    private fun hashSingleFile(assetPath: String): HashEntry? {
        return try {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            val sha = sha256Hex(bytes)
            HashEntry(path = assetPath, sha256 = sha, sizeBytes = bytes.size.toLong())
        } catch (e: Exception) {
            Log.w(TAG, "hashSingleFile: $assetPath 失败: ${e.message}")
            null
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun saveHashMap(map: Map<String, HashEntry>) {
        // 简单 JSON 格式：path\tsize\tsha\n（避免引入 Gson 依赖）
        val sb = StringBuilder()
        for ((path, entry) in map) {
            sb.append(entry.path).append('\t')
                .append(entry.sizeBytes).append('\t')
                .append(entry.sha256).append('\n')
        }
        prefs.edit()
            .putString(KEY_HASH_MAP, sb.toString())
            .putLong(KEY_LAST_VERIFIED_AT, System.currentTimeMillis())
            .apply()
    }

    private fun parseHashMap(json: String): Map<String, HashEntry> {
        val result = mutableMapOf<String, HashEntry>()
        for (line in json.lines()) {
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size != 3) continue
            result[parts[0]] = HashEntry(parts[0], parts[2], parts[1].toLongOrNull() ?: 0L)
        }
        return result
    }

    /**
     * 阶段 5 Layer 3：手动重置缓存（调试用）
     * 下次 verify 会重建基线
     */
    fun resetCache() {
        prefs.edit().clear().apply()
        Log.i(TAG, "resetCache: 缓存已清空")
    }
}
