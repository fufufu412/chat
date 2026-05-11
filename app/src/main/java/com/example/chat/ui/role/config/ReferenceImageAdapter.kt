package com.example.chat.ui.role.config

import android.net.Uri
import android.util.Log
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

    companion object {
        private const val TAG = "ReferenceImageAdapter"
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemReferenceImageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding, onDescriptionChanged, onDeleteClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val config = getItem(position)
        Log.d(TAG, "onBindViewHolder position=$position, id=${config.id}, description='${config.description}'")
        holder.bind(config)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        // 清除焦点，避免复用时的问题
        holder.clearFocus()
    }

    class ViewHolder(
        private val binding: ItemReferenceImageBinding,
        private val onDescriptionChanged: (String, String) -> Unit,
        private val onDeleteClick: (ReferenceImageConfig) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        // 当前绑定的配置，用于焦点监听器
        private var currentConfig: ReferenceImageConfig? = null

        // 标记是否正在绑定数据，避免触发不必要的保存
        private var isBinding = false

        // 焦点变化监听器 - 只创建一次
        private val focusChangeListener = android.view.View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !isBinding) {
                currentConfig?.let { config ->
                    val newDescription = binding.editDescription.text.toString()
                    Log.d("ReferenceImageAdapter", "Focus lost, saving description: id=${config.id}, new='$newDescription', old='${config.description}'")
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
            // 标记正在绑定，避免触发保存
            isBinding = true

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

            // 将光标移到末尾
            binding.editDescription.setSelection(config.description.length)

            // 绑定完成
            isBinding = false

            // 删除按钮
            binding.btnDelete.setOnClickListener {
                onDeleteClick(config)
            }
        }

        fun clearFocus() {
            binding.editDescription.clearFocus()
        }

        /**
         * 获取 EditText 控件
         */
        fun getEditText(): android.widget.EditText = binding.editDescription

        /**
         * 获取当前图片 ID
         */
        fun getCurrentImageId(): String? = currentConfig?.id

        /**
         * 强制保存当前说明（用于确定按钮点击时）
         */
        fun forceSaveDescription() {
            currentConfig?.let { config ->
                val currentText = binding.editDescription.text.toString()
                if (currentText != config.description) {
                    Log.d("ReferenceImageAdapter", "forceSaveDescription: id=${config.id}, text='$currentText'")
                    onDescriptionChanged(config.id, currentText)
                }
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
