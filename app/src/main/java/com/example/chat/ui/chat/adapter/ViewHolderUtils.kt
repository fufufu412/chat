package com.example.chat.ui.chat.adapter

import android.app.Activity
import android.content.Context
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.recyclerview.widget.DiffUtil
import com.example.chat.ui.chat.ChatUiMessage
import java.util.Calendar
import java.util.Date

/**
 * 头像圆角矩形裁剪工具
 * 与 ContactsAdapter 中的实现保持一致，使用 ViewOutlineProvider + clipToOutline
 * 优势：不依赖图片加载库的 transformation，对任何加载方式都生效
 */
object AvatarClipHelper {
    private const val CORNER_RADIUS_DP = 8

    fun applyRoundedRectClip(view: View) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val radius = CORNER_RADIUS_DP * v.resources.displayMetrics.density
                outline.setRoundRect(0, 0, v.width, v.height, radius)
            }
        }
        view.clipToOutline = true
    }
}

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

    /**
     * 增量 payload：当仅部分字段变化时返回具体 payload，避免全量 rebind。
     * 未识别的变化组合返回 null，走全量 rebind。
     */
    override fun getChangePayload(oldItem: ChatUiMessage, newItem: ChatUiMessage): Any? {
        // 只有 content 变化 → 流式增量更新（最高频场景）
        if (oldItem.content != newItem.content &&
            oldItem.copy(content = newItem.content) == newItem) {
            return PAYLOAD_CONTENT_CHANGED
        }
        // 只有音频状态变化
        if ((oldItem.isAudioLoading != newItem.isAudioLoading ||
             oldItem.audioFilePath != newItem.audioFilePath ||
             oldItem.audioDuration != newItem.audioDuration) &&
            oldItem.copy(
                isAudioLoading = newItem.isAudioLoading,
                audioFilePath = newItem.audioFilePath,
                audioDuration = newItem.audioDuration
            ) == newItem) {
            return PAYLOAD_AUDIO_CHANGED
        }
        // 只有 TTL 变化（兜底，已有独立处理路径）
        if (oldItem.mcpAppTtlExpiresAt != newItem.mcpAppTtlExpiresAt &&
            oldItem.copy(mcpAppTtlExpiresAt = newItem.mcpAppTtlExpiresAt) == newItem) {
            return PAYLOAD_TTL_CHANGED
        }
        // 只有撤回状态变化
        if (oldItem.isRevoked != newItem.isRevoked &&
            oldItem.copy(isRevoked = newItem.isRevoked) == newItem) {
            return PAYLOAD_REVOKED_CHANGED
        }
        // 其他任何组合变化 → 走全量 rebind
        return null
    }
}

// Payload 常量（用于部分更新）
const val PAYLOAD_CACHE_EXPIRED = "cache_expired"
const val PAYLOAD_CACHE_REFRESHED = "cache_refreshed"
const val PAYLOAD_CONTENT_CHANGED = "content_changed"    // 流式文本内容变化
const val PAYLOAD_AUDIO_CHANGED = "audio_changed"        // 音频状态变化
const val PAYLOAD_TTL_CHANGED = "ttl_changed"            // MCP App TTL 变化
const val PAYLOAD_REVOKED_CHANGED = "revoked_changed"   // 消息撤回状态变化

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