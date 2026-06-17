package com.example.chat.ui.chat

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 自动滚动控制器
 *
 * 监听数据变化，结合 ScrollStateManager 的用户位置状态决定是否自动滚动。
 * 替代旧的 post + postDelayed 硬编码延迟模式。
 *
 * 核心策略：
 * - 新消息插入 + 用户在底部 → 立即滚动（仅图片加载需一次 300ms 修正）
 * - 新消息插入 + 用户不在底部 → 不滚动，通知显示 Badge
 * - 流式内容更新 → 150ms 节流滚动
 * - 用户滚回底部 → 自动隐藏 Badge
 */
class AutoScrollController(
    private val recyclerView: RecyclerView,
    private val scrollStateManager: ScrollStateManager,
    private val onNewMessageWhileAway: (count: Int) -> Unit
) {
    private val layoutManager: LinearLayoutManager?
        get() = recyclerView.layoutManager as? LinearLayoutManager

    /** 流式更新滚动节流：最近一次滚动时间 */
    private var lastStreamingScrollTime = 0L

    /** 流式滚动节流间隔 */
    private var streamingThrottleMs = 150L

    /** 用户不在底部时累积的新消息数 */
    private var pendingMessageCount = 0

    init {
        // 监听用户滚回底部 → 重置计数
        scrollStateManager.onUserReturnBottom = {
            resetPendingCount()
        }
    }

    /**
     * 新消息插入时调用（由 AdapterDataObserver.onItemRangeInserted 驱动）
     *
     * @param positionStart 插入起始位置
     * @param itemCount 插入数量
     */
    fun onItemsInserted(positionStart: Int, itemCount: Int) {
        val adapter = recyclerView.adapter ?: return
        val isAtEnd = positionStart + itemCount >= adapter.itemCount

        if (!isAtEnd) return  // 新消息不在尾部（如历史消息加载）→ 不处理

        if (scrollStateManager.isUserAtBottom) {
            // 用户在底部 + 新消息在尾部 → 立即滚动
            scrollToBottom()
        } else {
            // 用户不在底部 + 新消息在尾部 → 显示提示
            pendingMessageCount += itemCount
            onNewMessageWhileAway(pendingMessageCount)
        }
    }

    /**
     * 流式内容更新时调用（同一条消息 content 变化，如 bot 回复流式输出）
     * 使用节流策略，避免高频滚动
     */
    fun onStreamingUpdate() {
        if (!scrollStateManager.isUserAtBottom) return

        val now = System.currentTimeMillis()
        if (now - lastStreamingScrollTime < streamingThrottleMs) return
        lastStreamingScrollTime = now

        scrollToBottom()
    }

    /**
     * 首次加载消息时调用
     */
    fun onInitialLoad() {
        scrollToBottom()
        scrollStateManager.onInitialLoadComplete()
    }

    /**
     * 用户点击"新消息"按钮时调用
     */
    fun onScrollToBottomRequested() {
        scrollToBottom()
        resetPendingCount()
        scrollStateManager.markAtBottom()
    }

    /**
     * 重置新消息计数
     */
    fun resetPendingCount() {
        pendingMessageCount = 0
    }

    /**
     * 滚动到底部
     *
     * 即时滚动一次 + 延迟修正一次（处理图片/GIF 异步加载导致的高度变化）。
     * 相比旧方案（双重 post + 3 次 postDelayed），减少了延迟次数和总等待时间。
     */
    private fun scrollToBottom() {
        val lm = layoutManager ?: return
        val itemCount = recyclerView.adapter?.itemCount ?: 0
        if (itemCount == 0) return

        val lastPosition = itemCount - 1

        // 第一次：立即滚动到最新消息
        lm.scrollToPositionWithOffset(lastPosition, 0)

        // 第二次：延迟修正，等待图片/GIF 加载完成后重新调整滚动位置
        recyclerView.postDelayed({
            lm.scrollToPositionWithOffset(lastPosition, 0)
        }, 300)
    }
}
