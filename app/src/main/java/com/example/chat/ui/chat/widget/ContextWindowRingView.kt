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
 * 采用莫兰迪色系，与整体 UI 风格统一：
 * - 0%-50%：莫兰迪雾绿（安全）
 * - 50%-80%：莫兰迪暖杏（警告）
 * - 80%-100%：莫兰迪柔红（危险）
 *
 * 设计特点：
 * - 使用项目统一的莫兰迪色系
 * - 添加柔和的描边效果
 * - 环形内部显示百分比数字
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

    private val ringWidth = 3f * resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringWidth
        color = 0xFFF5F4F2.toInt() // 莫兰迪浅灰背景环（与 miku_info_chip_bg 一致）
    }
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringWidth
        strokeCap = Paint.Cap.ROUND
        color = 0xFF8B9A82.toInt() // 默认莫兰迪雾绿（primary）
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 8f * resources.displayMetrics.density
        color = 0xFF8A8A8A.toInt() // miku_text_secondary
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true // 微微加粗，更精致
    }

    private val rectF = RectF()

    /**
     * 颜色档位：使用项目统一的莫兰迪色系
     * - 安全（<50%）：雾绿 primary
     * - 警告（50%-80%）：暖杏 accent
     * - 危险（>=80%）：柔红 error
     */
    private fun updateColors() {
        fgPaint.color = when {
            percent >= 0.8f -> 0xFFC79B9B.toInt() // 莫兰迪柔红（miku_error）
            percent >= 0.5f -> 0xFFC4A484.toInt() // 莫兰迪暖杏（miku_accent）
            else -> 0xFF8B9A82.toInt()             // 莫兰迪雾绿（primary）
        }
        textPaint.color = when {
            percent >= 0.8f -> 0xFFC79B9B.toInt() // 危险时文字同色
            percent >= 0.5f -> 0xFFC4A484.toInt() // 警告时文字同色
            else -> 0xFF6B7A62.toInt()             // 安全时用深绿文字（primary_dark）
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - ringWidth / 2f - 1.5f * resources.displayMetrics.density

        rectF.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // 背景环（莫兰迪浅灰）
        canvas.drawArc(rectF, 0f, 360f, false, bgPaint)

        // 前景环（占比弧）
        if (percent > 0f) {
            val sweepAngle = 360f * percent
            canvas.drawArc(rectF, -90f, sweepAngle, false, fgPaint)
        }

        // 中心百分比数字
        // 占比 < 1% 时保留一位小数，避免大上下文窗口下一直显示 0
        if (percent > 0f) {
            val p = percent * 100f
            val text = if (p < 1f) String.format("%.1f", p) else "${p.toInt()}"
            val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(text, cx, textY, textPaint)
        }
    }
}