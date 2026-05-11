package com.example.chat.ui.floating.submanagers

import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.ui.floating.adapter.TimelineAdapter
import com.example.chat.ui.floating.animation.FloatingChatAnimations
import com.example.chat.ui.floating.model.AiStatus
import com.example.chat.ui.floating.model.FloatingChatUiState
import com.example.chat.ui.floating.model.TimelineItem

/**
 * AI 面板时间线管理器
 *
 * 负责：
 * - 时间线 RecyclerView 管理
 * - 时间线项目更新
 * - 状态文字更新
 */
class PanelTimelineManager(
    private val getFloatingView: () -> View?,
    private val getUiState: () -> FloatingChatUiState
) {
    companion object {
        private const val TAG = "PanelTimelineManager"
    }

    private var timelineAdapter: TimelineAdapter? = null

    /**
     * 初始化时间线
     */
    fun initTimeline(recyclerView: RecyclerView?) {
        timelineAdapter = TimelineAdapter()
        recyclerView?.layoutManager = LinearLayoutManager(recyclerView.context)
        recyclerView?.adapter = timelineAdapter
    }

    /**
     * 更新时间线
     */
    fun updateTimeline(items: List<TimelineItem>) {
        timelineAdapter?.submitList(items)

        getFloatingView()?.let { view ->
            val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerTimeline)
            recyclerView?.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE

            if (items.isNotEmpty()) {
                recyclerView?.post {
                    recyclerView?.smoothScrollToPosition(items.size)
                }
            }
        }
    }

    /**
     * 更新状态文字
     */
    fun updateStatusView(state: FloatingChatUiState) {
        getFloatingView()?.findViewById<TextView>(R.id.textStatus)?.let { statusView ->
            statusView.text = when (state.aiStatus) {
                AiStatus.IDLE -> "在线"
                AiStatus.THINKING -> "思考中..."
                AiStatus.EXECUTING -> "执行中..."
            }
            val color = when (state.aiStatus) {
                AiStatus.IDLE -> "#10B981"
                AiStatus.THINKING -> "#8B9DC3"  // 莫兰迪蓝
                AiStatus.EXECUTING -> "#B8A99A"  // 莫兰迪棕
            }
            statusView.setTextColor(android.graphics.Color.parseColor(color))
        }
    }

    /**
     * 更新思考状态动画
     */
    fun updateThinkingAnimation(isThinking: Boolean) {
        getFloatingView()?.let { view ->
            if (isThinking) {
                FloatingChatAnimations.startThinkingAnimation(view)
            } else {
                FloatingChatAnimations.stopThinkingAnimation(view)
            }
        }
    }

    /**
     * 获取时间线适配器
     */
    fun getTimelineAdapter(): TimelineAdapter? = timelineAdapter
}