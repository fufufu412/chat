package com.example.chat.ui.task

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
    private val onEnabledChanged: (TaskRuleEntity, Boolean) -> Unit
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

        fun bind(item: TaskRuleItem) {
            val rule = item.rule
            val role = item.role

            binding.textTaskName.text = rule.name
            binding.textTaskDescription.text = rule.description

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
                binding.textError.visibility = View.VISIBLE
                binding.textError.text = "失败 ${rule.failureCount} 次: ${rule.lastError}"
            } else {
                binding.textError.visibility = View.GONE
            }

            // Enabled switch
            binding.switchEnabled.isChecked = rule.isEnabled
            binding.switchEnabled.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked != rule.isEnabled) {
                    onEnabledChanged(rule, isChecked)
                }
            }

            // Click to edit
            binding.root.setOnClickListener {
                onItemClick(rule)
            }
        }
    }
}
