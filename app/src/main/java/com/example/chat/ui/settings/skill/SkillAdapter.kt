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
 */
class SkillAdapter(
    private val onClick: (SkillEntry) -> Unit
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

            // 点击
            binding.root.setOnClickListener { onClick(entry) }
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
 */
data class SkillItem(
    val entry: SkillEntry,
    val isDynamic: Boolean
)
