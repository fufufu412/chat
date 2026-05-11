package com.example.chat.ui.speaker

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemSpeakerBinding
import com.example.chat.infra.speaker.SpeakerProfile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 已注册说话人列表适配器（支持左滑手势）
 */
class SpeakerAdapter(
    private val userAvatarPath: String?,
    private val onEditClick: (SpeakerProfile) -> Unit,
    private val onDeleteClick: (SpeakerProfile) -> Unit
) : ListAdapter<SpeakerProfile, SpeakerAdapter.ViewHolder>(DiffCallback()) {

    // 当前展开的 ViewHolder
    var currentSwipedHolder: ViewHolder? = null

    // 关闭当前展开的项
    fun closeCurrentSwiped() {
        currentSwipedHolder?.resetSwipe()
        currentSwipedHolder = null
    }

    // 设置当前展开的项
    fun setSwipedHolder(holder: ViewHolder) {
        if (currentSwipedHolder != null && currentSwipedHolder != holder) {
            currentSwipedHolder?.resetSwipe()
        }
        currentSwipedHolder = holder
    }

    // 清除展开状态
    fun clearSwipedHolder() {
        currentSwipedHolder = null
    }

    class DiffCallback : DiffUtil.ItemCallback<SpeakerProfile>() {
        override fun areItemsTheSame(oldItem: SpeakerProfile, newItem: SpeakerProfile): Boolean {
            return oldItem.userId == newItem.userId
        }

        override fun areContentsTheSame(oldItem: SpeakerProfile, newItem: SpeakerProfile): Boolean {
            return oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSpeakerBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemSpeakerBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentSpeaker: SpeakerProfile? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 144f * density  // 72dp * 2 = 144dp (两个按钮)
        }

        fun bind(speaker: SpeakerProfile) {
            currentSpeaker = speaker
            binding.textSpeakerName.text = speaker.name
            binding.textSpeakerTime.text = dateFormat.format(Date(speaker.registeredAt))

            // 加载用户头像
            if (!userAvatarPath.isNullOrEmpty()) {
                binding.imageAvatar.load(File(userAvatarPath)) {
                    crossfade(true)
                    placeholder(R.drawable.avatar_circle_bg)
                    error(R.drawable.avatar_circle_bg)
                }
            } else {
                binding.imageAvatar.setImageResource(R.drawable.avatar_circle_bg)
            }

            // 重置滑动状态
            resetSwipeInternal()

            // 设置滑动监听
            setupSwipeGesture()

            // 编辑按钮点击
            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditClick(speaker)
            }

            // 删除按钮点击
            binding.btnDelete.setOnClickListener {
                resetSwipe()
                onDeleteClick(speaker)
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
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        lastX = event.rawX
                        isDragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - lastX
                        lastX = event.rawX

                        if (abs(deltaX) > 3) {
                            isDragging = true
                        }

                        // 计算新的位置
                        val currentTranslation = binding.foregroundContent.translationX
                        val newTranslation = max(-swipeThreshold, min(0f, currentTranslation + deltaX))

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
                                // 通知 Adapter 当前项展开
                                val recyclerView = itemView.parent as? RecyclerView
                                (recyclerView?.adapter as? SpeakerAdapter)?.setSwipedHolder(this)
                            }
                            else -> {
                                resetSwipe()
                            }
                        }

                        // 如果没有拖动，处理点击事件
                        if (!isDragging) {
                            if (isSwipedOpen) {
                                resetSwipe()
                            } else {
                                // 点击进入编辑
                                currentSpeaker?.let { speaker ->
                                    onEditClick(speaker)
                                }
                            }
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
                            val recyclerView = itemView.parent as? RecyclerView
                            (recyclerView?.adapter as? SpeakerAdapter)?.setSwipedHolder(this)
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
            (recyclerView?.adapter as? SpeakerAdapter)?.clearSwipedHolder()
        }
    }
}