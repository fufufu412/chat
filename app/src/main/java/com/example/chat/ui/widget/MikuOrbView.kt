package com.example.chat.ui.widget

import android.animation.*
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.core.graphics.toColorInt
import kotlin.math.min
import kotlin.math.sin

/**
 * MIKU 悬浮球组件
 * 带呼吸动画、状态切换动画的圆形悬浮球
 */
class MikuOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val BREATH_DURATION = 3000L
        private const val PULSE_DURATION = 800L
        private const val STATE_CHANGE_DURATION = 300L
    }

    // 状态颜色
    enum class OrbState {
        IDLE,       // 空闲 - 靛蓝
        LISTENING,  // 聆听 - 蓝色
        THINKING,   // 思考 - 紫色
        SPEAKING,   // 说话 - 粉紫
        ERROR       // 错误 - 红色
    }

    // 颜色定义 (使用 Int 数组)
    private val colors = mapOf(
        OrbState.IDLE to intArrayOf("#6366F1".toColorInt(), "#8B5CF6".toColorInt(), "#A855F7".toColorInt()),
        OrbState.LISTENING to intArrayOf("#3B82F6".toColorInt(), "#60A5FA".toColorInt(), "#93C5FD".toColorInt()),
        OrbState.THINKING to intArrayOf("#8B5CF6".toColorInt(), "#A78BFA".toColorInt(), "#C4B5FD".toColorInt()),
        OrbState.SPEAKING to intArrayOf("#EC4899".toColorInt(), "#F472B6".toColorInt(), "#F9A8D4".toColorInt()),
        OrbState.ERROR to intArrayOf("#EF4444".toColorInt(), "#F87171".toColorInt(), "#FCA5A5".toColorInt())
    )

    // 当前状态
    private var currentState = OrbState.IDLE

    // 动画值
    private var breathPhase = 0f
    private var pulseScale = 1f
    private var glowAlpha = 0.3f

    // 画笔
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(20f, BlurMaskFilter.Blur.NORMAL)
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        alpha = 80
    }

    // 动画器
    private var breathAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null
    private var stateChangeAnimator: ValueAnimator? = null

    // 当前颜色（用于平滑过渡）
    private var currentColors = colors[OrbState.IDLE]!!.copyOf()
    private var targetColors = colors[OrbState.IDLE]!!.copyOf()

    init {
        startBreathAnimation()
    }

    /**
     * 设置状态
     */
    fun setState(state: OrbState, animate: Boolean = true) {
        if (currentState == state) return

        val previousState = currentState
        currentState = state
        targetColors = colors[state]!!.copyOf()

        if (animate) {
            animateStateChange(previousState, state)
        } else {
            currentColors = targetColors.copyOf()
            updatePaints()
            invalidate()
        }

        // 状态特定动画
        when (state) {
            OrbState.LISTENING -> startPulseAnimation()
            OrbState.THINKING -> startPulseAnimation()
            OrbState.SPEAKING -> startPulseAnimation()
            else -> stopPulseAnimation()
        }
    }

    /**
     * 呼吸动画
     */
    private fun startBreathAnimation() {
        breathAnimator?.cancel()
        breathAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = BREATH_DURATION
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()

            addUpdateListener { animator ->
                breathPhase = animator.animatedValue as Float
                glowAlpha = 0.2f + 0.15f * breathPhase
                invalidate()
            }
            start()
        }
    }

    /**
     * 脉冲动画
     */
    private fun startPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(1f, 1.1f, 1f).apply {
            duration = PULSE_DURATION
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()

            addUpdateListener { animator ->
                pulseScale = animator.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulseAnimation() {
        pulseAnimator?.cancel()
        pulseScale = 1f
        invalidate()
    }

    /**
     * 状态切换动画
     */
    private fun animateStateChange(from: OrbState, to: OrbState) {
        stateChangeAnimator?.cancel()

        val fromColors = colors[from]!!
        val toColors = colors[to]!!

        stateChangeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = STATE_CHANGE_DURATION
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()

            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                for (i in 0 until 3) {
                    currentColors[i] = blendColors(fromColors[i], toColors[i], progress)
                }
                updatePaints()
                invalidate()
            }
            start()
        }
    }

    private fun blendColors(from: Int, to: Int, progress: Float): Int {
        val r = (Color.red(from) * (1 - progress) + Color.red(to) * progress).toInt()
        val g = (Color.green(from) * (1 - progress) + Color.green(to) * progress).toInt()
        val b = (Color.blue(from) * (1 - progress) + Color.blue(to) * progress).toInt()
        return Color.rgb(r, g, b)
    }

    private fun updatePaints() {
        val gradient = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            currentColors,
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        orbPaint.shader = gradient
        glowPaint.shader = gradient
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val centerX = width / 2f
        val centerY = height / 2f
        val baseRadius = (min(width, height) / 2f) * 0.8f

        // 应用呼吸和脉冲效果
        val breathScale = 1f + 0.03f * sin(breathPhase * Math.PI).toFloat()
        val finalScale = breathScale * pulseScale
        val radius = baseRadius * finalScale

        // 绘制外层光晕
        glowPaint.alpha = (glowAlpha * 255).toInt()
        canvas.drawCircle(centerX, centerY, radius * 1.3f, glowPaint)

        // 绘制主球体
        canvas.drawCircle(centerX, centerY, radius, orbPaint)

        // 绘制内核高光
        corePaint.alpha = (80 + 40 * breathPhase).toInt()
        canvas.drawCircle(centerX - radius * 0.2f, centerY - radius * 0.2f, radius * 0.3f, corePaint)
    }

    /**
     * 弹性缩放动画（用于唤醒）
     */
    fun animateWakeUp() {
        animate().scaleX(1.2f).scaleY(1.2f)
            .setInterpolator(OvershootInterpolator(2f))
            .setDuration(300)
            .withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(200).start()
            }
            .start()
    }

    /**
     * 收起动画
     */
    fun animateCollapse() {
        animate().scaleX(0.9f).scaleY(0.9f)
            .setDuration(200)
            .withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(150).start()
            }
            .start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        breathAnimator?.cancel()
        pulseAnimator?.cancel()
        stateChangeAnimator?.cancel()
    }
}
