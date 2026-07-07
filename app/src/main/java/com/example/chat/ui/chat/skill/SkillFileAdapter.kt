package com.example.chat.ui.chat.skill

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemSkillFileBinding

/**
 * 技能文件列表适配器
 *
 * 复用 FileMessageViewHolder.getFileTypeVisuals 给 md/py/sh 等加上颜色图标，
 * 与聊天界面文件卡片视觉一致。
 */
class SkillFileAdapter(
    private val onFileClick: (Item) -> Unit,
) : RecyclerView.Adapter<SkillFileAdapter.VH>() {

    data class Item(
        val fileName: String,
        val fileType: String,
        val fileSize: Long,
        val filePath: String,
    )

    private val items = mutableListOf<Item>()

    fun submit(newItems: List<Item>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemSkillFileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemSkillFileBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: Item) {
            binding.textFileName.text = item.fileName
            binding.textFileInfo.text = "${formatSize(item.fileSize)} · ${item.fileType.uppercase()}"

            val (iconRes, iconTint) =
                com.example.chat.ui.chat.adapter.FileMessageViewHolder.getFileTypeVisuals(item.fileType)
            binding.imageFileIcon.setImageResource(iconRes)
            binding.imageFileIcon.imageTintList = iconTint

            binding.root.setOnClickListener { onFileClick(item) }
        }
    }

    companion object {
        private fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}