package com.example.chat.ui.floating.adapter

import android.animation.ValueAnimator
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.net.toUri
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.ui.floating.model.TimelineItem
import com.example.chat.ui.floating.model.ToolCallStatus
import java.util.UUID
import androidx.core.graphics.toColorInt

/**
 * 时间线适配器
 * 渲染类似终端的交互日志
 */
class TimelineAdapter : ListAdapter<TimelineItem, TimelineViewHolder>(TimelineDiffCallback()) {

    companion object {
        private const val TYPE_USER_MESSAGE = 0
        private const val TYPE_ASSISTANT_MESSAGE = 1
        private const val TYPE_TOOL_CALL = 2
        private const val TYPE_THINKING = 3
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is TimelineItem.UserMessage -> TYPE_USER_MESSAGE
            is TimelineItem.AssistantMessage -> TYPE_ASSISTANT_MESSAGE
            is TimelineItem.ToolCallLog -> TYPE_TOOL_CALL
            is TimelineItem.ThinkingIndicator -> TYPE_THINKING
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TimelineViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val view = inflater.inflate(R.layout.item_timeline_message, parent, false)
        return TimelineViewHolder(view)
    }

    override fun onBindViewHolder(holder: TimelineViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewDetachedFromWindow(holder: TimelineViewHolder) {
        super.onViewDetachedFromWindow(holder)
        holder.stopAnimations()
    }
}

class TimelineViewHolder(private val view: View) : RecyclerView.ViewHolder(view) {

    private val userMessageContainer: LinearLayout = view.findViewById(R.id.userMessageContainer)
    private val textUserMessage: TextView = view.findViewById(R.id.textUserMessage)
    private val imageUserAttachment: ImageView = view.findViewById(R.id.imageUserAttachment)

    private val assistantMessageContainer: LinearLayout = view.findViewById(R.id.assistantMessageContainer)
    private val textAssistantMessage: TextView = view.findViewById(R.id.textAssistantMessage)

    private val toolCallContainer: LinearLayout = view.findViewById(R.id.toolCallContainer)
    private val textToolArrow: TextView = view.findViewById(R.id.textToolArrow)
    private val textToolName: TextView = view.findViewById(R.id.textToolName)
    private val containerArguments: LinearLayout = view.findViewById(R.id.containerArguments)
    private val containerResult: LinearLayout = view.findViewById(R.id.containerResult)
    private val textToolStatus: TextView = view.findViewById(R.id.textToolStatus)
    private val textToolResult: TextView = view.findViewById(R.id.textToolResult)
    private val containerRunning: LinearLayout = view.findViewById(R.id.containerRunning)

    private val thinkingContainer: LinearLayout = view.findViewById(R.id.thinkingContainer)
    private val dot1: View = view.findViewById(R.id.dot1)
    private val dot2: View = view.findViewById(R.id.dot2)
    private val dot3: View = view.findViewById(R.id.dot3)
    private val textThinking: TextView = view.findViewById(R.id.textThinking)

    private var thinkingAnimator: ValueAnimator? = null

    fun bind(item: TimelineItem) {
        // 首先隐藏所有容器
        hideAllContainers()

        when (item) {
            is TimelineItem.UserMessage -> bindUserMessage(item)
            is TimelineItem.AssistantMessage -> bindAssistantMessage(item)
            is TimelineItem.ToolCallLog -> bindToolCall(item)
            is TimelineItem.ThinkingIndicator -> bindThinking(item)
        }
    }

    private fun hideAllContainers() {
        userMessageContainer.visibility = View.GONE
        assistantMessageContainer.visibility = View.GONE
        toolCallContainer.visibility = View.GONE
        thinkingContainer.visibility = View.GONE
        stopAnimations()
    }

    private fun bindUserMessage(item: TimelineItem.UserMessage) {
        userMessageContainer.visibility = View.VISIBLE
        textUserMessage.text = item.content

        // 图片附件 - 保持原图比例
        if (item.imageUrl != null) {
            imageUserAttachment.visibility = View.VISIBLE
            // 使用 Coil 的 size(maxSize, maxSize) 限制图片加载尺寸
            val maxSize = (200 * imageUserAttachment.resources.displayMetrics.density).toInt()
            imageUserAttachment.load(item.imageUrl.toUri()) {
                crossfade(true)
                size(maxSize, maxSize)
                allowHardware(false)  // 确保图片正确显示
            }
        } else {
            imageUserAttachment.visibility = View.GONE
        }
    }

    private fun bindAssistantMessage(item: TimelineItem.AssistantMessage) {
        assistantMessageContainer.visibility = View.VISIBLE
        textAssistantMessage.text = item.content

        // 流式输出时显示动画
        if (item.isStreaming) {
            startStreamingAnimation()
        }
    }

    private fun bindToolCall(item: TimelineItem.ToolCallLog) {
        toolCallContainer.visibility = View.VISIBLE

        // 设置工具调用卡片宽度与AI消息气泡一致（260dp）
        val density = view.resources.displayMetrics.density
        val toolCardWidth = (260 * density).toInt()
        val lp = toolCallContainer.layoutParams
        if (lp != null && lp.width != toolCardWidth) {
            lp.width = toolCardWidth
            toolCallContainer.layoutParams = lp
        }

        // 莫兰迪色系：箭头颜色根据状态变化
        val arrowColor = when (item.status) {
            ToolCallStatus.RUNNING -> "#8B9DC3"  // 莫兰迪蓝
            ToolCallStatus.SUCCESS -> "#8B9A8B"  // 莫兰迪绿
            ToolCallStatus.ERROR -> "#C9A9A6"    // 莫兰迪粉
        }
        textToolArrow.setTextColor(android.graphics.Color.parseColor(arrowColor))

        // 工具名称 - monospace 字体
        textToolName.text = item.toolName
        textToolName.typeface = Typeface.MONOSPACE

        // 参数列表 - 缩进显示，莫兰迪灰色
        containerArguments.removeAllViews()
        if (item.arguments.isNotEmpty()) {
            item.arguments.forEach { (key, value) ->
                val argView = TextView(view.context).apply {
                    text = "$key: $value"
                    textSize = 12f
                    setTextColor("#7D8A8E".toColorInt())  // 莫兰迪灰
                    typeface = Typeface.MONOSPACE
                    setPadding(0, 2, 0, 2)
                }
                containerArguments.addView(argView)
            }
        }

        // 结果显示 - 莫兰迪色系
        when (item.status) {
            ToolCallStatus.RUNNING -> {
                containerRunning.visibility = View.VISIBLE
                containerResult.visibility = View.GONE
            }
            ToolCallStatus.SUCCESS -> {
                containerRunning.visibility = View.GONE
                containerResult.visibility = View.VISIBLE
                textToolStatus.text = "✓"
                textToolStatus.setTextColor(android.graphics.Color.parseColor("#8B9A8B"))  // 莫兰迪绿

                val durationText = item.durationMs?.let { " (${it / 1000.0}s)" } ?: ""
                textToolResult.text = "success$durationText"
                textToolResult.setTextColor(android.graphics.Color.parseColor("#7D8A8E"))  // 莫兰迪灰
            }
            ToolCallStatus.ERROR -> {
                containerRunning.visibility = View.GONE
                containerResult.visibility = View.VISIBLE
                textToolStatus.text = "✗"
                textToolStatus.setTextColor(android.graphics.Color.parseColor("#C9A9A6"))  // 莫兰迪粉

                val errorText = item.result ?: "error"
                textToolResult.text = errorText.take(50)
                textToolResult.setTextColor(android.graphics.Color.parseColor("#C9A9A6"))  // 莫兰迪粉
            }
        }
    }

    private fun bindThinking(item: TimelineItem.ThinkingIndicator) {
        thinkingContainer.visibility = View.VISIBLE
        textThinking.text = item.message
        startThinkingAnimation()
    }

    private fun startThinkingAnimation() {
        // 跳动动画
        thinkingAnimator?.cancel()

        val dots = listOf(dot1, dot2, dot3)
        var currentDot = 0

        thinkingAnimator = ValueAnimator.ofInt(0, 2).apply {
            duration = 400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART

            addUpdateListener { animator ->
                val value = animator.animatedValue as Int
                dots.forEachIndexed { index, dot ->
                    dot.alpha = if (index == value) 1f else 0.3f
                    dot.scaleX = if (index == value) 1.2f else 1f
                    dot.scaleY = if (index == value) 1.2f else 1f
                }
            }
            start()
        }
    }

    private fun startStreamingAnimation() {
        // TODO: 流式输出动画
    }

    fun stopAnimations() {
        thinkingAnimator?.cancel()
        thinkingAnimator = null
    }
}

class TimelineDiffCallback : DiffUtil.ItemCallback<TimelineItem>() {
    override fun areItemsTheSame(oldItem: TimelineItem, newItem: TimelineItem): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: TimelineItem, newItem: TimelineItem): Boolean {
        return oldItem == newItem
    }
}