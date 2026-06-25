package com.example.chat.ui.chat.widget

import android.annotation.SuppressLint
import android.app.Activity
import android.util.Log
import android.view.ViewGroup
import com.example.chat.ui.chat.adapter.TypingMessageViewHolder

/**
 * 终端悬浮窗状态管理器（单例）
 *
 * 设计：参考 MCPAppFloatingManager
 * - 不移动 terminalCard（避免 ConstraintLayout.LayoutParams ↔ FrameLayout.LayoutParams 类型问题）
 * - 悬浮时由 TypingMessageViewHolder 隐藏 terminalCard 并创建独立的悬浮窗
 * - 悬浮窗与 terminalCard 共享同一份 streamLog，TypingMessageViewHolder 同时渲染两边
 * - 还原时销毁悬浮窗、显示 terminalCard
 */
class TerminalFloatingManager private constructor() {

    /** messageId → 悬浮窗 View */
    private val floatingViews = mutableMapOf<String, TerminalFloatingView>()

    /** messageId → 持有的 ViewHolder（用于还原时回调） */
    private val viewHolderMap = mutableMapOf<String, TypingMessageViewHolder>()

    /** 宿主 Activity 的根布局 */
    private var rootView: ViewGroup? = null

    companion object {
        private const val TAG = "TerminalFloatingManager"

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: TerminalFloatingManager? = null

        fun getInstance(): TerminalFloatingManager {
            return instance ?: synchronized(this) {
                instance ?: TerminalFloatingManager().also { instance = it }
            }
        }
    }

    fun attachToRoot(activity: Activity) {
        rootView = activity.findViewById(android.R.id.content) as? ViewGroup
    }

    fun onActivityDestroy() {
        val ids = floatingViews.keys.toList()
        for (id in ids) {
            restoreFromFloat(id)
        }
        rootView = null
    }

    fun updateViewHolder(messageId: String, viewHolder: TypingMessageViewHolder) {
        viewHolderMap[messageId] = viewHolder
    }

    fun isFloating(messageId: String): Boolean = floatingViews.containsKey(messageId)

    /**
     * 创建悬浮窗（不移动任何 view）
     *
     * @param messageId 消息 ID
     * @param viewHolder 持有的 ViewHolder
     * @param initialLines 初始内容（用于首次渲染）
     * @param initialTitle 初始标题（与原 terminalCard 当前标题同步：Connecting / Thinking）
     */
    fun makeFloating(
        messageId: String,
        viewHolder: TypingMessageViewHolder,
        initialLines: List<ThinkingStreamLog.Line> = emptyList(),
        initialTitle: String = "Connecting…"
    ) {
        if (floatingViews.containsKey(messageId)) {
            Log.w(TAG, "Already floating: $messageId")
            return
        }

        val root = rootView ?: run {
            Log.e(TAG, "Root view not attached, cannot float")
            return
        }

        val floatingView = TerminalFloatingView(root.context, messageId).apply {
            onRestore = { id -> restoreFromFloat(id) }
            setTitle(initialTitle)  // 首次创建时直接设置正确标题
        }
        floatingView.alpha = 0f
        if (initialLines.isNotEmpty()) {
            floatingView.renderContent(initialLines)
        }

        root.addView(floatingView)
        floatingViews[messageId] = floatingView
        viewHolderMap[messageId] = viewHolder

        // 淡入
        floatingView.animate()
            .alpha(1f)
            .setDuration(220L)
            .start()

        Log.d(TAG, "Terminal floated, messageId=$messageId, initialTitle=$initialTitle")
    }

    /**
     * 销毁悬浮窗（不修改 ViewHolder 中的 terminalCard，因为 terminalCard 始终在 binding.root 中）
     */
    fun restoreFromFloat(messageId: String) {
        val floatingView = floatingViews.remove(messageId) ?: return
        val viewHolder = viewHolderMap.remove(messageId)

        // 淡出后从根布局移除
        floatingView.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                (floatingView.parent as? ViewGroup)?.removeView(floatingView)
            }
            .start()

        // 通知 ViewHolder 还原（重置 isFloating + 显示 terminalCard）
        viewHolder?.onTerminalCardRestored()

        Log.d(TAG, "Terminal restored, messageId=$messageId")
    }

    /**
     * 实时更新悬浮窗内容（由 TypingMessageViewHolder.forceRender 调用）
     */
    fun updateFloatingContent(messageId: String, lines: List<ThinkingStreamLog.Line>, preserveScroll: Boolean = false) {
        val floatingView = floatingViews[messageId] ?: return
        floatingView.renderContent(lines, preserveScroll)
    }

    /**
     * 实时更新悬浮窗标题（与原 terminalCard 状态同步：Connecting / Thinking）
     */
    fun updateFloatingTitle(messageId: String, title: String) {
        val floatingView = floatingViews[messageId] ?: return
        floatingView.setTitle(title)
    }
}
