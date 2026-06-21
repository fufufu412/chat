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
 * 在文字行内绘制莫兰迪绿色竖线作为选择手柄，
 * 替代 Android 默认的下方水滴手柄（始终在文字行下方，无法移入行内）。
 */
class SelectableTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 竖线实际像素宽度 */
    private val handleWidthPx: Float = 2f * resources.displayMetrics.density

    init {
        handlePaint.color = ContextCompat.getColor(context, R.color.text_select_handle)
        handlePaint.style = Paint.Style.FILL

        // 确保 textIsSelectable 生效
        setTextIsSelectable(true)
    }

    override fun onDraw(canvas: Canvas) {
        // 先让父类绘制文字和高亮背景
        super.onDraw(canvas)

        // 绘制选择竖线
        drawSelectionHandles(canvas)
    }

    private fun drawSelectionHandles(canvas: Canvas) {
        val textContent: CharSequence = text ?: return
        val selStart = Selection.getSelectionStart(textContent)
        val selEnd = Selection.getSelectionEnd(textContent)

        // 无选中或选择无效时不绘制
        if (selStart == selEnd || selStart < 0 || selEnd < 0) return
        if (selStart >= textContent.length || selEnd > textContent.length) return

        val layout = layout ?: return

        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)

        // 绘制选区起始位置的竖线
        drawHandleAtOffset(canvas, layout, textContent, start)
        // 绘制选区结束位置的竖线
        drawHandleAtOffset(canvas, layout, textContent, end)
    }

    /**
     * 在指定字符偏移量位置绘制竖线。
     * 竖线从行顶延伸到行底，穿插入文字行内。
     */
    private fun drawHandleAtOffset(
        canvas: Canvas,
        layout: android.text.Layout,
        textContent: CharSequence,
        offset: Int
    ) {
        if (offset < 0 || offset > textContent.length) return

        val line = layout.getLineForOffset(offset)
        val lineTop = layout.getLineTop(line).toFloat()
        val lineBottom = layout.getLineBottom(line).toFloat()

        // 获取选中字符的水平位置
        val charX = layout.getPrimaryHorizontal(offset)

        // 竖线绘制在字符间隙中（偏移半个字符宽度）
        val nextCharX = if (offset < textContent.length) {
            layout.getPrimaryHorizontal(offset + 1)
        } else {
            charX + 10f * resources.displayMetrics.density
        }
        val handleX = (charX + nextCharX) / 2f - handleWidthPx / 2f

        val rect = RectF(
            handleX,
            lineTop,
            handleX + handleWidthPx,
            lineBottom
        )

        canvas.drawRoundRect(rect, handleWidthPx / 2f, handleWidthPx / 2f, handlePaint)
    }
}
