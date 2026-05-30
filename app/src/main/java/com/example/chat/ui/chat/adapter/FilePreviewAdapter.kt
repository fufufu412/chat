package com.example.chat.ui.chat.adapter

import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemFilePreviewBinding
import com.example.chat.infra.file.FileParser
import com.example.chat.ui.chat.model.ParseState
import com.example.chat.ui.chat.model.PendingFile

class FilePreviewAdapter(
    private val onRemove: (Uri) -> Unit
) : ListAdapter<PendingFile, FilePreviewAdapter.VH>(Diff()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemFilePreviewBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding, onRemove)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    class VH(
        private val binding: ItemFilePreviewBinding,
        private val onRemove: (Uri) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(file: PendingFile) {
            binding.textFileName.text = file.fileName
            binding.textFileInfo.text =
                "${FileParser.formatFileSize(file.fileSize)} · ${file.fileType.uppercase()}"

            val (iconRes, _) = FileMessageViewHolder.getFileTypeVisuals(file.fileType)
            binding.imageFileIcon.setImageResource(iconRes)

            // 内容预览
            if (!file.contentPreview.isNullOrBlank()) {
                binding.textContentPreview.visibility = View.VISIBLE
                binding.textContentPreview.text = file.contentPreview
            } else {
                binding.textContentPreview.visibility = View.GONE
            }

            // 解析状态
            when (file.parseState) {
                ParseState.PENDING -> {
                    binding.textParseState.text = "等待解析"
                    binding.textParseState.setTextColor(Color.GRAY)
                }
                ParseState.PARSING -> {
                    binding.textParseState.text = "正在解析..."
                    binding.textParseState.setTextColor(Color.parseColor("#2196F3"))
                }
                ParseState.SUCCESS -> {
                    binding.textParseState.text = "解析成功 ✓"
                    binding.textParseState.setTextColor(Color.parseColor("#4CAF50"))
                }
                ParseState.FAILED -> {
                    binding.textParseState.text = "解析失败 ✗ ${file.error ?: ""}"
                    binding.textParseState.setTextColor(Color.parseColor("#F44336"))
                }
            }

            binding.btnRemoveFile.setOnClickListener { onRemove(file.uri) }
        }
    }

    class Diff : DiffUtil.ItemCallback<PendingFile>() {
        override fun areItemsTheSame(o: PendingFile, n: PendingFile) = o.uri == n.uri
        override fun areContentsTheSame(o: PendingFile, n: PendingFile) = o == n
    }
}
