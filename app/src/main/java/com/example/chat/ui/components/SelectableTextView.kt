package com.example.chat.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Selection
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import com.example.chat.R

/**
 * 支持文字选中的自定义 TextView。
 *
 * 在文字行内绘制莫兰迪绿色竖线作为选择边界指示，
 * 竖线精确对齐到字符间隙位置，不与文字重叠。
 */
class SelectableTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 竖线像素宽度（1.5dp，足够细不遮挡字符） */
    private val handleWidthPx: Float = 1.5f * resources.displayMetrics.density

    init {
        handlePaint.color = ContextCompat.getColor(context, R.color.text_select_handle)
        handlePaint.style = Paint.Style.FILL

        // 确保 textIsSelectable 生效
        setTextIsSelectable(true)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawSelectionHandles(canvas)
    }

    private fun drawSelectionHandles(canvas: Canvas) {
        val textContent: CharSequence = text ?: return
        val selStart = Selection.getSelectionStart(textContent)
        val selEnd = Selection.getSelectionEnd(textContent)

        if (selStart == selEnd || selStart < 0 || selEnd < 0) return
        if (selStart >= textContent.length || selEnd > textContent.length) return

        val layout = layout ?: return
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)

        drawHandleAtOffset(canvas, layout, start)
        drawHandleAtOffset(canvas, layout, end)
    }

    /**
     * 在指定字符偏移量位置绘制竖线。
     * 竖线中心对齐到 getPrimaryHorizontal(offset)，即字符间隙位置。
     */
    private fun drawHandleAtOffset(
        canvas: Canvas,
        layout: android.text.Layout,
        offset: Int
    ) {
        if (offset < 0) return

        val line = layout.getLineForOffset(offset)
        val lineTop = layout.getLineTop(line).toFloat()
        val lineBottom = layout.getLineBottom(line).toFloat()

        // getPrimaryHorizontal(offset) 返回 offset 字符的起始 x，
        // 即左侧字符的右边缘与当前字符的左边缘之间的间隙
        val centerX = layout.getPrimaryHorizontal(offset)

        val left = centerX - handleWidthPx / 2f
        val right = centerX + handleWidthPx / 2f

        canvas.drawRoundRect(
            RectF(left, lineTop, right, lineBottom),
            handleWidthPx / 2f,
            handleWidthPx / 2f,
            handlePaint
        )
    }
}
