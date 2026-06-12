package com.example.chat.ui.chat

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 聊天列表滚动状态管理器
 *
 * 通过 OnScrollListener 实时追踪用户是否在列表底部，
 * 替代 submitList 前的临时 wasAtBottom 计算。
 *
 * 设计原则：
 * - 只有最后一个 item **完全可见** 才判定为"在底部"
 * - 区分"用户主动上滑"和"新消息推挤导致离开底部"
 * - 用户滚回底部时自动清除 userLeftBottom 标记
 */
class ScrollStateManager(
    private val recyclerView: RecyclerView,
    private val bottomThreshold: Int = 1  // 最后1个item完全可见 = 在底部
) {
    /** 用户是否在底部（可接收自动滚动） */
    var isUserAtBottom: Boolean = true
        private set

    /** 用户是否主动上滑离开底部 */
    var userLeftBottom: Boolean = false
        private set

    /** 用户滚回底部的回调 */
    var onUserReturnBottom: (() -> Unit)? = null

    private val layoutManager: LinearLayoutManager?
        get() = recyclerView.layoutManager as? LinearLayoutManager

    init {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                updateBottomState(dy)
            }

            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                // 惯性滚动结束时更新状态
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateBottomStateOnIdle()
                }
            }
        })
    }

    /**
     * 滚动时更新底部状态
     */
    private fun updateBottomState(dy: Int) {
        val lm = layoutManager ?: return
        val totalItems = recyclerView.adapter?.itemCount ?: 0
        if (totalItems == 0) {
            isUserAtBottom = true
            userLeftBottom = false
            return
        }

        val lastCompletelyVisible = lm.findLastCompletelyVisibleItemPosition()
        val wasAtBottom = isUserAtBottom
        isUserAtBottom = lastCompletelyVisible >= totalItems - bottomThreshold

        // 用户上滑离开底部（dy < 0 表示向上滚动）
        if (wasAtBottom && !isUserAtBottom && dy < 0) {
            userLeftBottom = true
        }
        // 用户滚回底部
        if (!wasAtBottom && isUserAtBottom) {
            userLeftBottom = false
            onUserReturnBottom?.invoke()
        }
    }

    /**
     * 滚动停止时更新状态（处理惯性滚动结束的情况）
     */
    private fun updateBottomStateOnIdle() {
        val lm = layoutManager ?: return
        val totalItems = recyclerView.adapter?.itemCount ?: 0
        if (totalItems == 0) {
            isUserAtBottom = true
            userLeftBottom = false
            return
        }

        val lastCompletelyVisible = lm.findLastCompletelyVisibleItemPosition()
        val wasAtBottom = isUserAtBottom
        isUserAtBottom = lastCompletelyVisible >= totalItems - bottomThreshold

        if (!wasAtBottom && isUserAtBottom) {
            userLeftBottom = false
            onUserReturnBottom?.invoke()
        }
    }

    /**
     * 首次加载完成时重置状态
     */
    fun onInitialLoadComplete() {
        isUserAtBottom = true
        userLeftBottom = false
    }

    /**
     * 外部强制标记为在底部（用于 scrollToBottom 执行后）
     */
    fun markAtBottom() {
        isUserAtBottom = true
        userLeftBottom = false
    }
}
