package com.example.chat.core.protocol.mcpapps.scroll

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import com.google.gson.Gson

/**
 * WebView 滚动状态持久化管理器
 *
 * 职责：
 * - 按 instanceId 保存/恢复/清除滚动状态（JSON 字符串）
 * - 全屏切换前自动保存，切换后延迟恢复
 *
 * 设计为独立组件，与 WebView 生命周期解耦。
 */
class ScrollStateManager(
    private val findWebView: (String) -> WebView?,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "ScrollStateManager"
        private const val RESTORE_DELAY_MS = 100L
    }

    private val scrollStates = mutableMapOf<String, String>()

    /**
     * 保存 WebView 滚动状态
     * @param instanceId 实例 ID
     */
    fun save(instanceId: String) {
        val webView = findWebView(instanceId) ?: return

        webView.evaluateJavascript("window.MCPApps.saveScrollState()") { result ->
            if (result != "null" && result.isNotBlank()) {
                // 移除 JSON 字符串的引号
                val jsonString = result.trim('"').replace("\\\"", "\"")
                scrollStates[instanceId] = jsonString
                Log.d(TAG, "save: saved for $instanceId, length=${jsonString.length}")
            }
        }
    }

    /**
     * 恢复 WebView 滚动状态
     * @param instanceId 实例 ID
     * @param animate 是否使用动画过渡
     */
    fun restore(instanceId: String, animate: Boolean = true) {
        val webView = findWebView(instanceId) ?: return
        val savedState = scrollStates[instanceId] ?: return

        // 使用 Gson 安全序列化，避免字符串拼接导致的 JS 注入风险
        val safeStateJson = gson.toJson(savedState)
        val optionsJson = if (animate) "{\"animate\":true,\"duration\":200}" else "{}"
        val jsCode = "window.MCPApps.restoreScrollState($safeStateJson, $optionsJson)"

        webView.evaluateJavascript(jsCode) { result ->
            Log.d(TAG, "restore: restored for $instanceId, result=$result")
        }
    }

    /**
     * 清除滚动状态
     * @param instanceId 实例 ID，为 null 时清除所有
     */
    fun clear(instanceId: String? = null) {
        if (instanceId != null) {
            scrollStates.remove(instanceId)
            Log.d(TAG, "clear: cleared for $instanceId")
        } else {
            scrollStates.clear()
            Log.d(TAG, "clear: cleared all")
        }
    }

    /**
     * 全屏切换前保存滚动状态（内部方法）
     */
    fun saveBeforeFullscreen(instanceId: String) {
        save(instanceId)
    }

    /**
     * 全屏切换后恢复滚动状态（内部方法，延迟等待布局完成）
     */
    fun restoreAfterFullscreen(instanceId: String) {
        Handler(Looper.getMainLooper()).postDelayed({
            restore(instanceId, animate = true)
        }, RESTORE_DELAY_MS)
    }

    /**
     * 销毁时清理（外部调用，移除某实例的状态）
     */
    fun clearFor(instanceId: String) {
        scrollStates.remove(instanceId)
    }
}
