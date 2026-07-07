package com.example.chat.ui.memory

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.core.memory.file.AgentMemoryRepository
import com.example.chat.core.memory.file.MemorySection
import com.example.chat.databinding.ItemMemoryBulletBinding
import com.example.chat.databinding.ItemMemorySectionBinding

/**
 * 段落级 RecyclerView Adapter
 *
 * 每个段落卡片包含一个嵌套的 bullet RecyclerView。
 * 段落标题只读展示 + 删除段落按钮。
 * bullet 列表是唯一可编辑单元（行级增删改）。
 */
class MemorySectionAdapter(
    private val onDeleteSection: (heading: String) -> Unit,
    private val onAddBullet: (heading: String) -> Unit,
    private val onEditBullet: (heading: String, bulletIndex: Int, currentText: String) -> Unit,
    private val onDeleteBullet: (heading: String, bulletIndex: Int) -> Unit
) : RecyclerView.Adapter<MemorySectionAdapter.SectionViewHolder>() {

    private val sections = mutableListOf<MemorySection>()

    fun submit(newSections: List<MemorySection>) {
        sections.clear()
        sections.addAll(newSections)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SectionViewHolder {
        val binding = ItemMemorySectionBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return SectionViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SectionViewHolder, position: Int) {
        holder.bind(sections[position])
    }

    override fun getItemCount(): Int = sections.size

    inner class SectionViewHolder(
        private val binding: ItemMemorySectionBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(section: MemorySection) {
            // UI 展示用中文标签，底层 markdown 仍存英文标题
            binding.textSectionHeading.text = AgentMemoryRepository.displayNameOf(section.heading)

            val bullets = section.parseBullets()
            binding.textSectionMeta.text = if (bullets.isNotEmpty()) "${bullets.size} 条" else "暂无记忆"

            // 删除整段
            binding.btnDeleteSection.setOnClickListener {
                onDeleteSection(section.heading)
            }

            // 添加 bullet
            binding.btnAddBullet.setOnClickListener {
                onAddBullet(section.heading)
            }

            // bullet 列表
            if (binding.recyclerBullets.layoutManager == null) {
                binding.recyclerBullets.layoutManager = LinearLayoutManager(itemView.context)
            }
            binding.recyclerBullets.adapter = BulletAdapter(
                bullets = bullets,
                onEdit = { idx, text -> onEditBullet(section.heading, idx, text) },
                onDelete = { idx -> onDeleteBullet(section.heading, idx) }
            )
        }
    }
}

/**
 * 段落内的 bullet 适配器
 *
 * 仅展示日期前缀 + 文本 + 编辑/删除按钮。
 */
class BulletAdapter(
    private val bullets: List<Pair<String?, String>>,
    private val onEdit: (index: Int, text: String) -> Unit,
    private val onDelete: (index: Int) -> Unit
) : RecyclerView.Adapter<BulletAdapter.BulletViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BulletViewHolder {
        val binding = ItemMemoryBulletBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return BulletViewHolder(binding)
    }

    override fun onBindViewHolder(holder: BulletViewHolder, position: Int) {
        holder.bind(position, bullets[position])
    }

    override fun getItemCount(): Int = bullets.size

    inner class BulletViewHolder(
        private val binding: ItemMemoryBulletBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(index: Int, item: Pair<String?, String>) {
            val (date, text) = item
            if (date != null) {
                binding.textBulletDate.visibility = View.VISIBLE
                binding.textBulletDate.text = date
            } else {
                binding.textBulletDate.visibility = View.GONE
            }
            binding.textBulletContent.text = text

            binding.btnEditBullet.setOnClickListener { onEdit(index, text) }
            binding.btnDeleteBullet.setOnClickListener { onDelete(index) }
        }
    }
}