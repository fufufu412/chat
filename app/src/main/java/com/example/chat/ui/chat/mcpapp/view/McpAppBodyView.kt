package com.example.chat.ui.chat.mcpapp.view

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.webkit.WebView
import android.widget.FrameLayout
import com.example.chat.R

/**
 * MCP App 卡片 Body 区域
 *
 * 职责：管理"内容容器"（webView + 骨架屏 + 动画）的展示
 * - 内容容器整体可见性（折叠/展开）
 * - 骨架屏的显示/隐藏/动画
 * - 骨架屏 30s 超时机制
 * - WebView attach/detach 到容器
 *
 * 持有视图：
 * - contentContainer（外层 FrameLayout，决定卡片整体高度 400dp）
 * - webViewContainer（实际承载 WebView 的容器）
 * - skeletonContainer（骨架屏）
 */
class McpAppBodyView(
    private val contentContainer: View,
    private val webViewContainer: FrameLayout,
    private val skeletonContainer: ViewGroup
) {

    private var skeletonTimeoutRunnable: Handler? = null
    private var onSkeletonTimeout: (() -> Unit)? = null

    /**
     * 设置内容容器整体可见性（折叠时隐藏整个 webView 区域）
     */
    fun setContentVisible(visible: Boolean) {
        contentContainer.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /**
     * 显示骨架屏并启动闪烁动画
     */
    fun showSkeleton() {
        skeletonContainer.visibility = View.VISIBLE
        skeletonContainer.alpha = 1f

        val shimmerAnim = AnimationUtils.loadAnimation(
            skeletonContainer.context,
            R.anim.skeleton_shimmer
        )
        for (i in 0 until skeletonContainer.childCount) {
            val child = skeletonContainer.getChildAt(i)
            child?.clearAnimation()
            child?.startAnimation(shimmerAnim)
        }
    }

    /**
     * 停止骨架屏闪烁动画
     */
    fun stopSkeletonAnimation() {
        for (i in 0 until skeletonContainer.childCount) {
            skeletonContainer.getChildAt(i)?.clearAnimation()
        }
    }

    /**
     * 隐藏骨架屏
     */
    fun hideSkeleton() {
        stopSkeletonAnimation()
        cancelSkeletonTimeout()
        skeletonContainer.visibility = View.GONE
    }

    /**
     * 启动 30s 超时机制：超时后强制隐藏骨架屏并回调
     * @param onTimeout 超时回调（在主线程上调用）
     */
    fun scheduleSkeletonTimeout(onTimeout: () -> Unit) {
        cancelSkeletonTimeout()
        onSkeletonTimeout = onTimeout
        skeletonTimeoutRunnable = Handler(Looper.getMainLooper()).apply {
            postDelayed({
                onSkeletonTimeout?.invoke()
                skeletonTimeoutRunnable = null
            }, SKELETON_TIMEOUT_MS)
        }
    }

    fun cancelSkeletonTimeout() {
        skeletonTimeoutRunnable?.removeCallbacksAndMessages(null)
        skeletonTimeoutRunnable = null
    }

    /**
     * 将 WebView 附着到 webViewContainer
     */
    fun attachWebView(webView: WebView) {
        webViewContainer.removeAllViews()
        webViewContainer.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    /**
     * 从 webViewContainer 分离 WebView
     */
    fun detachWebView(): WebView? {
        val wv = webViewContainer.getChildAt(0) as? WebView
        webViewContainer.removeAllViews()
        return wv
    }

    /**
     * 容器中当前持有的 WebView（不 detach）
     */
    fun currentWebView(): WebView? =
        webViewContainer.getChildAt(0) as? WebView

    /**
     * 设置 webViewContainer 透明度（用于淡入淡出）
     */
    fun setWebViewAlpha(alpha: Float) {
        webViewContainer.alpha = alpha
    }

    fun setWebViewVisible(visible: Boolean) {
        webViewContainer.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun isWebViewContainerVisible(): Boolean =
        webViewContainer.visibility == View.VISIBLE

    companion object {
        private const val SKELETON_TIMEOUT_MS = 30_000L
    }
}
