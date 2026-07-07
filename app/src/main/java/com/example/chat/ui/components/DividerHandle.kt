package com.example.chat.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.toColorInt

/**
 * 分屏分割线拖拽手柄
 *
 * 支持三种方向：
 * - VERTICAL: 垂直分割线（左右分屏的中间线）
 * - HORIZONTAL: 水平分割线（上下分屏的中间线）
 * - BOTH: 中心交叉点（可同时拖拽两方向）
 *
 * 视觉宽度 4dp，触摸热区扩展 12dp，确保用户容易触摸
 */
@SuppressLint("ViewConstructor")
class DividerHandle(
    context: Context,
    private val orientation: Int
) : View(context) {

    companion object {
        const val VERTICAL = 0
        const val HORIZONTAL = 1
        const val BOTH = 2

        private const val TAG = "DividerHandle"
        private const val DIVIDER_VISUAL_SIZE_DP = 8f
        private const val TOUCH_EXPAND_DP = 20f
        private const val CENTER_HANDLE_SIZE_DP = 20f
    }

    /** 拖拽回调，dx/dy 为像素增量 */
    var onDrag: ((dx: Int, dy: Int) -> Unit)? = null

    /** 拖拽开始回调（用于开启硬件层等优化） */
    var onDragStart: (() -> Unit)? = null

    /** 拖拽结束回调（用于关闭硬件层等优化） */
    var onDragEnd: (() -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val touchExpand = (TOUCH_EXPAND_DP * density).toInt()
    private val visualSize = (DIVIDER_VISUAL_SIZE_DP * density).toInt()
    private val centerSize = (CENTER_HANDLE_SIZE_DP * density).toInt()

    private var lastX = 0f
    private var lastY = 0f
    private var isDragging = false

    // 颜色常量
    private val colorInactive = "#DADCE0".toColorInt()
    private val colorInactiveCenter = "#BDC1C6".toColorInt()
    private val colorActive = "#4285F4".toColorInt()  // Google Blue - 拖拽时高亮

    init {
        // 分割线视觉样式
        updateBackgroundColor(colorInactive, colorInactiveCenter)
        visibility = GONE
    }

    private fun updateBackgroundColor(inactiveColor: Int, centerColor: Int) {
        background = when (orientation) {
            HORIZONTAL -> GradientDrawable().apply {
                setColor(inactiveColor)
                cornerRadius = 2f * density
            }
            BOTH -> GradientDrawable().apply {
                setColor(centerColor)
                cornerRadius = 4f * density
            }
            else -> GradientDrawable().apply {
                setColor(inactiveColor)
                cornerRadius = 2f * density
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        when (orientation) {
            VERTICAL -> setMeasuredDimension(visualSize, MeasureSpec.getSize(heightMeasureSpec))
            HORIZONTAL -> setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), visualSize)
            BOTH -> setMeasuredDimension(centerSize, centerSize)
        }
    }

    /** 扩展触摸热区，让细分割线更容易触摸 */
    override fun getHitRect(outRect: Rect) {
        super.getHitRect(outRect)
        when (orientation) {
            VERTICAL -> {
                outRect.left -= touchExpand
                outRect.right += touchExpand
            }
            HORIZONTAL -> {
                outRect.top -= touchExpand
                outRect.bottom += touchExpand
            }
            BOTH -> {
                outRect.left -= touchExpand
                outRect.right += touchExpand
                outRect.top -= touchExpand
                outRect.bottom += touchExpand
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.rawX
                lastY = event.rawY
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                // 拖拽时切换为高亮颜色（视觉反馈）
                updateBackgroundColor("#4285F4".toColorInt(), "#4285F4".toColorInt())
                invalidate()
                onDragStart?.invoke()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    val dx = (event.rawX - lastX).toInt()
                    val dy = (event.rawY - lastY).toInt()
                    lastX = event.rawX
                    lastY = event.rawY
                    onDrag?.invoke(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // 恢复为默认颜色
                updateBackgroundColor(colorInactive, colorInactiveCenter)
                invalidate()
                onDragEnd?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 中心交叉点绘制拖拽指示（小圆点）
        if (orientation == BOTH && width > 0 && height > 0) {
            val paint = android.graphics.Paint().apply {
                color = "#9AA0A6".toColorInt()
                isAntiAlias = true
                style = android.graphics.Paint.Style.FILL
            }
            val cx = width / 2f
            val cy = height / 2f
            val radius = 2f * density
            canvas.drawCircle(cx, cy, radius, paint)
        }
    }
}
