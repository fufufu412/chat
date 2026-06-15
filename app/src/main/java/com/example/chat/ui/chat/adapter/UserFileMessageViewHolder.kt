package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation
import com.example.chat.databinding.ItemMessageFileUserBinding
import com.example.chat.ui.chat.ChatUiMessage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 用户发送的文件消息卡片：右对齐、用户头像、用户配色。
 * 点击 / 长按交互与 AI 文件卡片一致（预览 / 分享）。
 */
class UserFileMessageViewHolder(
    private val binding: ItemMessageFileUserBinding,
    private val onFileClick: ((String, String, String) -> Unit)?,
    private val onFileLongPress: ((String, String, String) -> Unit)?
) : RecyclerView.ViewHolder(binding.root) {

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, userAvatarPath: String?) {
        if (showTimestamp) {
            binding.textTime.visibility = View.VISIBLE
            binding.textTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
        } else {
            binding.textTime.visibility = View.GONE
        }

        if (!userAvatarPath.isNullOrBlank() && File(userAvatarPath).exists()) {
            binding.imageUserAvatar.load(File(userAvatarPath)) {
                transformations(RoundedCornersTransformation(8f))
            }
        }

        val fileType = message.fileType?.lowercase() ?: "txt"
        val fileName = message.fileName ?: "file"
        val filePath = message.filePath ?: ""

        binding.textFileName.text = FileMessageViewHolder.ellipsizeFileName(fileName)
        binding.textFileInfo.text = "${FileMessageViewHolder.formatFileSize(message.fileSize)} · ${fileType.uppercase()}"

        val (iconRes, _) = FileMessageViewHolder.getFileTypeVisuals(fileType)
        binding.imageFileIcon.setImageResource(iconRes)

        binding.fileCard.setOnClickListener {
            onFileClick?.invoke(filePath, fileName, fileType)
        }

        binding.fileCard.setOnLongClickListener {
            onFileLongPress?.invoke(filePath, fileName, fileType)
            true
        }
    }
}
