package com.example.chat.ui.chat.mcpapp.view

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.bumptech.glide.Glide
import com.example.chat.R

/**
 * MCP App 卡片 Overlay 区域
 *
 * 职责：管理 4 种互斥的蒙版视图
 * - Split overlay（内容已分屏）
 * - Error overlay（加载失败）
 * - Expired overlay（TTL 过期 / 缓存过期）
 * - Closed overlay（用户主动关闭）
 *
 * 互斥规则：
 * - 任一时刻只显示一个 overlay（其他全部 GONE）
 * - 嵌入模式时由 ViewHolder 通过 [showXxx] / [hideAll] 切换
 *
 * 持有视图：
 * - splitOverlay（含 btnRestoreFromSplit）
 * - errorContainer（含 textError / btnRetry）
 * - expiredOverlay（含 imageExpiredGif）
 * - closedOverlay（含 imageClosedGif）
 */
class McpAppOverlayView(
    private val splitOverlay: View,
    private val btnRestoreFromSplit: View,
    private val errorContainer: View,
    private val textError: TextView,
    private val btnRetry: View,
    private val expiredOverlay: View,
    private val imageExpiredGif: ImageView,
    private val closedOverlay: View,
    private val imageClosedGif: ImageView
) {

    /**
     * 隐藏所有 overlay
     */
    fun hideAll() {
        splitOverlay.visibility = View.GONE
        errorContainer.visibility = View.GONE
        expiredOverlay.visibility = View.GONE
        closedOverlay.visibility = View.GONE
    }

    /**
     * 显示"内容已分屏"overlay
     * @param alpha 透明度（用于淡入动画）
     * @param onRestore 还原按钮点击回调
     */
    fun showSplit(alpha: Float = 1f, onRestore: () -> Unit) {
        hideAll()
        splitOverlay.visibility = View.VISIBLE
        splitOverlay.alpha = alpha
        btnRestoreFromSplit.setOnClickListener { onRestore() }
    }

    /**
     * 设置"分屏还原"按钮的淡入动画（用于 addSplitPane 后的过渡）
     */
    fun animateSplitFadeIn(durationMs: Long = 200L) {
        splitOverlay.visibility = View.VISIBLE
        splitOverlay.alpha = 0f
        splitOverlay.animate()
            .alpha(1f)
            .setDuration(durationMs)
            .start()
    }

    /**
     * 显示"已关闭"蒙版
     * @param gifResId 状态 GIF 资源
     * @param onReconnect 重新连接按钮点击回调（由调用方绑定到 btnClose 重连逻辑）
     */
    fun showClosed(gifResId: Int = R.raw.nothing) {
        hideAll()
        closedOverlay.visibility = View.VISIBLE
        closedOverlay.animate().cancel()
        closedOverlay.alpha = 0f
        closedOverlay.animate()
            .alpha(1f)
            .setDuration(200L)
            .start()
        Glide.with(imageClosedGif.context)
            .asGif()
            .load(gifResId)
            .dontTransform()
            .into(imageClosedGif)
    }

    /**
     * 隐藏"已关闭"蒙版
     */
    fun hideClosed() {
        closedOverlay.animate().cancel()
        closedOverlay.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction { closedOverlay.visibility = View.GONE }
            .start()
    }

    /**
     * 显示"已过期"蒙版
     */
    fun showExpired(gifResId: Int = R.raw.nothing) {
        hideAll()
        expiredOverlay.visibility = View.VISIBLE
        expiredOverlay.animate().cancel()
        expiredOverlay.alpha = 0f
        expiredOverlay.animate()
            .alpha(1f)
            .setDuration(200L)
            .start()
        Glide.with(imageExpiredGif.context)
            .asGif()
            .load(gifResId)
            .dontTransform()
            .into(imageExpiredGif)
    }

    /**
     * 隐藏"已过期"蒙版（带淡出动画）
     */
    fun hideExpired(animate: Boolean = true) {
        if (!animate) {
            expiredOverlay.visibility = View.GONE
            return
        }
        expiredOverlay.animate().cancel()
        expiredOverlay.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction { expiredOverlay.visibility = View.GONE }
            .start()
    }

    /**
     * 直接设置 expiredOverlay 可见性（无动画），用于 Payload 更新
     */
    fun setExpiredVisible(visible: Boolean) {
        if (visible) {
            expiredOverlay.visibility = View.VISIBLE
            expiredOverlay.alpha = 1f
        } else {
            expiredOverlay.visibility = View.GONE
        }
    }

    /**
     * 显示"错误"蒙版
     */
    fun showError(message: String) {
        hideAll()
        errorContainer.visibility = View.VISIBLE
        textError.text = message
    }

    /**
     * 设置重试按钮点击回调
     */
    fun setOnRetryClick(action: () -> Unit) {
        btnRetry.setOnClickListener { action() }
    }

    /**
     * 标记 expiredOverlay 是否应该可见（用于 Payload 更新判断）
     */
    fun isExpiredVisible(): Boolean = expiredOverlay.visibility == View.VISIBLE
}
