package com.example.chat.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin
import androidx.core.graphics.toColorInt

/**
 * MIKU 实时音频波形视图
 * 高性能 Canvas 绘制，支持音量驱动动画
 */
class MikuWaveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val BAR_COUNT = 32
        private const val MIN_BAR_HEIGHT_RATIO = 0.1f
        private const val MAX_BAR_HEIGHT_RATIO = 0.9f
        private const val SMOOTHING_FACTOR = 0.3f
        private const val IDLE_ANIMATION_DURATION = 2000L
    }

    // 状态
    enum class WaveState {
        IDLE,       // 空闲 - 轻微呼吸
        LISTENING,  // 用户说话 - 蓝色波形
        THINKING,   // 思考 - 紫色脉冲
        SPEAKING    // AI说话 - 紫色波形
    }

    // 颜色配置
    private val colorIdle = "#6366F1".toColorInt()      // 靛蓝
    private val colorListening = "#3B82F6".toColorInt() // 蓝色
    private val colorThinking = "#8B5CF6".toColorInt()  // 紫色
    private val colorSpeaking = "#EC4899".toColorInt()  // 粉紫

    // 当前状态
    private var currentState = WaveState.IDLE

    // 音量数据 (0.0 - 1.0)
    private var currentAmplitude = 0f
    private var targetAmplitude = 0f

    // 波形数据
    private val barHeights = FloatArray(BAR_COUNT) { 0.2f }
    private val targetHeights = FloatArray(BAR_COUNT) { 0.2f }

    // 动画
    private var idleAnimator: ValueAnimator? = null
    private var phase = 0f
    private var isAnimating = false

    // 画笔
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = colorIdle
    }

    // 渐变
    private var gradient: LinearGradient? = null
    private var gradientRect = RectF()

    // 降帧控制
    private var lastDrawTime = 0L
    private var frameInterval = 16L // ~60fps

    init {
        startIdleAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGradient(w, h)
    }

    private fun updateGradient(w: Int, h: Int) {
        gradientRect.set(0f, 0f, w.toFloat(), h.toFloat())
        updateGradientForState()
    }

    private fun updateGradientForState() {
        val color = when (currentState) {
            WaveState.IDLE -> colorIdle
            WaveState.LISTENING -> colorListening
            WaveState.THINKING -> colorThinking
            WaveState.SPEAKING -> colorSpeaking
        }

        gradient = LinearGradient(
            0f, 0f, width.toFloat(), 0f,
            intArrayOf(
                adjustAlpha(color, 0.6f),
                color,
                adjustAlpha(color, 0.6f)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        barPaint.shader = gradient
    }

    private fun adjustAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).toInt()
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    /**
     * 设置状态
     */
    fun setState(state: WaveState) {
        if (currentState != state) {
            currentState = state
            updateGradientForState()

            // 状态切换时的动画调整
            when (state) {
                WaveState.IDLE -> startIdleAnimation()
                WaveState.THINKING -> startThinkingAnimation()
                else -> stopSpecialAnimation()
            }
        }
    }

    /**
     * 更新音量（实时驱动波形）
     */
    fun updateAmplitude(amplitude: Float) {
        targetAmplitude = amplitude.coerceIn(0f, 1f)

        // 根据音量生成波形高度
        for (i in 0 until BAR_COUNT) {
            val centerDistance = abs(i - BAR_COUNT / 2) / (BAR_COUNT / 2f)
            val baseHeight = targetAmplitude * (1f - centerDistance * 0.5f)

            // 添加随机变化
            val randomFactor = 0.8f + (Math.random() * 0.4f).toFloat()
            targetHeights[i] = baseHeight * randomFactor
        }
    }

    /**
     * 空闲状态动画
     */
    private fun startIdleAnimation() {
        if (idleAnimator?.isRunning == true) return

        idleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = IDLE_ANIMATION_DURATION
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE

            addUpdateListener { animator ->
                phase = animator.animatedValue as Float
                updateIdleBars()
                invalidate()
            }
            start()
        }
    }

    /**
     * 思考状态动画
     */
    private fun startThinkingAnimation() {
        idleAnimator?.cancel()
        idleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1500L
            repeatCount = ValueAnimator.INFINITE

            addUpdateListener { animator ->
                phase = animator.animatedValue as Float
                updateThinkingBars()
                invalidate()
            }
            start()
        }
    }

    private fun stopSpecialAnimation() {
        idleAnimator?.cancel()
        idleAnimator = null
    }

    private fun updateIdleBars() {
        // 呼吸效果
        val breathe = 0.15f + 0.1f * sin(phase * Math.PI).toFloat()
        for (i in 0 until BAR_COUNT) {
            val centerDistance = abs(i - BAR_COUNT / 2) / (BAR_COUNT / 2f)
            barHeights[i] = breathe * (1f - centerDistance * 0.3f)
        }
    }

    private fun updateThinkingBars() {
        // 波浪扫描效果
        for (i in 0 until BAR_COUNT) {
            val wavePosition = (phase * BAR_COUNT) % BAR_COUNT
            val distance = abs(i - wavePosition)
            val height = if (distance < 3) {
                0.4f * (1f - distance / 3f)
            } else {
                0.1f
            }
            barHeights[i] = height
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // 降帧控制
        val now = System.currentTimeMillis()
        if (now - lastDrawTime < frameInterval && currentState == WaveState.IDLE) {
            return
        }
        lastDrawTime = now

        val width = width.toFloat()
        val height = height.toFloat()
        val barWidth = width / BAR_COUNT * 0.6f
        val barSpacing = width / BAR_COUNT * 0.4f
        val centerY = height / 2

        // 平滑过渡
        for (i in 0 until BAR_COUNT) {
            barHeights[i] = barHeights[i] + (targetHeights[i] - barHeights[i]) * SMOOTHING_FACTOR
        }

        // 绘制波形条
        for (i in 0 until BAR_COUNT) {
            val barHeight = barHeights[i] * height * 0.8f
            val left = i * (barWidth + barSpacing) + barSpacing / 2
            val top = centerY - barHeight / 2
            val right = left + barWidth
            val bottom = centerY + barHeight / 2

            // 圆角矩形
            val radius = barWidth / 2
            gradientRect.set(left, top, right, bottom)
            canvas.drawRoundRect(gradientRect, radius, radius, barPaint)
        }
    }

    /**
     * 设置帧率
     */
    fun setFrameInterval(intervalMs: Long) {
        frameInterval = intervalMs
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isAnimating = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        isAnimating = false
        idleAnimator?.cancel()
    }
}
