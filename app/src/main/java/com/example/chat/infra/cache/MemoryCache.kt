package com.example.chat.infra.cache

import android.graphics.Bitmap
import android.util.LruCache
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * L1 Memory cache with LRU eviction
 */
@Singleton
class MemoryCache<K : Any, V : Any> @Inject constructor() {
    private val maxSize: Int = 50
    private val cache = object : LinkedHashMap<K, V>(maxSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
            return size > maxSize
        }
    }

    @Synchronized
    fun get(key: K): V? = cache[key]

    @Synchronized
    fun put(key: K, value: V) {
        cache[key] = value
    }

    @Synchronized
    fun remove(key: K) {
        cache.remove(key)
    }

    @Synchronized
    fun clear() {
        cache.clear()
    }

    @Synchronized
    fun size(): Int = cache.size
}

/**
 * Bitmap cache with memory-aware eviction
 */
@Singleton
class BitmapCache @Inject constructor() {

    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSize = maxMemory / 8 // Use 1/8 of available memory

    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount / 1024
        }
    }

    fun get(url: String): Bitmap? = cache.get(url)

    fun put(url: String, bitmap: Bitmap) {
        cache.put(url, bitmap)
    }

    fun remove(url: String) {
        cache.remove(url)
    }

    fun clear() {
        cache.evictAll()
    }

    fun trim() {
        cache.trimToSize(cacheSize / 2)
    }

    val hitCount: Int get() = cache.hitCount()
    val missCount: Int get() = cache.missCount()
}

/**
 * Disk cache interface
 */
interface DiskCache {
    suspend fun get(key: String): ByteArray?
    suspend fun put(key: String, data: ByteArray)
    suspend fun remove(key: String)
    suspend fun clear()
}

/**
 * Simple file-based disk cache
 */
@Singleton
class FileDiskCache @Inject constructor(
    private val cacheDir: File
) : DiskCache {

    private val maxSize = 10 * 1024 * 1024L // 10MB

    init {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
    }

    override suspend fun get(key: String): ByteArray? = kotlinx.coroutines.withContext(
        kotlinx.coroutines.Dispatchers.IO
    ) {
        val file = getFile(key)
        if (file.exists()) {
            file.readBytes()
        } else null
    }

    override suspend fun put(key: String, data: ByteArray) = kotlinx.coroutines.withContext(
        kotlinx.coroutines.Dispatchers.IO
    ) {
        val file = getFile(key)
        file.writeBytes(data)
        evictIfNeeded()
    }

    override suspend fun remove(key: String) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            getFile(key).delete()
            Unit
        }
    }

    override suspend fun clear() {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            cacheDir.listFiles()?.forEach { it.delete() }
            Unit
        }
    }

    private fun getFile(key: String): File {
        val safeName = key.toByteArray().joinToString("") { b -> "%02x".format(b) }
        return File(cacheDir, safeName)
    }

    private fun evictIfNeeded() {
        val files = cacheDir.listFiles() ?: return
        var totalSize = 0L
        for (f in files) {
            totalSize += f.length()
        }

        if (totalSize > maxSize) {
            // Sort by last modified
            val sorted = files.toList().sortedBy { f -> f.lastModified() }
            for (file in sorted) {
                if (totalSize <= maxSize / 2) break
                val size = file.length()
                if (file.delete()) {
                    totalSize -= size
                }
            }
        }
    }
}
