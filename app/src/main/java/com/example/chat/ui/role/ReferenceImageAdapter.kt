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
 * 支持删除、编辑说明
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
        return ViewHolder(binding, onDescriptionChanged, onDeleteClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val binding: ItemReferenceImageBinding,
        private val onDescriptionChanged: (String, String) -> Unit,
        private val onDeleteClick: (ReferenceImageConfig) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        // 当前绑定的配置，用于焦点监听器
        private var currentConfig: ReferenceImageConfig? = null

        // 焦点变化监听器 - 只创建一次
        private val focusChangeListener = android.view.View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                currentConfig?.let { config ->
                    val newDescription = binding.editDescription.text.toString()
                    if (newDescription != config.description) {
                        onDescriptionChanged(config.id, newDescription)
                    }
                }
            }
        }

        init {
            // 在初始化时设置焦点监听器，避免重复设置
            binding.editDescription.onFocusChangeListener = focusChangeListener
        }

        fun bind(config: ReferenceImageConfig) {
            // 保存当前配置引用
            currentConfig = config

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
}
