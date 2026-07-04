package com.example.chat.ui.chat.mcpapp.view

import android.widget.ImageButton
import com.example.chat.R

/**
 * MCP App 卡片 Action Bar
 *
 * 职责：管理右上角 3 个按钮（全屏 / 分屏 / 关闭）
 * - 全屏按钮：进入全屏对话框
 * - 分屏按钮：进入分屏面板
 * - 关闭按钮：关闭 MCP App 卡片（可切换为"重新连接"图标）
 *
 * 注意：本类只负责按钮的事件分发和图标切换，
 * 实际业务逻辑（全屏/分屏/关闭的完整流程）由 ViewHolder 协调。
 *
 * 持有视图：
 * - btnFullscreen
 * - btnFloat
 * - btnClose
 */
class McpAppActionBarView(
    private val btnFullscreen: ImageButton,
    private val btnFloat: ImageButton,
    private val btnClose: ImageButton
) {

    /**
     * 设置全屏按钮点击回调
     */
    fun setOnFullscreenClick(action: () -> Unit) {
        btnFullscreen.setOnClickListener { action() }
    }

    /**
     * 设置分屏按钮点击回调
     */
    fun setOnSplitClick(action: () -> Unit) {
        btnFloat.setOnClickListener { action() }
    }

    /**
     * 设置关闭按钮点击回调
     */
    fun setOnCloseClick(action: () -> Unit) {
        btnClose.setOnClickListener { action() }
    }

    /**
     * 将关闭按钮图标变为"刷新"（用于 expired/closed overlay 状态）
     */
    fun setCloseIconAsRefresh() {
        btnClose.setImageResource(R.drawable.ic_refresh)
    }

    /**
     * 恢复关闭按钮图标为"关闭"
     */
    fun setCloseIconAsClose() {
        btnClose.setImageResource(R.drawable.ic_close)
    }

    /**
     * 清除所有按钮的点击监听器
     */
    fun clearListeners() {
        btnFullscreen.setOnClickListener(null)
        btnFloat.setOnClickListener(null)
        btnClose.setOnClickListener(null)
    }
}
