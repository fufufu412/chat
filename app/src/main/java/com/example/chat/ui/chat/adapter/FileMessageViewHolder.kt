package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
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
                transformations(CircleCropTransformation())
            }
        }

        val fileType = message.fileType?.lowercase() ?: "txt"
        val fileName = message.fileName ?: "file"
        val filePath = message.filePath ?: ""

        binding.textFileName.text = fileName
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
    }
}
