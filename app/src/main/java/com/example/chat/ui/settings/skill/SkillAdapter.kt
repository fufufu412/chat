package com.example.chat.ui.settings.skill

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.databinding.ItemSkillBinding

/**
 * 技能列表适配器
 *
 * 行内三处可交互：
 * - 行整体点击 → 打开详情（[onClick]）
 * - 右侧 Switch 切换启用/禁用（[onDisableChange]）
 * - 行长按 → 弹菜单（[onLongClick]，仅动态 skill 由调用方决定是否启用删除）
 */
class SkillAdapter(
    private val onClick: (SkillEntry) -> Unit,
    private val onDisableChange: ((SkillEntry, Boolean) -> Unit)? = null,
    private val onLongClick: ((SkillEntry) -> Unit)? = null,
) : ListAdapter<SkillItem, SkillAdapter.ViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSkillBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemSkillBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SkillItem) {
            val entry = item.entry
            val meta = entry.metadata

            // Domain 标签
            binding.textDomain.text = meta.domain.ifBlank { "unknown" }

            // 名称
            binding.textSkillName.text = meta.name.ifBlank { entry.skillDir }

            // 能力摘要
            val summary = meta.description.ifBlank { meta.triggerKeywords.take(5).joinToString("、") }
            if (summary.isNotBlank()) {
                binding.textSkillSummary.text = summary
                binding.textSkillSummary.visibility = android.view.View.VISIBLE
            } else {
                binding.textSkillSummary.visibility = android.view.View.GONE
            }

            // Priority
            binding.textPriority.text = if (meta.priority > 0) "P${meta.priority}" else ""

            // 整行点击
            binding.root.setOnClickListener { onClick(entry) }
            binding.root.setOnLongClickListener {
                onLongClick?.invoke(entry)
                onLongClick != null
            }

            // 启用 Switch：先解绑再设值，避免 onBind 复用 holder 时触发回调
            val switch = binding.switchEnabled
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = !item.isDisabled
            if (onDisableChange != null) {
                switch.isEnabled = true
                switch.setOnCheckedChangeListener { _, isChecked ->
                    onDisableChange.invoke(entry, !isChecked)
                }
            } else {
                switch.isEnabled = false
            }
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<SkillItem>() {
        override fun areItemsTheSame(oldItem: SkillItem, newItem: SkillItem) =
            oldItem.entry.skillDir == newItem.entry.skillDir

        override fun areContentsTheSame(oldItem: SkillItem, newItem: SkillItem) =
            oldItem == newItem
    }
}

/**
 * 列表数据项
 *
 * @property entry 技能完整条目
 * @property isDynamic 是否为动态 skill（决定是否允许删除）
 * @property isDisabled 是否被用户禁用（true 时 Switch 关）
 */
data class SkillItem(
    val entry: SkillEntry,
    val isDynamic: Boolean,
    val isDisabled: Boolean = false,
)
