package com.example.chat.ui.role

import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.response.ReferenceImageConfig
import com.example.chat.databinding.ItemReferenceImageBinding
import java.io.File

/**
 * 参考图列表适配器
 * 支持删除、编辑说明和拖拽排序
 */
class ReferenceImageAdapter(
    private val onDeleteClick: (ReferenceImageConfig) -> Unit,
    private val onDescriptionChanged: (String, String) -> Unit  // (id, description)
) : ListAdapter<ReferenceImageConfig, ReferenceImageAdapter.ViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemReferenceImageBinding.inflate(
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
        private val binding: ItemReferenceImageBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(config: ReferenceImageConfig) {
            // 加载图片
            if (config.localPath.startsWith("content://")) {
                binding.imagePreview.load(Uri.parse(config.localPath)) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            } else {
                binding.imagePreview.load(File(config.localPath)) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            }

            // 设置说明文字
            binding.editDescription.setText(config.description)

            // 说明文字变化监听
            binding.editDescription.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val newDescription = binding.editDescription.text.toString()
                    if (newDescription != config.description) {
                        onDescriptionChanged(config.id, newDescription)
                    }
                }
            }

            // 删除按钮
            binding.btnDelete.setOnClickListener {
                onDeleteClick(config)
            }
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<ReferenceImageConfig>() {
        override fun areItemsTheSame(
            oldItem: ReferenceImageConfig,
            newItem: ReferenceImageConfig
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: ReferenceImageConfig,
            newItem: ReferenceImageConfig
        ): Boolean = oldItem == newItem
    }

    /**
     * 移动项目（用于拖拽排序）
     */
    fun moveItem(fromPosition: Int, toPosition: Int) {
        val currentList = currentList.toMutableList()
        if (fromPosition < 0 || fromPosition >= currentList.size) return
        if (toPosition < 0 || toPosition >= currentList.size) return

        val item = currentList.removeAt(fromPosition)
        currentList.add(toPosition, item)
        submitList(currentList)
    }
}
