package com.example.chat.core.llm

import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt cache 命中率统计埋点
 *
 * 累计所有 LLM 调用的 cache 命中 token 数与 prompt token 数,
 * 用于在调试日志或调试 UI 中观察 Anthropic provider 的缓存效果。
 *
 * 用法：
 * 1. LLMCaller.doCallWithMessages 完成后调用 recordCall() 上报
 * 2. 调试时调用 logStats() 打印累计命中率
 *
 * 线程安全：使用 AtomicLong 保证并发安全。
 */
@Singleton
class CacheMetrics @Inject constructor() {

    companion object {
        private const val TAG = "CacheMetrics"
    }

    private val totalPromptTokens = AtomicLong(0)
    private val totalCachedTokens = AtomicLong(0)
    private val totalCacheCreated = AtomicLong(0)
    private val totalCalls = AtomicLong(0)

    /**
     * 上报一次 LLM 调用的 cache 数据。
     *
     * @param provider provider 名(如 "anthropic"、"openai")
     * @param promptTokens 本次 prompt token 数
     * @param cachedTokens 本次 cache 命中 token 数(Anthropic cache_read / OpenAI cached / DeepSeek hit)
     * @param cacheCreatedTokens 本次新写入 cache 的 token 数(仅 Anthropic)
     */
    fun recordCall(
        provider: String,
        promptTokens: Int,
        cachedTokens: Int,
        cacheCreatedTokens: Int = 0
    ) {
        if (promptTokens <= 0) return
        totalCalls.incrementAndGet()
        totalPromptTokens.addAndGet(promptTokens.toLong())
        totalCachedTokens.addAndGet(cachedTokens.toLong())
        totalCacheCreated.addAndGet(cacheCreatedTokens.toLong())
        Log.d(TAG, "record provider=$provider prompt=$promptTokens cached=$cachedTokens created=$cacheCreatedTokens")
    }

    /**
     * 打印累计命中率统计(供 logcat 调试)。
     */
    fun logStats(provider: String? = null) {
        val calls = totalCalls.get()
        if (calls == 0L) {
            Log.d(TAG, "暂无 cache 统计(从未调用 recordCall)")
            return
        }
        val prompt = totalPromptTokens.get()
        val cached = totalCachedTokens.get()
        val created = totalCacheCreated.get()
        val hitRate = if (prompt > 0) (cached * 100.0 / prompt) else 0.0
        val prefix = if (provider != null) "provider=$provider " else ""
        Log.i(TAG, "$prefix" +
            "累计: calls=$calls, prompt=$prompt tokens, " +
            "cached=$cached (${"%.1f".format(hitRate)}%), created=$created")
    }

    /**
     * 获取当前命中率(0.0~1.0),供 UI 显示。
     */
    fun cacheHitRate(): Float {
        val prompt = totalPromptTokens.get()
        val cached = totalCachedTokens.get()
        return if (prompt > 0) cached.toFloat() / prompt else 0f
    }

    /**
     * 重置累计统计(测试或调试时用)。
     */
    fun reset() {
        totalPromptTokens.set(0)
        totalCachedTokens.set(0)
        totalCacheCreated.set(0)
        totalCalls.set(0)
    }
}