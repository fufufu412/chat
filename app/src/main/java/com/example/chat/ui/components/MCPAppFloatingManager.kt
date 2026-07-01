package com.example.chat.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebView
import com.example.chat.ui.chat.adapter.MCPAppMessageViewHolder

/**
 * MCP App 悬浮窗状态管理器
 *
 * @deprecated 已被 SplitViewEngine 替代，分屏模式取代悬浮窗模式
 * 保留此类以兼容可能的非 MCP App 调用方
 */
@Deprecated("Use SplitViewEngine instead", ReplaceWith("SplitViewEngine"))
class MCPAppFloatingManager private constructor() {

    /** messageId → 悬浮窗 View */
    private val floatingViews = mutableMapOf<String, MCPAppFloatingView>()

    /** messageId → 持有的 ViewHolder（用于还原时回调） */
    private val viewHolderMap = mutableMapOf<String, MCPAppMessageViewHolder>()

    /** 宿主 Activity 的根布局 */
    private var rootView: ViewGroup? = null

    companion object {
        private const val TAG = "MCPAppFloatingManager"

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: MCPAppFloatingManager? = null

        fun getInstance(): MCPAppFloatingManager {
            return instance ?: synchronized(this) {
                instance ?: MCPAppFloatingManager().also { instance = it }
            }
        }
    }

    /**
     * 绑定到 Activity 的根布局
     */
    fun attachToRoot(activity: Activity) {
        rootView = activity.findViewById(android.R.id.content) as? ViewGroup
    }

    /**
     * Activity 销毁时还原所有悬浮窗
     */
    fun onActivityDestroy() {
        val ids = floatingViews.keys.toList()
        for (id in ids) {
            restoreFromFloat(id)
        }
        rootView = null
    }

    /**
     * 更新 ViewHolder 引用（ViewHolder 复用时调用）
     */
    fun updateViewHolder(messageId: String, viewHolder: MCPAppMessageViewHolder) {
        viewHolderMap[messageId] = viewHolder
    }

    /**
     * 判断某条消息是否处于悬浮状态
     */
    fun isFloating(messageId: String): Boolean = floatingViews.containsKey(messageId)

    /**
     * 将 WebView 悬浮化
     *
     * @param messageId 消息 ID
     * @param webView 要悬浮的 WebView
     * @param appName 应用名称
     * @param viewHolder 持有的 ViewHolder（用于还原）
     */
    fun makeFloating(
        messageId: String,
        webView: WebView,
        appName: String,
        viewHolder: MCPAppMessageViewHolder
    ) {
        if (floatingViews.containsKey(messageId)) {
            Log.w(TAG, "Already floating: $messageId")
            return
        }

        val root = rootView ?: run {
            Log.e(TAG, "Root view not attached, cannot float")
            return
        }

        val floatingView = MCPAppFloatingView(root.context, appName, messageId).apply {
            onRestore = { id -> restoreFromFloat(id) }
            onClose = { id -> closeFloat(id) }
            attachWebView(webView)
        }

        root.addView(floatingView)
        floatingViews[messageId] = floatingView
        viewHolderMap[messageId] = viewHolder

        Log.d(TAG, "WebView floated, messageId=$messageId")
    }

    /**
     * 从悬浮窗还原 WebView 到消息气泡
     */
    fun restoreFromFloat(messageId: String) {
        val floatingView = floatingViews.remove(messageId) ?: return
        val viewHolder = viewHolderMap.remove(messageId)

        val webView = floatingView.detachWebView()

        // 从根布局移除悬浮窗
        (floatingView.parent as? ViewGroup)?.removeView(floatingView)

        // 通知 ViewHolder 还原
        if (webView != null && viewHolder != null) {
            viewHolder.onWebViewRestored(webView)
        }

        Log.d(TAG, "WebView restored, messageId=$messageId")
    }

    /**
     * 关闭悬浮窗（不还原到消息气泡，直接隐藏）
     */
    fun closeFloat(messageId: String) {
        val floatingView = floatingViews.remove(messageId) ?: return
        val viewHolder = viewHolderMap.remove(messageId)

        val webView = floatingView.detachWebView()

        // 从根布局移除悬浮窗
        (floatingView.parent as? ViewGroup)?.removeView(floatingView)

        // 通知 ViewHolder 关闭
        if (webView != null && viewHolder != null) {
            viewHolder.onWebViewRestored(webView)
        }

        Log.d(TAG, "Floating window closed, messageId=$messageId")
    }

    /**
     * 获取悬浮中的 WebView（用于全屏等操作）
     */
    fun getFloatingWebView(messageId: String): WebView? {
        return floatingViews[messageId]?.currentWebView
    }
}
