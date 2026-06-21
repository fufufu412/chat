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
 * 在文字行内绘制莫兰迪绿色竖线 + 底部圆点，全部由 onDraw 统一绘制，
 * 避免 Android 默认 HandleView 与自定义竖线之间的亚像素偏移割裂。
 *
 * 默认的 textSelectHandle 设为透明（隐藏），拖拽仍由系统 HandleView 提供触摸区域。
 */
class SelectableTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 竖线像素宽度 */
    private val barWidthPx: Float = 1.5f * resources.displayMetrics.density

    /** 底部圆点像素半径 */
    private val dotRadiusPx: Float = 3f * resources.displayMetrics.density

    /** 圆点中心相对 lineBottom 的偏移 */
    private val dotOffsetBelowLinePx: Float = dotRadiusPx + 1f * resources.displayMetrics.density

    init {
        paint.color = ContextCompat.getColor(context, R.color.text_select_handle)
        paint.style = Paint.Style.FILL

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
     * 在字符间隙位置绘制竖线 + 底部圆点，一体化渲染。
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

        // 竖线：从行顶延伸到圆点中心
        val dotCenterY = lineBottom + dotOffsetBelowLinePx
        val barLeft = centerX - barWidthPx / 2f
        val barRight = centerX + barWidthPx / 2f

        canvas.drawRoundRect(
            RectF(barLeft, lineTop, barRight, dotCenterY),
            barWidthPx / 2f,
            barWidthPx / 2f,
            paint
        )

        // 底部圆点
        canvas.drawCircle(centerX, dotCenterY, dotRadiusPx, paint)
    }
}
