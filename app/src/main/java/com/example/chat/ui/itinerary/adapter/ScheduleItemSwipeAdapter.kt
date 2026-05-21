package com.example.chat.ui.itinerary.adapter

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemScheduleItemSwipeBinding
import com.example.chat.infra.scheduler.model.ScheduleItem
import java.time.format.DateTimeFormatter

/**
 * 行程项滑动适配器 - 用于弹窗中选择编辑/删除
 */
class ScheduleItemSwipeAdapter(
    private val onEditClick: (ScheduleItem) -> Unit,
    private val onDeleteClick: (ScheduleItem) -> Unit
) : RecyclerView.Adapter<ScheduleItemSwipeAdapter.ViewHolder>() {

    private val items = mutableListOf<ScheduleItem>()
    private var currentSwipedHolder: ViewHolder? = null

    fun submitList(newList: List<ScheduleItem>) {
        items.clear()
        items.addAll(newList)
        notifyDataSetChanged()
    }

    fun closeCurrentSwiped() {
        currentSwipedHolder?.resetSwipe()
        currentSwipedHolder = null
    }

    fun setSwipedHolder(holder: ViewHolder) {
        if (currentSwipedHolder != null && currentSwipedHolder != holder) {
            currentSwipedHolder?.resetSwipe()
        }
        currentSwipedHolder = holder
    }

    fun clearSwipedHolder() {
        currentSwipedHolder = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemScheduleItemSwipeBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount() = items.size

    inner class ViewHolder(
        private val binding: ItemScheduleItemSwipeBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentItem: ScheduleItem? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 144f * density
        }

        fun bind(item: ScheduleItem) {
            currentItem = item

            // 时间
            binding.textTime.text = item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "--:--"

            // 活动
            binding.textActivity.text = item.activity

            // 地点
            if (!item.location.isNullOrBlank()) {
                binding.textLocation.visibility = View.VISIBLE
                binding.textLocation.text = item.location
            } else {
                binding.textLocation.visibility = View.GONE
            }

            // 拍照标记
            binding.textPhotoTag.visibility = if (item.needPhoto) View.VISIBLE else View.GONE

            // 重置滑动状态
            resetSwipeInternal()
            setupSwipeGesture()

            // 编辑按钮
            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditClick(item)
            }

            // 删除按钮
            binding.btnDelete.setOnClickListener {
                resetSwipe()
                onDeleteClick(item)
            }
        }

        private fun setupSwipeGesture() {
            var startX = 0f
            var lastX = 0f
            var isDragging = false

            binding.foregroundContent.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        lastX = event.rawX
                        isDragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - lastX
                        lastX = event.rawX

                        if (Math.abs(deltaX) > 3) {
                            isDragging = true
                        }

                        val currentTranslation = binding.foregroundContent.translationX
                        val newTranslation = Math.max(-swipeThreshold, Math.min(0f, currentTranslation + deltaX))
                        binding.foregroundContent.translationX = newTranslation
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val currentTranslation = binding.foregroundContent.translationX

                        when {
                            currentTranslation < -swipeThreshold / 4 -> {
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

                        if (!isDragging && !isSwipedOpen) {
                            // 点击展开滑动
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (binding.foregroundContent.translationX < -swipeThreshold / 4) {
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
