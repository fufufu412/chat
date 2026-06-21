package com.example.chat.ui.chat.files

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ItemToolFileBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 聊天文件列表适配器
 * （由原 settings.tools.ToolFileAdapter 迁移而来，逻辑不变）
 */
class ChatFileAdapter(
    private val onPreview: (ChatFileInfo) -> Unit,
    private val onShare: (ChatFileInfo) -> Unit,
    private val onDelete: (ChatFileInfo) -> Unit,
    private val onForward: (ChatFileInfo) -> Unit
) : ListAdapter<ChatFileInfo, ChatFileAdapter.ViewHolder>(DiffCallback()) {

    companion object {
        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemToolFileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemToolFileBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ChatFileInfo) {
            binding.textFileName.text = item.displayName
            binding.textFileInfo.text = "${formatSize(item.size)} · ${dateFormat.format(Date(item.lastModified))}"

            // 图片类型显示缩略图
            if (item.category == ChatFileCategory.IMAGE) {
                binding.imageThumbnail.visibility = View.VISIBLE
                binding.imageFileIcon.visibility = View.GONE
                binding.imageThumbnail.setImageURI(Uri.fromFile(File(item.path)))
            } else {
                binding.imageThumbnail.visibility = View.GONE
                binding.imageFileIcon.visibility = View.VISIBLE
                binding.imageFileIcon.setImageResource(getFileIcon(item.type))
            }

            // 点击整个项目预览
            binding.root.setOnClickListener { onPreview(item) }

            // 转发按钮
            binding.btnForward.setOnClickListener { onForward(item) }

            // 分享按钮
            binding.btnShare.setOnClickListener { onShare(item) }

            // 删除按钮
            binding.btnDelete.setOnClickListener { onDelete(item) }
        }

        private fun getFileIcon(type: ChatFileType): Int = when (type) {
            ChatFileType.MARKDOWN -> R.drawable.ic_file_md
            ChatFileType.TEXT -> R.drawable.ic_file_txt
            ChatFileType.JSON -> R.drawable.ic_file_json
            ChatFileType.CSV -> R.drawable.ic_file_csv
            ChatFileType.CODE -> R.drawable.ic_file_code
            ChatFileType.IMAGE -> R.drawable.ic_image
            ChatFileType.OTHER -> R.drawable.ic_file
        }

        private fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<ChatFileInfo>() {
        override fun areItemsTheSame(oldItem: ChatFileInfo, newItem: ChatFileInfo) =
            oldItem.path == newItem.path

        override fun areContentsTheSame(oldItem: ChatFileInfo, newItem: ChatFileInfo) =
            oldItem == newItem
    }
}

/**
 * 文件类型枚举
 */
enum class ChatFileType {
    IMAGE, MARKDOWN, TEXT, JSON, CSV, CODE, OTHER
}

/**
 * 文件分类枚举（用于筛选）
 */
enum class ChatFileCategory {
    IMAGE, FILE
}

/**
 * 聊天文件信息数据类
 */
data class ChatFileInfo(
    val name: String,
    val path: String,
    val size: Long,
    val lastModified: Long,
    val type: ChatFileType,
    val category: ChatFileCategory
) {
    /** 显示用的文件名（去掉时间戳前缀） */
    val displayName: String
        get() {
            // 去掉 {ms}_ 前缀
            val withoutTimestamp = name.replace(Regex("^\\d+_"), "")
            // 去掉 yyyyMMdd_HHmmss_ 前缀
            return withoutTimestamp.replace(Regex("^\\d{8}_\\d{6}_"), "")
        }

    companion object {
        /**
         * 从文件创建 ChatFileInfo
         */
        fun fromFile(file: File): ChatFileInfo {
            val name = file.name
            val type = detectFileType(name)
            val category = if (type == ChatFileType.IMAGE) ChatFileCategory.IMAGE else ChatFileCategory.FILE
            return ChatFileInfo(
                name = name,
                path = file.absolutePath,
                size = file.length(),
                lastModified = file.lastModified(),
                type = type,
                category = category
            )
        }

        private fun detectFileType(name: String): ChatFileType {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                ext in listOf("png", "jpg", "jpeg", "webp", "gif", "bmp") -> ChatFileType.IMAGE
                ext == "md" -> ChatFileType.MARKDOWN
                ext == "json" -> ChatFileType.JSON
                ext == "csv" -> ChatFileType.CSV
                ext in listOf("kt", "java", "py", "js", "ts", "xml", "html", "css", "sh") -> ChatFileType.CODE
                ext in listOf("txt", "log", "text") -> ChatFileType.TEXT
                else -> ChatFileType.OTHER
            }
        }
    }
}
