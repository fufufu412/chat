package com.example.chat.ui.task

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.databinding.ItemTaskRuleBinding
import com.example.chat.infra.storage.TaskRuleEntity
import com.example.chat.infra.storage.TriggerType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TaskRuleListAdapter(
    private val onItemClick: (TaskRuleEntity) -> Unit,
    private val onEnabledChanged: (TaskRuleEntity, Boolean) -> Unit,
    private val onExecuteClick: (TaskRuleEntity) -> Unit,
    private val onDeleteClick: (TaskRuleEntity) -> Unit
) : ListAdapter<TaskRuleListAdapter.TaskRuleItem, TaskRuleListAdapter.ViewHolder>(DiffCallback()) {

    data class TaskRuleItem(
        val rule: TaskRuleEntity,
        val role: BotRole?
    )

    class DiffCallback : DiffUtil.ItemCallback<TaskRuleItem>() {
        override fun areItemsTheSame(oldItem: TaskRuleItem, newItem: TaskRuleItem): Boolean {
            return oldItem.rule.id == newItem.rule.id
        }

        override fun areContentsTheSame(oldItem: TaskRuleItem, newItem: TaskRuleItem): Boolean {
            return oldItem == newItem
        }
    }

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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemTaskRuleBinding.inflate(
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
        private val binding: ItemTaskRuleBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        private val dateTimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentRule: TaskRuleEntity? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 144f * density  // 72dp * 2 = 144dp (两个按钮)
        }

        fun bind(item: TaskRuleItem) {
            val rule = item.rule
            val role = item.role
            val context = binding.root.context
            currentRule = rule

            binding.textTaskName.text = rule.name

            // 任务描述（仅在非空时显示）
            if (rule.description.isNotBlank()) {
                binding.textTaskDescription.visibility = View.VISIBLE
                binding.textTaskDescription.text = rule.description
            } else {
                binding.textTaskDescription.visibility = View.GONE
            }

            // Load role avatar
            if (role?.avatar != null) {
                val avatarFile = File(role.avatar)
                if (avatarFile.exists()) {
                    binding.imageAvatar.load(avatarFile) {
                        crossfade(true)
                        placeholder(R.drawable.icon)
                        error(R.drawable.icon)
                    }
                } else {
                    binding.imageAvatar.setImageResource(R.drawable.icon)
                }
            } else {
                binding.imageAvatar.setImageResource(R.drawable.icon)
            }

            // Trigger type tag - 显示重复类型
            val triggerTagText = when {
                !rule.isRecurring -> "只响一次"
                rule.triggerType == TriggerType.INTERVAL.name -> parseIntervalText(rule)
                else -> "每天"
            }
            binding.textTriggerTag.text = triggerTagText

            // Trigger type icon
            val triggerIcon = when (rule.triggerType) {
                TriggerType.INTERVAL.name -> R.drawable.ic_timer
                TriggerType.SPECIFIC_TIME.name -> R.drawable.ic_time
                TriggerType.CRON.name -> R.drawable.ic_settings
                else -> R.drawable.ic_time
            }
            binding.imageTriggerType.setImageResource(triggerIcon)

            // Show next trigger time
            val nextTriggerText = when {
                rule.nextTriggerAt != null && rule.nextTriggerAt > System.currentTimeMillis() -> {
                    "下次执行: ${dateTimeFormat.format(Date(rule.nextTriggerAt))}"
                }
                rule.lastTriggeredAt != null -> {
                    "上次执行: ${timeFormat.format(Date(rule.lastTriggeredAt))}"
                }
                else -> {
                    "尚未执行"
                }
            }
            binding.textNextTrigger.text = nextTriggerText

            // Show error if any
            if (rule.failureCount > 0 && rule.lastError != null) {
                binding.layoutError.visibility = View.VISIBLE
                binding.textError.text = "失败 ${rule.failureCount} 次: ${rule.lastError}"
            } else {
                binding.layoutError.visibility = View.GONE
            }

            // Enabled switch
            binding.switchEnabled.isChecked = rule.isEnabled
            binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked != rule.isEnabled) {
                    onEnabledChanged(rule, isChecked)
                }
            }

            // 重置滑动状态
            resetSwipeInternal()

            // 设置滑动监听
            setupSwipeGesture()

            // 编辑按钮点击
            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onItemClick(rule)
            }

            // 删除按钮点击
            binding.btnDelete.setOnClickListener {
                resetSwipe()
                onDeleteClick(rule)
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
                                (recyclerView?.adapter as? TaskRuleListAdapter)?.setSwipedHolder(this)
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
                                // 长按执行任务
                                currentRule?.let { rule ->
                                    onExecuteClick(rule)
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
                            (recyclerView?.adapter as? TaskRuleListAdapter)?.setSwipedHolder(this)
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
            (recyclerView?.adapter as? TaskRuleListAdapter)?.clearSwipedHolder()
        }

        private fun parseIntervalText(rule: TaskRuleEntity): String {
            return try {
                val gson = com.google.gson.Gson()
                val config = gson.fromJson(rule.triggerConfig, Map::class.java)
                val minutes = (config["intervalMinutes"] as? Number)?.toInt() ?: return "间隔"
                when {
                    minutes < 60 -> "${minutes}分钟"
                    minutes % 60 == 0 -> "${minutes / 60}小时"
                    else -> "${minutes / 60}小时${minutes % 60}分钟"
                }
            } catch (e: Exception) {
                "间隔"
            }
        }
    }
}
