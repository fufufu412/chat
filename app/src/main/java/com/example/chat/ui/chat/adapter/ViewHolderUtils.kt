package com.example.chat.ui.chat.adapter

import android.app.Activity
import android.content.Context
import androidx.recyclerview.widget.DiffUtil
import com.example.chat.ui.chat.ChatUiMessage
import java.util.Calendar
import java.util.Date

/**
 * 从 Context 中找到 Activity
 */
fun Context.findActivity(): Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

/**
 * 静态时间戳格式化（供各 ViewHolder 使用）
 */
fun formatTimestampStatic(timestamp: Long): String {
    val sdf = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
    val timeStr = sdf.format(Date(timestamp))

    val now = Calendar.getInstance()
    val msgTime = Calendar.getInstance().apply { timeInMillis = timestamp }

    return when {
        isSameDay(now, msgTime) -> timeStr
        isYesterday(now, msgTime) -> "昨天 $timeStr"
        else -> {
            val dateSdf = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            dateSdf.format(Date(timestamp))
        }
    }
}

private fun isSameDay(cal1: Calendar, cal2: Calendar): Boolean {
    return cal1.get(Calendar.YEAR) == cal2.get(Calendar.YEAR) &&
            cal1.get(Calendar.DAY_OF_YEAR) == cal2.get(Calendar.DAY_OF_YEAR)
}

private fun isYesterday(today: Calendar, other: Calendar): Boolean {
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return isSameDay(yesterday, other)
}

/**
 * Chat 消息 DiffCallback
 */
class ChatDiffCallback : DiffUtil.ItemCallback<ChatUiMessage>() {
    override fun areItemsTheSame(oldItem: ChatUiMessage, newItem: ChatUiMessage): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: ChatUiMessage, newItem: ChatUiMessage): Boolean {
        return oldItem == newItem
    }
}

// Payload 常量（用于部分更新）
const val PAYLOAD_CACHE_EXPIRED = "cache_expired"
const val PAYLOAD_CACHE_REFRESHED = "cache_refreshed"

/**
 * 双击检测器
 * 用于 ViewHolder 中的头像/消息双击检测逻辑
 */
class DoubleClickDetector(
    private val thresholdMs: Long = 300L
) {
    private var lastClickTime = 0L
    private var lastClickedId: String? = null

    /**
     * 检测是否为双击
     * @param id 当前点击的消息 ID
     * @return true 表示是双击
     */
    fun isDoubleClick(id: String): Boolean {
        val currentTime = System.currentTimeMillis()
        val isDoubleClick = lastClickedId == id &&
            (currentTime - lastClickTime) < thresholdMs
        lastClickedId = id
        lastClickTime = currentTime
        return isDoubleClick
    }

    /** 重置状态 */
    fun reset() {
        lastClickTime = 0L
        lastClickedId = null
    }
}