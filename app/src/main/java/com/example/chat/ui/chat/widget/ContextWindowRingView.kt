package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.chat.R

/**
 * 环形上下文窗口占比指示器
 *
 * 在输入区域上方信息条中显示当前 token 用量占上下文窗口的比例。
 * 环形内部显示百分比数字，颜色根据占比动态变化：
 * - 0%-50%：灰绿（安全）
 * - 50%-80%：暖橙（警告）
 * - 80%-100%：柔红（危险）
 */
class ContextWindowRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 占比 0f~1f */
    var percent: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            updateColors()
            invalidate()
        }

    private val ringWidth = 2.5f * resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringWidth
        color = 0xFFE8E6E3.toInt() // 浅灰背景环
    }
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringWidth
        strokeCap = Paint.Cap.ROUND
        color = 0xFF8B9A82.toInt() // 默认灰绿
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 7f * resources.displayMetrics.density
        color = 0xFF8A8A8A.toInt() // miku_text_secondary
        textAlign = Paint.Align.CENTER
    }

    private val rectF = RectF()

    private fun updateColors() {
        fgPaint.color = when {
            percent >= 0.8f -> 0xFFD4656A.toInt() // 柔红
            percent >= 0.5f -> 0xFFD4A574.toInt() // 暖橙
            else -> 0xFF8B9A82.toInt()             // 灰绿
        }
        textPaint.color = when {
            percent >= 0.8f -> 0xFFD4656A.toInt()
            percent >= 0.5f -> 0xFFD4A574.toInt()
            else -> 0xFF8A8A8A.toInt()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - ringWidth / 2f - 1f * resources.displayMetrics.density

        rectF.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // 背景环
        canvas.drawArc(rectF, 0f, 360f, false, bgPaint)

        // 前景环（占比弧）
        if (percent > 0f) {
            val sweepAngle = 360f * percent
            canvas.drawArc(rectF, -90f, sweepAngle, false, fgPaint)
        }

        // 中心百分比数字（仅在有用量时显示）
        // 占比 < 1% 时保留一位小数（如 0.3），避免大上下文窗口下一直显示 0
        if (percent > 0f) {
            val p = percent * 100f
            val text = if (p < 1f) String.format("%.1f", p) else "${p.toInt()}"
            val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(text, cx, textY, textPaint)
        }
    }
}
