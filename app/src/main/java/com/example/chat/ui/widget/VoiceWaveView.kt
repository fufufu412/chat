package com.example.chat.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.example.chat.R
import kotlin.math.sin
import kotlin.random.Random

/**
 * 声波动画视图
 * 用于在语音对话时显示动态声波效果
 */
class VoiceWaveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val WAVE_COUNT = 5
        private const val ANIMATION_DURATION = 1500L
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.primary)
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
    }

    private var phase = 0f
    private var amplitude = 0.5f
    private var isAnimating = false

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ANIMATION_DURATION
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { animation ->
            phase = animation.animatedValue as Float
            invalidate()
        }
    }

    // 每条波浪的随机偏移
    private val waveOffsets = FloatArray(WAVE_COUNT) { Random.nextFloat() * 2 * Math.PI.toFloat() }

    // 每条波浪的振幅系数
    private val waveAmplitudes = FloatArray(WAVE_COUNT) { 0.3f + Random.nextFloat() * 0.7f }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimation()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val width = width.toFloat()
        val height = height.toFloat()
        val centerY = height / 2

        // 绘制多条波浪
        for (i in 0 until WAVE_COUNT) {
            val waveAmplitude = amplitude * waveAmplitudes[i] * (height / 2 - 4)
            val offset = waveOffsets[i]

            paint.alpha = (100 + 80 * (1 - i.toFloat() / WAVE_COUNT)).toInt()

            val path = android.graphics.Path()
            path.moveTo(0f, centerY)

            for (x in 0..width.toInt() step 2) {
                val normalizedX = x / width
                val y = centerY + waveAmplitude * sin(
                    (normalizedX * 4 * Math.PI + phase * 4 * Math.PI + offset).toFloat()
                )
                path.lineTo(x.toFloat(), y.toFloat())
            }

            canvas.drawPath(path, paint)
        }
    }

    /**
     * 开始动画
     */
    fun startAnimation() {
        if (!isAnimating) {
            isAnimating = true
            animator.start()
        }
    }

    /**
     * 停止动画
     */
    fun stopAnimation() {
        isAnimating = false
        animator.cancel()
    }

    /**
     * 设置振幅 (0.0 - 1.0)
     */
    fun setAmplitude(value: Float) {
        amplitude = value.coerceIn(0f, 1f)
        invalidate()
    }

    /**
     * 设置颜色
     */
    fun setWaveColor(color: Int) {
        paint.color = color
        invalidate()
    }
}