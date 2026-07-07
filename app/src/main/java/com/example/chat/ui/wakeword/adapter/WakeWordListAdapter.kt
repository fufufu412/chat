package com.example.chat.ui.wakeword.adapter

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.databinding.ItemWakeWordBinding
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 唤醒词列表适配器（支持左滑手势）
 */
class WakeWordListAdapter(
    private val roles: List<BotRole>,
    private val onEditClick: (WakeWordConfig) -> Unit,
    private val onDeleteClick: (WakeWordConfig) -> Unit,
    private val onToggleEnabled: (WakeWordConfig, Boolean) -> Unit
) : ListAdapter<WakeWordConfig, WakeWordListAdapter.ViewHolder>(DiffCallback()) {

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

    class DiffCallback : DiffUtil.ItemCallback<WakeWordConfig>() {
        override fun areItemsTheSame(oldItem: WakeWordConfig, newItem: WakeWordConfig): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: WakeWordConfig, newItem: WakeWordConfig): Boolean {
            return oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemWakeWordBinding.inflate(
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
        private val binding: ItemWakeWordBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentConfig: WakeWordConfig? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 144f * density  // 72dp * 2 = 144dp (两个按钮)
        }

        fun bind(config: WakeWordConfig) {
            currentConfig = config
            binding.textKeyword.text = config.keyword
            binding.textRoleName.text = config.roleName
            binding.switchEnabled.isChecked = config.enabled

            val sensitivityPercent = (config.sensitivity * 100).toInt()
            binding.textSensitivity.text = "灵敏度: ${sensitivityPercent}%"

            // 查找对应角色并加载头像
            val role = roles.find { it.id == config.roleId }
            if (role != null && !role.avatar.isNullOrBlank()) {
                // 头像路径可能是相对路径，需要拼接 filesDir
                val avatarFile = File(itemView.context.filesDir, role.avatar)
                if (avatarFile.exists()) {
                    binding.imageAvatar.load(avatarFile) {
                        crossfade(true)
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                } else {
                    // 尝试直接加载（可能是绝对路径或URL）
                    binding.imageAvatar.load(role.avatar) {
                        crossfade(true)
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                }
            } else {
                binding.imageAvatar.setImageResource(R.drawable.default_avatar)
            }

            // 显示音色标签
            if (config.voiceId != null) {
                val voiceName = when (config.voiceId) {
                    "vv" -> "VV"
                    "xiaohe" -> "小荷"
                    "yunzhou" -> "云舟"
                    "xiaotian" -> "小天"
                    else -> null
                }
                if (voiceName != null) {
                    binding.textVoiceName.text = voiceName
                    binding.textVoiceName.visibility = View.VISIBLE
                } else {
                    binding.textVoiceName.visibility = View.GONE
                }
            } else {
                binding.textVoiceName.visibility = View.GONE
            }

            // 开关监听
            binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
                currentConfig?.let { onToggleEnabled(it, isChecked) }
            }

            // 重置滑动状态
            resetSwipeInternal()

            // 设置滑动监听
            setupSwipeGesture()

            // 编辑按钮点击
            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditClick(config)
            }

            // 删除按钮点击
            binding.btnDelete.setOnClickListener {
                resetSwipe()
                onDeleteClick(config)
            }
        }

        // 检查是否处于展开状态
        fun isSwipedOpen(): Boolean = isSwipedOpen

        @SuppressLint("ClickableViewAccessibility")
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
                                (recyclerView?.adapter as? WakeWordListAdapter)?.setSwipedHolder(this)
                            }
                            else -> {
                                resetSwipe()
                            }
                        }

                        // 如果没有拖动，处理点击事件
                        if (!isDragging) {
                            if (isSwipedOpen) {
                                resetSwipe()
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
                            (recyclerView?.adapter as? WakeWordListAdapter)?.setSwipedHolder(this)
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
            (recyclerView?.adapter as? WakeWordListAdapter)?.clearSwipedHolder()
        }
    }
}
