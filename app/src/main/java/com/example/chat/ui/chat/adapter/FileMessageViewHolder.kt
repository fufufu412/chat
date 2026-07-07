package com.example.chat.ui.chat.adapter

import android.content.res.ColorStateList
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.databinding.ItemMessageFileBinding
import com.example.chat.ui.chat.ChatUiMessage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileMessageViewHolder(
    private val binding: ItemMessageFileBinding,
    private val onFileClick: ((String, String, String) -> Unit)?,
    private val onFileLongPress: ((String, String, String) -> Unit)?,
    private val onSkillFileLongPress: ((String, String, String, String) -> Unit)?,
    private val onMessageLongClick: ((ChatUiMessage, View) -> Unit)?
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.imageAvatar)
    }

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        if (showTimestamp) {
            binding.textTime.visibility = View.VISIBLE
            binding.textTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
        } else {
            binding.textTime.visibility = View.GONE
        }

        if (!botAvatarPath.isNullOrBlank() && File(botAvatarPath).exists()) {
            binding.imageAvatar.load(File(botAvatarPath)) {}
        }

        val fileType = message.fileType?.lowercase() ?: "txt"
        val fileName = message.fileName ?: "file"
        val filePath = message.filePath ?: ""
        val skillId = message.skillId

        binding.textFileName.text = ellipsizeFileName(fileName)
        // 脚本产物 JSON(filesDir/scripts-output/):点击后会被自动转 MD 渲染,这里也显示更友好的副标题
        val typeLabel = when {
            fileType == "json" && isScriptOutputArtifact(filePath) -> "完整数据"
            else -> fileType.uppercase()
        }
        binding.textFileInfo.text = "${formatFileSize(message.fileSize)} · $typeLabel"

        val (iconRes, iconTint) = getFileTypeVisuals(fileType)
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

    companion object {
        /**
         * 根据文件类型返回图标资源和图标 tint 颜色。
         * 背景统一白色，仅通过图标颜色区分文件格式。
         */
        fun getFileTypeVisuals(fileType: String): Pair<Int, ColorStateList> {
            val (iconRes, colorHex) = when (fileType.lowercase()) {
                "md", "markdown" -> R.drawable.ic_file_md to "#C4A69A"
                "txt", "text" -> R.drawable.ic_file_txt to "#7BA67B"
                "json" -> R.drawable.ic_file_json to "#7986CB"
                "csv" -> R.drawable.ic_file_csv to "#B8A04A"
                "xml", "html", "htm" -> R.drawable.ic_file_markup to "#9575CD"
                "kt", "java", "py", "js", "ts", "c", "cpp", "go", "rs", "swift" ->
                    R.drawable.ic_file_code to "#4DB6AC"
                else -> R.drawable.ic_file to "#9E9E9E"
            }
            return iconRes to ColorStateList.valueOf(android.graphics.Color.parseColor(colorHex))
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

        /**
         * 判断文件路径是否指向脚本产物目录(`filesDir/scripts-output/`)下的文件。
         * 用 substring 检查简单可靠,不需要 Context。
         */
        private fun isScriptOutputArtifact(filePath: String): Boolean {
            if (filePath.isBlank()) return false
            val normalized = filePath.replace('\\', '/')
            return normalized.contains("/${ObservationEnricher.ARTIFACT_DIR}/") ||
                normalized.endsWith("/${ObservationEnricher.ARTIFACT_DIR}")
        }
    }
}
