package com.example.chat.ui.aiitinerary.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemAiDailyItineraryBinding
import com.example.chat.databinding.ItemDateGroupHeaderBinding
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.ui.components.DateGroupHelper
import com.example.chat.ui.components.ModernDialogHelper
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * AI每日行程列表适配器
 * 支持日期分组和左滑手势
 */
class AIDailyItineraryAdapter(
    private val onEditClick: (ScheduleItem) -> Unit,
    private val onDeleteClick: (ScheduleItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_GROUP_HEADER = 0
        private const val VIEW_TYPE_ITEM = 1
    }

    // 分组后的数据列表
    private val items = mutableListOf<ListItem>()

    sealed class ListItem {
        data class GroupHeader(val date: LocalDate, val title: String) : ListItem()
        data class ScheduleItemWithDate(val item: ScheduleItem, val date: LocalDate) : ListItem()
    }

    // 当前展开的 ViewHolder
    var currentSwipedHolder: ItemViewHolder? = null

    // 关闭当前展开的项
    fun closeCurrentSwiped() {
        currentSwipedHolder?.resetSwipe()
        currentSwipedHolder = null
    }

    // 检查是否有展开的项
    fun hasSwipedItem(): Boolean = currentSwipedHolder != null

    // 设置当前展开的项
    fun setSwipedHolder(holder: ItemViewHolder) {
        if (currentSwipedHolder != null && currentSwipedHolder != holder) {
            currentSwipedHolder?.resetSwipe()
        }
        currentSwipedHolder = holder
    }

    // 清除展开状态
    fun clearSwipedHolder() {
        currentSwipedHolder = null
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is ListItem.GroupHeader -> VIEW_TYPE_GROUP_HEADER
            is ListItem.ScheduleItemWithDate -> VIEW_TYPE_ITEM
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_GROUP_HEADER -> {
                val binding = ItemDateGroupHeaderBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                GroupHeaderViewHolder(binding)
            }
            else -> {
                val binding = ItemAiDailyItineraryBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                ItemViewHolder(binding)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is ListItem.GroupHeader -> {
                (holder as GroupHeaderViewHolder).bind(item)
            }
            is ListItem.ScheduleItemWithDate -> {
                (holder as ItemViewHolder).bind(item.item, item.date)
            }
        }
    }

    override fun getItemCount() = items.size

    fun submitList(newList: List<ScheduleItem>) {
        // 按日期分组（使用 datetime 的日期部分）
        val groupedItems = mutableListOf<ListItem>()
        val sortedList = newList.sortedByDescending { it.datetime }

        var lastDate: LocalDate? = null
        for (scheduleItem in sortedList) {
            val date = scheduleItem.datetime?.toLocalDate() ?: continue

            // 如果是新日期组，添加分组头
            if (lastDate == null || date != lastDate) {
                groupedItems.add(ListItem.GroupHeader(date, DateGroupHelper.formatGroupTitle(date)))
                lastDate = date
            }

            groupedItems.add(ListItem.ScheduleItemWithDate(scheduleItem, date))
        }

        // 使用 DiffUtil 计算差异
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = items.size
            override fun getNewListSize() = groupedItems.size

            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldItem = items[oldPos]
                val newItem = groupedItems[newPos]
                return when {
                    oldItem is ListItem.GroupHeader && newItem is ListItem.GroupHeader -> oldItem.date == newItem.date
                    oldItem is ListItem.ScheduleItemWithDate && newItem is ListItem.ScheduleItemWithDate -> oldItem.item.id == newItem.item.id
                    else -> false
                }
            }

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                return items[oldPos] == groupedItems[newPos]
            }
        })

        items.clear()
        items.addAll(groupedItems)
        diffResult.dispatchUpdatesTo(this)
    }

    inner class GroupHeaderViewHolder(
        private val binding: ItemDateGroupHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ListItem.GroupHeader) {
            binding.textDateGroup.text = item.title
        }
    }

    inner class ItemViewHolder(
        private val binding: ItemAiDailyItineraryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentItem: ScheduleItem? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 144f * density  // 72dp * 2 = 144dp (两个按钮)
        }

        fun bind(item: ScheduleItem, date: LocalDate) {
            currentItem = item
            val context = binding.root.context

            // 时间标签
            val timeText = item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "位置"
            binding.textTriggerTag.text = timeText

            // 任务名称
            binding.textTaskName.text = item.activity

            // 位置信息（紧凑显示）
            if (!item.location.isNullOrBlank()) {
                binding.textTaskDescription.visibility = View.VISIBLE
                binding.textTaskDescription.text = item.location
            } else {
                binding.textTaskDescription.visibility = View.GONE
            }

            // 拍照标记（紧凑显示）
            binding.textNextTrigger.visibility = if (item.needPhoto) View.VISIBLE else View.GONE

            // 重置滑动状态
            resetSwipeInternal()

            // 设置滑动监听
            setupSwipeGesture()

            // 编辑按钮点击
            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditClick(item)
            }

            // 删除按钮点击
            binding.btnDelete.setOnClickListener {
                resetSwipe()
                ModernDialogHelper.showConfirmDialog(
                    context = context as androidx.appcompat.app.AppCompatActivity,
                    title = "删除行程",
                    message = "确定要删除「${item.activity}」吗？",
                    confirmText = "删除",
                    cancelText = "取消"
                ) {
                    onDeleteClick(item)
                }
            }
        }

        // 检查是否处于展开状态
        fun isSwipedOpen(): Boolean = isSwipedOpen

        private fun setupSwipeGesture() {
            var startX = 0f
            var lastX = 0f
            var isDragging = false

            binding.foregroundContent.setOnTouchListener { view, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        lastX = event.rawX
                        isDragging = false
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - lastX
                        lastX = event.rawX

                        if (Math.abs(deltaX) > 3) {
                            isDragging = true
                        }

                        // 计算新的位置
                        val currentTranslation = binding.foregroundContent.translationX
                        val newTranslation = Math.max(-swipeThreshold, Math.min(0f, currentTranslation + deltaX))

                        binding.foregroundContent.translationX = newTranslation
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val currentTranslation = binding.foregroundContent.translationX

                        // 降低触发阈值：从 1/2 改为 1/4，更容易触发
                        when {
                            currentTranslation < -swipeThreshold / 4 -> {
                                binding.foregroundContent.animate()
                                    .translationX(-swipeThreshold)
                                    .setDuration(150)
                                    .start()
                                isSwipedOpen = true
                                // 通知 Adapter 当前项展开
                                val recyclerView = itemView.parent as? RecyclerView
                                (recyclerView?.adapter as? AIDailyItineraryAdapter)?.setSwipedHolder(this)
                            }
                            // 向右滑或位置不够，收起
                            else -> {
                                resetSwipe()
                            }
                        }

                        // 如果没有拖动，处理点击事件
                        if (!isDragging) {
                            if (isSwipedOpen) {
                                resetSwipe()
                            } else {
                                // 点击可以触发编辑
                                currentItem?.let { item ->
                                    onEditClick(item)
                                }
                            }
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        // 降低触发阈值
                        if (binding.foregroundContent.translationX < -swipeThreshold / 4) {
                            binding.foregroundContent.animate()
                                .translationX(-swipeThreshold)
                                .setDuration(150)
                                .start()
                            isSwipedOpen = true
                            val recyclerView = itemView.parent as? RecyclerView
                            (recyclerView?.adapter as? AIDailyItineraryAdapter)?.setSwipedHolder(this)
                        } else {
                            resetSwipe()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        // 内部重置方法，不通知 Adapter
        private fun resetSwipeInternal() {
            binding.foregroundContent.translationX = 0f
            isSwipedOpen = false
        }

        // 公开的重置方法，供 Adapter 调用
        fun resetSwipe() {
            binding.foregroundContent.animate()
                .translationX(0f)
                .setDuration(150)
                .start()
            isSwipedOpen = false
            val recyclerView = itemView.parent as? RecyclerView
            (recyclerView?.adapter as? AIDailyItineraryAdapter)?.clearSwipedHolder()
        }
    }
}
