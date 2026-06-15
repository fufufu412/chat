package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation
import com.example.chat.R
import com.example.chat.databinding.ItemMessageFileBinding
import com.example.chat.ui.chat.ChatUiMessage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileMessageViewHolder(
    private val binding: ItemMessageFileBinding,
    private val onFileClick: ((String, String, String) -> Unit)?,
    private val onFileLongPress: ((String, String, String) -> Unit)?
) : RecyclerView.ViewHolder(binding.root) {

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        if (showTimestamp) {
            binding.textTime.visibility = View.VISIBLE
            binding.textTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
        } else {
            binding.textTime.visibility = View.GONE
        }

        if (!botAvatarPath.isNullOrBlank() && File(botAvatarPath).exists()) {
            binding.imageAvatar.load(File(botAvatarPath)) {
                transformations(RoundedCornersTransformation(8f))
            }
        }

        val fileType = message.fileType?.lowercase() ?: "txt"
        val fileName = message.fileName ?: "file"
        val filePath = message.filePath ?: ""

        binding.textFileName.text = ellipsizeFileName(fileName)
        binding.textFileInfo.text = "${formatFileSize(message.fileSize)} · ${fileType.uppercase()}"

        val (iconRes, bgRes) = getFileTypeVisuals(fileType)
        binding.imageFileIcon.setImageResource(iconRes)
        binding.fileCard.setBackgroundResource(bgRes)

        binding.fileCard.setOnClickListener {
            onFileClick?.invoke(filePath, fileName, fileType)
        }

        binding.fileCard.setOnLongClickListener {
            onFileLongPress?.invoke(filePath, fileName, fileType)
            true
        }
    }

    companion object {
        fun getFileTypeVisuals(fileType: String): Pair<Int, Int> {
            return when (fileType.lowercase()) {
                "md", "markdown" -> R.drawable.ic_file_md to R.drawable.bg_file_card_md
                "txt", "text" -> R.drawable.ic_file_txt to R.drawable.bg_file_card_txt
                "json" -> R.drawable.ic_file_json to R.drawable.bg_file_card_json
                "csv" -> R.drawable.ic_file_csv to R.drawable.bg_file_card_csv
                "xml", "html", "htm" -> R.drawable.ic_file_markup to R.drawable.bg_file_card_markup
                "kt", "java", "py", "js", "ts", "c", "cpp", "go", "rs", "swift" ->
                    R.drawable.ic_file_code to R.drawable.bg_file_card_code
                else -> R.drawable.ic_file to R.drawable.bg_file_card_default
            }
        }

        fun formatFileSize(bytes: Long): String {
            return when {
                bytes < 1024 -> "$bytes B"
                bytes < 1024 * 1024 -> "${bytes / 1024} KB"
                else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            }
        }

        /**
         * 文件名过长时省略：仅截断主名部分并以 … 结尾，后缀名（含 .）完整保留。
         * @param maxNameChars 主名（不含后缀）最大保留字符数，超出则截断加省略号
         */
        fun ellipsizeFileName(fileName: String, maxNameChars: Int = 16): String {
            val dotIndex = fileName.lastIndexOf('.')
            // 无后缀（或以.开头的隐藏文件没有真正后缀）按整体处理
            if (dotIndex <= 0) {
                return if (fileName.length > maxNameChars) {
                    fileName.take(maxNameChars) + "…"
                } else {
                    fileName
                }
            }
            val baseName = fileName.substring(0, dotIndex)
            val ext = fileName.substring(dotIndex) // 含 "."
            return if (baseName.length > maxNameChars) {
                baseName.take(maxNameChars) + "…" + ext
            } else {
                fileName
            }
        }
    }
}
