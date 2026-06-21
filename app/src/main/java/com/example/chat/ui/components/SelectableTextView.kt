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
 * 在文字行内绘制莫兰迪绿色竖线，竖线从行顶向下延伸穿过行底，
 * 与底部圆点手柄无缝衔接，形成一体化的选择指示器。
 */
class SelectableTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 竖线像素宽度 */
    private val barWidthPx: Float = 1.5f * resources.displayMetrics.density

    /** 竖线向下延伸超过 lineBottom 的距离，用于和底部圆点手柄无缝衔接 */
    private val extendBelowLinePx: Float = 8f * resources.displayMetrics.density

    init {
        handlePaint.color = ContextCompat.getColor(context, R.color.text_select_handle)
        handlePaint.style = Paint.Style.FILL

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
     * 在字符间隙位置绘制竖线。
     * 竖线从 lineTop 延伸到 lineBottom + extendBelowLinePx，
     * 与 Android 放置在 lineBottom 下方的圆点手柄无缝衔接。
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

        val centerX = layout.getPrimaryHorizontal(offset)
        val left = centerX - barWidthPx / 2f
        val right = centerX + barWidthPx / 2f

        canvas.drawRoundRect(
            RectF(left, lineTop, right, lineBottom + extendBelowLinePx),
            barWidthPx / 2f,
            barWidthPx / 2f,
            handlePaint
        )
    }
}
