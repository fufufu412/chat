package com.example.chat.ui.chat.widget

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.example.chat.R

/**
 * 任务堆叠容器
 *
 * 职责：
 * - 管理多个 TaskCardView 的堆叠显示
 * - 最多显示 4 个任务卡片
 * - 超出部分显示 "+N 个任务" 摘要
 * - 触摸穿透（父容器处理）
 */
class TaskStackContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    // 子视图缓存
    private val taskCards = mutableListOf<TaskCardView>()
    private var moreCountView: View? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.START
        setPadding(0, 0, 0, 0)
    }

    /**
     * 更新显示的任务列表
     *
     * @param tasks 当前活跃任务列表（已由 TaskStateManager 限制上限）
     * @param overflowCount 超出显示上限的任务数量
     */
    fun updateTasks(tasks: List<TaskStateManager.TaskState>, overflowCount: Int = 0) {
        // 确保有足够的卡片视图
        ensureCardViews(tasks.size)

        // 更新每个卡片的状态
        taskCards.forEachIndexed { index, card ->
            if (index < tasks.size) {
                card.setState(tasks[index])
                card.isVisible = true
            } else {
                card.isVisible = false
            }
        }

        // 更新溢出计数显示
        updateOverflowCount(overflowCount)
    }

    /**
     * 清空所有任务显示
     */
    fun clearTasks() {
        taskCards.forEach { it.isVisible = false }
        moreCountView?.isVisible = false
    }

    /**
     * 确保有足够数量的卡片视图
     */
    private fun ensureCardViews(requiredCount: Int) {
        // 复用已有的隐藏卡片
        while (taskCards.size < requiredCount) {
            val card = TaskCardView(context)
            card.isVisible = false
            addView(card)
            taskCards.add(card)
        }
    }

    /**
     * 更新溢出计数显示
     */
    private fun updateOverflowCount(count: Int) {
        if (count > 0) {
            if (moreCountView == null) {
                moreCountView = inflate(context, R.layout.view_more_count, null)
                addView(moreCountView)
            }
            moreCountView?.findViewById<android.widget.TextView>(R.id.moreCountText)?.text =
                context.getString(R.string.task_overflow_format, count)
            moreCountView?.isVisible = true
        } else {
            moreCountView?.isVisible = false
        }
    }

    /**
     * 获取当前显示的卡片数量
     */
    fun getVisibleCardCount(): Int = taskCards.count { it.isVisible }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // 清理动画资源
        taskCards.forEach { card ->
            card.isVisible = false
        }
    }
}
