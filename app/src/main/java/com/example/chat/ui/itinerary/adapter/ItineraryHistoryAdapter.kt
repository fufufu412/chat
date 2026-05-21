package com.example.chat.ui.itinerary.adapter

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemItineraryCardBinding
import com.example.chat.databinding.ItemDateGroupHeaderBinding
import com.example.chat.infra.scheduler.data.ItineraryEntity
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.ui.components.DateGroupHelper
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Itinerary History Adapter
 * 支持日期分组和滑动操作
 */
class ItineraryHistoryAdapter(
    private val onItemClick: (ItineraryEntity) -> Unit,
    private val onEditClick: (ItineraryEntity) -> Unit,
    private val onDeleteClick: (ItineraryEntity) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_GROUP_HEADER = 0
        private const val VIEW_TYPE_ITEM = 1
    }

    // 分组后的数据列表
    private val items = mutableListOf<ListItem>()

    // 当前滑开的ViewHolder
    private var currentSwipedHolder: ItemViewHolder? = null

    sealed class ListItem {
        data class GroupHeader(val date: LocalDate, val title: String) : ListItem()
        data class ItineraryItem(val itinerary: ItineraryEntity, val date: LocalDate) : ListItem()
    }

    fun submitList(newList: List<ItineraryEntity>) {
        // 按日期分组
        val groupedItems = mutableListOf<ListItem>()
        val sortedList = newList.sortedByDescending { it.date }

        var lastDate: LocalDate? = null
        for (itinerary in sortedList) {
            val date = try {
                LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
            } catch (e: Exception) {
                continue
            }

            // 如果是新日期组，添加分组头
            if (lastDate == null || date != lastDate) {
                groupedItems.add(ListItem.GroupHeader(date, DateGroupHelper.formatGroupTitle(date)))
                lastDate = date
            }

            groupedItems.add(ListItem.ItineraryItem(itinerary, date))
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
                    oldItem is ListItem.ItineraryItem && newItem is ListItem.ItineraryItem -> oldItem.itinerary.id == newItem.itinerary.id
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

    fun closeCurrentSwiped() {
        currentSwipedHolder?.resetSwipe()
        currentSwipedHolder = null
    }

    fun hasSwipedItem(): Boolean = currentSwipedHolder != null

    fun setSwipedHolder(holder: ItemViewHolder) {
        if (currentSwipedHolder != null && currentSwipedHolder != holder) {
            currentSwipedHolder?.resetSwipe()
        }
        currentSwipedHolder = holder
    }

    fun clearSwipedHolder() {
        currentSwipedHolder = null
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is ListItem.GroupHeader -> VIEW_TYPE_GROUP_HEADER
            is ListItem.ItineraryItem -> VIEW_TYPE_ITEM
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
                val binding = ItemItineraryCardBinding.inflate(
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
            is ListItem.ItineraryItem -> {
                (holder as ItemViewHolder).bind(item.itinerary, item.date)
            }
        }
    }

    override fun getItemCount() = items.size

    inner class GroupHeaderViewHolder(
        private val binding: ItemDateGroupHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ListItem.GroupHeader) {
            binding.textDateGroup.text = item.title
        }
    }

    inner class ItemViewHolder(
        private val binding: ItemItineraryCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentItinerary: ItineraryEntity? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 144f * density
        }

        fun bind(itinerary: ItineraryEntity, date: LocalDate) {
            currentItinerary = itinerary
            val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)

            // 设置日期标签
            binding.textDateTag.text = DateGroupHelper.formatGroupTitle(date)

            // 设置日期标题
            binding.textDateTitle.text = DateGroupHelper.formatFullDate(date)

            // 设置行程数量
            binding.textItemCount.text = "共 ${items.size} 项行程"

            // 设置预览内容（显示前3项）
            val previewItems = items.sortedBy { it.datetime }.take(3)
            val previewText = previewItems.mapNotNull { item ->
                val time = item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "--:--"
                "$time  ${item.activity}"
            }.joinToString("\n")
            binding.textPreview.text = previewText

            // 重置滑动状态
            resetSwipeInternal()
            setupSwipeGesture()

            // 编辑按钮点击
            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditClick(itinerary)
            }

            // 删除按钮点击
            binding.btnDelete.setOnClickListener {
                resetSwipe()
                onDeleteClick(itinerary)
            }

            // 在布局完成后设置背景按钮层的高度
            binding.foregroundContent.post {
                val height = binding.foregroundContent.height
                if (height > 0) {
                    binding.backgroundActions.layoutParams.height = height
                    binding.backgroundActions.requestLayout()
                }
            }
        }

        private fun setupSwipeGesture() {
            var startX = 0f
            var lastX = 0f
            var isDragging = false

            binding.foregroundContent.setOnTouchListener { view, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        lastX = event.rawX
                        isDragging = false
                        binding.foregroundContent.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - lastX
                        lastX = event.rawX

                        if (Math.abs(deltaX) > 2) {
                            isDragging = true
                        }

                        val currentTranslation = binding.foregroundContent.translationX
                        val newTranslation = Math.max(-swipeThreshold, Math.min(0f, currentTranslation + deltaX))

                        binding.foregroundContent.translationX = newTranslation
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        binding.foregroundContent.parent?.requestDisallowInterceptTouchEvent(false)

                        val currentTranslation = binding.foregroundContent.translationX

                        when {
                            currentTranslation < -swipeThreshold / 6 -> {
                                binding.foregroundContent.animate()
                                    .translationX(-swipeThreshold)
                                    .setDuration(150)
                                    .start()
                                isSwipedOpen = true
                                setSwipedHolder(this)
                            }
                            else -> {
                                resetSwipe()
                            }
                        }

                        if (!isDragging) {
                            if (isSwipedOpen) {
                                resetSwipe()
                            } else {
                                currentItinerary?.let { itinerary ->
                                    onItemClick(itinerary)
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        binding.foregroundContent.parent?.requestDisallowInterceptTouchEvent(false)

                        if (binding.foregroundContent.translationX < -swipeThreshold / 6) {
                            binding.foregroundContent.animate()
                                .translationX(-swipeThreshold)
                                .setDuration(150)
                                .start()
                            isSwipedOpen = true
                            setSwipedHolder(this)
                        } else {
                            resetSwipe()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        private fun resetSwipeInternal() {
            binding.foregroundContent.translationX = 0f
            isSwipedOpen = false
        }

        fun resetSwipe() {
            binding.foregroundContent.animate()
                .translationX(0f)
                .setDuration(150)
                .start()
            isSwipedOpen = false
            clearSwipedHolder()
        }
    }
}
