package com.example.chat.ui.floating

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.ui.floating.model.FloatingChatUiState
import com.example.chat.ui.floating.model.FloatingChatMessage
import com.example.chat.ui.floating.model.TimelineItem
import com.example.chat.ui.floating.adapter.SidebarAdapter
import com.example.chat.ui.floating.adapter.SidebarSummaryItem
import com.example.chat.ui.floating.adapter.TimelineAdapter
import com.example.chat.ui.floating.animation.FloatingChatAnimations
import com.example.chat.ui.floating.util.Constants
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 侧边栏管理器
 */
class SidebarManager(
    private val context: Context,
    private val getFloatingView: () -> View?,
    private val getTimelineAdapter: () -> TimelineAdapter?
) {
    companion object {
        private const val TAG = "SidebarManager"
    }

    // 侧边栏适配器
    private var sidebarAdapter: SidebarAdapter? = null

    // 侧边栏是否展开
    private var isSidebarOpen = false

    // 用户消息位置映射 (messageId -> position)
    private val messagePositionMap = mutableMapOf<String, Int>()

    /**
     * 初始化侧边栏
     */
    fun init(view: View, uiState: MutableStateFlow<FloatingChatUiState>) {
        val recyclerSidebar = view.findViewById<RecyclerView>(R.id.recyclerSidebar)
        sidebarAdapter = SidebarAdapter { item ->
            // 点击摘要项，跳转到对应消息位置
            val position = messagePositionMap[item.messageId]
            if (position != null) {
                view.findViewById<RecyclerView>(R.id.recyclerTimeline)?.smoothScrollToPosition(position)
                // 关闭侧边栏
                toggleSidebar(view, false)
            }
        }
        recyclerSidebar?.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
        recyclerSidebar?.adapter = sidebarAdapter

        // 侧边栏展开按钮
        view.findViewById<ImageButton>(R.id.btnToggleSidebar)?.setOnClickListener {
            toggleSidebar(view, !isSidebarOpen)
        }

        // 关闭侧边栏按钮
        view.findViewById<ImageButton>(R.id.btnCloseSidebar)?.setOnClickListener {
            toggleSidebar(view, false)
        }

        // 点击主内容区域关闭侧边栏
        view.findViewById<LinearLayout>(R.id.mainContentArea)?.setOnClickListener {
            if (isSidebarOpen) {
                toggleSidebar(view, false)
            }
        }

        // 点击时间线区域关闭侧边栏
        view.findViewById<RecyclerView>(R.id.recyclerTimeline)?.setOnTouchListener { _, event ->
            if (isSidebarOpen && event.action == MotionEvent.ACTION_DOWN) {
                toggleSidebar(view, false)
                true
            } else {
                false
            }
        }
    }

    /**
     * 切换侧边栏
     */
    fun toggleSidebar(view: View, open: Boolean) {
        val sidebarContainer = view.findViewById<LinearLayout>(R.id.sidebarContainer) ?: return
        val mainContentArea = view.findViewById<LinearLayout>(R.id.mainContentArea) ?: return

        if (open == isSidebarOpen) return

        isSidebarOpen = open

        // 使用 FloatingChatAnimations 的动画方法
        val sidebarWidth = Constants.SIDEBAR_WIDTH_DP * view.resources.displayMetrics.density
        FloatingChatAnimations.animateSidebar(
            sidebarContainer = sidebarContainer,
            mainContentArea = mainContentArea,
            sidebarWidth = sidebarWidth,
            open = open
        ) {
            if (!open) {
                sidebarContainer.visibility = View.GONE
            }
        }
    }

    /**
     * 更新侧边栏内容
     */
    fun updateSidebar(items: List<TimelineItem>) {
        // 更新消息位置映射和侧边栏摘要
        messagePositionMap.clear()
        val sidebarItems = mutableListOf<SidebarSummaryItem>()
        items.forEachIndexed { index, item ->
            if (item is TimelineItem.UserMessage) {
                messagePositionMap[item.id] = index
                // 生成摘要
                val maxLen = Constants.SIDEBAR_SUMMARY_MAX_LENGTH
                val summary = item.content.take(maxLen) + if (item.content.length > maxLen) "..." else ""
                sidebarItems.add(
                    SidebarSummaryItem(
                        id = "sidebar_${item.id}",
                        messageId = item.id,
                        summary = summary,
                        timestamp = item.timestamp
                    )
                )
            }
        }
        sidebarAdapter?.submitList(sidebarItems)

        // 侧边栏展开按钮：只有有用户消息时才显示
        getFloatingView()?.findViewById<ImageButton>(R.id.btnToggleSidebar)?.let { btn ->
            btn.visibility = if (sidebarItems.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    /**
     * 是否展开
     */
    fun isOpen(): Boolean = isSidebarOpen
}
