package com.example.chat.ui.floating.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.ui.floating.model.FloatingChatMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 侧边栏摘要数据
 */
data class SidebarSummaryItem(
    val id: String,
    val messageId: String,  // 对应的时间线消息ID
    val summary: String,    // 摘要文本
    val timestamp: Long
)

/**
 * 侧边栏摘要适配器
 */
class SidebarAdapter(
    private val onItemClick: (SidebarSummaryItem) -> Unit
) : ListAdapter<SidebarSummaryItem, SidebarViewHolder>(SidebarDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SidebarViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val view = inflater.inflate(R.layout.item_sidebar_summary, parent, false)
        return SidebarViewHolder(view, onItemClick)
    }

    override fun onBindViewHolder(holder: SidebarViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}

class SidebarViewHolder(
    private val view: View,
    private val onItemClick: (SidebarSummaryItem) -> Unit
) : RecyclerView.ViewHolder(view) {

    private val textSummary: TextView = view.findViewById(R.id.textSummary)
    private val textTimestamp: TextView = view.findViewById(R.id.textTimestamp)

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun bind(item: SidebarSummaryItem) {
        textSummary.text = item.summary
        textTimestamp.text = timeFormat.format(Date(item.timestamp))

        view.setOnClickListener {
            onItemClick(item)
        }
    }
}

class SidebarDiffCallback : DiffUtil.ItemCallback<SidebarSummaryItem>() {
    override fun areItemsTheSame(oldItem: SidebarSummaryItem, newItem: SidebarSummaryItem): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: SidebarSummaryItem, newItem: SidebarSummaryItem): Boolean {
        return oldItem == newItem
    }
}
