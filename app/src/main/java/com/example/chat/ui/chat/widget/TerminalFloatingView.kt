package com.example.chat.ui.chat.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Outline
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.chat.R

/**
 * 终端悬浮窗 View
 *
 * 设计：
 * - 正方形（1:1），尺寸 = min(60% 屏宽, 50% 屏高)，位置上半屏居中
 * - 标题栏：左侧三色点（macOS 风格红黄绿）+ 居中 "Thinking…" 文本 + 右侧 Apple logo
 * - 分割线 + 内容区（独立的 TerminalLogView，与原 terminalCard 共享 streamLog 数据）
 * - **Apple logo 长按拖拽**：短按还原、长按进入拖拽模式
 *
 * 拖拽手势：
 * - 短按（< 长按阈值）→ 触发还原
 * - 长按 → 进入拖拽模式，缩放反馈 + 震动
 * - 拖动中 → 跟随手指移动（边界裁剪）
 * - 释放 → 结束拖拽，缩放恢复
 */
@SuppressLint("ViewConstructor")
class TerminalFloatingView(
    context: Context,
    private val messageId: String
) : FrameLayout(context) {

    /** 内容渲染器（独立实例，与原 terminalCard 共享数据源） */
    private val terminalLog: TerminalLogView

    /** 标题 TextView（Connecting/Thinking 状态切换） */
    private val titleText: TextView

    /** 还原回调（短按 Apple logo 触发） */
    var onRestore: ((messageId: String) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val screenWidth = context.resources.displayMetrics.widthPixels
    private val screenHeight = context.resources.displayMetrics.heightPixels

    // ───────── 拖拽手势相关状态 ─────────
    private var isDragging = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var longPressRunnable: Runnable? = null
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        // 圆角 + 阴影（与原 terminalCard 的 Mac 边框保持一致：14dp 圆角）
        elevation = 8f * density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 14f * density)
            }
        }
        clipToOutline = true
        // 使用统一的 Mac 边框 drawable（与 typing 卡片里的 terminalCard 视觉一致）
        setBackgroundResource(R.drawable.bg_terminal)

        // 垂直 LinearLayout：标题栏 + 分割线 + 内容区
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(root)

        // ───────── 标题栏：左侧三色点 + 居中标题 + 右侧 Apple logo ─────────
        val titleBar = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            // 时尚薯风格：去掉底色，让 bg_terminal 的彩色药丸透出
            setPadding(
                (10 * density).toInt(),
                (8 * density).toInt(),
                (10 * density).toInt(),
                (8 * density).toInt()
            )
        }
        root.addView(titleBar)

        // 左侧三色灯
        val dotsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        }
        val dotSize = (10 * density).toInt()
        val dotMargin = (6 * density).toInt()
        listOf(
            R.drawable.dot_macos_red,
            R.drawable.dot_macos_yellow,
            R.drawable.dot_macos_green
        ).forEachIndexed { index, drawableRes ->
            val dot = View(context).apply {
                background = androidx.core.content.ContextCompat.getDrawable(context, drawableRes)
                layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                    if (index > 0) marginStart = dotMargin
                }
            }
            dotsContainer.addView(dot)
        }
        titleBar.addView(dotsContainer)

        // 居中标题（默认 Connecting…，与原 terminalCard 状态同步）
        // 时尚薯风格：深色 + 白色阴影，在彩色药丸背景上仍清晰
        titleText = TextView(context).apply {
            text = "Connecting…"
            setTextColor("#3A3A3C".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setShadowLayer(4f, 0f, 0f, android.graphics.Color.WHITE)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            includeFontPadding = false
            letterSpacing = 0.02f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        titleBar.addView(titleText)

        // 右侧 Apple logo 按钮（短按=还原 / 长按=拖拽）
        val appleBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_iphone)
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            val size = (22 * density).toInt()
            layoutParams = FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            setPadding((3 * density).toInt(), (3 * density).toInt(), (3 * density).toInt(), (3 * density).toInt())
            setColorFilter("#3A3A3C".toColorInt())
            contentDescription = "短按还原 / 长按拖拽"
            setOnTouchListener { v, event -> handleAppleIconTouch(v, event) }
        }
        titleBar.addView(appleBtn)

        // ───────── 标题栏与内容区之间的细分隔线 ─────────
        val separator = View(context).apply {
            setBackgroundColor("#EDEAE2".toColorInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (0.5f * density).toInt()
            )
        }
        root.addView(separator)

        // ───────── 内容区：TerminalLogView（共享 streamLog 数据）─────────
        terminalLog = TerminalLogView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f  // weight=1 撑满剩余空间（与原 terminalCard 行为一致）
            )
            // 时尚薯风格：白色背景覆盖药丸，保证终端文字可读性
            setBackgroundColor(android.graphics.Color.WHITE)
            setPadding(
                (12 * density).toInt(),
                (10 * density).toInt(),
                (12 * density).toInt(),
                (10 * density).toInt()
            )
        }
        root.addView(terminalLog)

        // ───────── 正方形尺寸：min(60% 屏宽, 50% 屏高) ─────────
        val targetSize = minOf(
            (screenWidth * 0.6).toInt(),
            (screenHeight * 0.5).toInt()
        )
        layoutParams = MarginLayoutParams(targetSize, targetSize).apply {
            // 上半屏水平居中
            leftMargin = (screenWidth - targetSize) / 2
            topMargin = (40 * density).toInt()
        }
    }

    /**
     * Apple 图标触摸事件处理
     * - 短按：触发还原
     * - 长按：进入拖拽模式
     * - 拖动：跟随手指移动悬浮窗
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun handleAppleIconTouch(v: View, event: MotionEvent): Boolean {
        // 找到真正的悬浮窗（Apple 图标 → titleBar → LinearLayout → 本 FrameLayout）
        val floatingView = (v.parent.parent.parent as? View) ?: this
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                // 阻止父布局拦截触摸事件（保证手指移出 Apple 图标后仍能继续拖动）
                v.parent?.requestDisallowInterceptTouchEvent(true)
                // 记录初始触摸位置
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                isDragging = false
                // 调度长按检测
                cancelPendingLongPress()
                longPressRunnable = Runnable {
                    isDragging = true
                    // 震动反馈
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    // 视觉反馈：放大 1.05x
                    floatingView.animate()
                        .scaleX(1.05f)
                        .scaleY(1.05f)
                        .setDuration(150L)
                        .start()
                    // 提升阴影
                    floatingView.elevation = 12f * density
                }
                postDelayed(longPressRunnable, longPressTimeout)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastTouchX
                val dy = event.rawY - lastTouchY
                lastTouchX = event.rawX
                lastTouchY = event.rawY

                // 检测是否在长按触发前就移动了超过 touchSlop
                val totalDx = Math.abs(event.rawX - initialTouchX)
                val totalDy = Math.abs(event.rawY - initialTouchY)
                if (!isDragging && (totalDx > touchSlop || totalDy > touchSlop)) {
                    // 移动超过阈值 → 取消长按（用户意图是滑动而非长按）
                    cancelPendingLongPress()
                }

                if (isDragging) {
                    // 拖拽模式：移动悬浮窗
                    val newX = floatingView.x + dx
                    val newY = floatingView.y + dy
                    // 边界裁剪：保持悬浮窗完全在屏幕内
                    val margin = 8 * density
                    val minX = margin
                    val maxX = screenWidth - floatingView.width - margin
                    val minY = margin
                    val maxY = screenHeight - floatingView.height - margin
                    floatingView.x = newX.coerceIn(minX, maxX)
                    floatingView.y = newY.coerceIn(minY, maxY)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelPendingLongPress()
                if (isDragging) {
                    // 拖拽结束：缩放和阴影恢复
                    floatingView.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150L)
                        .start()
                    floatingView.elevation = 6f * density
                } else {
                    // 短按：触发还原
                    onRestore?.invoke(messageId)
                }
                isDragging = false
                return true
            }
        }
        return false
    }

    private fun cancelPendingLongPress() {
        longPressRunnable?.let { removeCallbacks(it) }
        longPressRunnable = null
    }

    /**
     * 设置标题（与原 terminalCard 状态同步：Connecting / Thinking）
     */
    fun setTitle(title: String) {
        titleText.text = title
    }

    /**
     * 渲染内容（由 TypingMessageViewHolder.forceRender 调用）
     */
    fun renderContent(lines: List<ThinkingStreamLog.Line>, preserveScroll: Boolean = false) {
        terminalLog.render(lines, preserveScroll)
    }

    /**
     * 清空内容
     */
    fun clearContent() {
        terminalLog.text = ""
    }

    companion object {
        private const val TAG = "TerminalFloatingView"
    }
}
