package com.example.chat.ui.settings.tools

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
 * 工具生成文件列表适配器
 */
class ToolFileAdapter(
    private val onPreview: (ToolFileInfo) -> Unit,
    private val onShare: (ToolFileInfo) -> Unit,
    private val onDelete: (ToolFileInfo) -> Unit
) : ListAdapter<ToolFileInfo, ToolFileAdapter.ViewHolder>(DiffCallback()) {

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

        fun bind(item: ToolFileInfo) {
            binding.textFileName.text = item.displayName
            binding.textFileInfo.text = "${formatSize(item.size)} · ${dateFormat.format(Date(item.lastModified))}"

            // 图片类型显示缩略图
            if (item.category == FileCategory.IMAGE) {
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

            // 分享按钮
            binding.btnShare.setOnClickListener { onShare(item) }

            // 删除按钮
            binding.btnDelete.setOnClickListener { onDelete(item) }
        }

        private fun getFileIcon(type: FileType): Int = when (type) {
            FileType.MARKDOWN -> R.drawable.ic_file_md
            FileType.TEXT -> R.drawable.ic_file_txt
            FileType.JSON -> R.drawable.ic_file_json
            FileType.CSV -> R.drawable.ic_file_csv
            FileType.CODE -> R.drawable.ic_file_code
            FileType.IMAGE -> R.drawable.ic_image
            FileType.OTHER -> R.drawable.ic_file
        }

        private fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<ToolFileInfo>() {
        override fun areItemsTheSame(oldItem: ToolFileInfo, newItem: ToolFileInfo) =
            oldItem.path == newItem.path

        override fun areContentsTheSame(oldItem: ToolFileInfo, newItem: ToolFileInfo) =
            oldItem == newItem
    }
}

/**
 * 文件类型枚举
 */
enum class FileType {
    IMAGE, MARKDOWN, TEXT, JSON, CSV, CODE, OTHER
}

/**
 * 文件分类枚举（用于筛选）
 */
enum class FileCategory {
    IMAGE, FILE
}

/**
 * 工具文件信息数据类
 */
data class ToolFileInfo(
    val name: String,
    val path: String,
    val size: Long,
    val lastModified: Long,
    val type: FileType,
    val category: FileCategory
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
         * 从文件创建 ToolFileInfo
         */
        fun fromFile(file: File): ToolFileInfo {
            val name = file.name
            val type = detectFileType(name)
            val category = if (type == FileType.IMAGE) FileCategory.IMAGE else FileCategory.FILE
            return ToolFileInfo(
                name = name,
                path = file.absolutePath,
                size = file.length(),
                lastModified = file.lastModified(),
                type = type,
                category = category
            )
        }

        private fun detectFileType(name: String): FileType {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                ext in listOf("png", "jpg", "jpeg", "webp", "gif", "bmp") -> FileType.IMAGE
                ext == "md" -> FileType.MARKDOWN
                ext == "json" -> FileType.JSON
                ext == "csv" -> FileType.CSV
                ext in listOf("kt", "java", "py", "js", "ts", "xml", "html", "css", "sh") -> FileType.CODE
                ext in listOf("txt", "log", "text") -> FileType.TEXT
                else -> FileType.OTHER
            }
        }
    }
}
