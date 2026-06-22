package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.databinding.ItemMessageFileUserBinding
import com.example.chat.ui.chat.ChatUiMessage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 用户发送的文件消息卡片：右对齐、用户头像、白色背景 + 图标颜色区分格式。
 * 点击 / 长按交互与 AI 文件卡片一致（预览 / 分享）。
 */
class UserFileMessageViewHolder(
    private val binding: ItemMessageFileUserBinding,
    private val onFileClick: ((String, String, String) -> Unit)?,
    private val onFileLongPress: ((String, String, String) -> Unit)?,
    private val onSkillFileLongPress: ((String, String, String, String) -> Unit)?,
    private val onMessageLongClick: ((ChatUiMessage, View) -> Unit)?
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.imageUserAvatar)
    }

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, userAvatarPath: String?) {
        if (showTimestamp) {
            binding.textTime.visibility = View.VISIBLE
            binding.textTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
        } else {
            binding.textTime.visibility = View.GONE
        }

        if (!userAvatarPath.isNullOrBlank() && File(userAvatarPath).exists()) {
            binding.imageUserAvatar.load(File(userAvatarPath)) {}
        }

        val fileType = message.fileType?.lowercase() ?: "txt"
        val fileName = message.fileName ?: "file"
        val filePath = message.filePath ?: ""
        val skillId = message.skillId

        binding.textFileName.text = FileMessageViewHolder.ellipsizeFileName(fileName)
        binding.textFileInfo.text = "${FileMessageViewHolder.formatFileSize(message.fileSize)} · ${fileType.uppercase()}"

        val (iconRes, iconTint) = FileMessageViewHolder.getFileTypeVisuals(fileType)
        binding.imageFileIcon.setImageResource(iconRes)
        binding.imageFileIcon.imageTintList = iconTint

        binding.fileCard.setOnClickListener {
            onFileClick?.invoke(filePath, fileName, fileType)
        }

        binding.fileCard.setOnLongClickListener {
            // ★ 技能文件长按优先调用 onSkillFileLongPress，跳转 SkillManager
            if (skillId != null && onSkillFileLongPress != null) {
                onSkillFileLongPress.invoke(skillId, filePath, fileName, fileType)
            } else {
                onFileLongPress?.invoke(filePath, fileName, fileType)
            }
            true
        }

        // 长按整条消息显示上下文菜单
        binding.root.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.fileCard)
            true
        }
    }
}
