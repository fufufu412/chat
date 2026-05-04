package com.example.chat.ui.widget

import android.animation.*
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.graphics.toColorInt
import kotlin.math.min
import kotlin.math.sin

/**
 * MIKU 悬浮球组件
 * Siri 风格渐变呼吸灯动画 - 光晕与球体完美融合
 */
class MikuOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val BREATH_DURATION = 3000L
        private const val PULSE_DURATION = 800L
        private const val STATE_CHANGE_DURATION = 500L
    }

    // 状态颜色 - Siri 风格渐变
    enum class OrbState {
        IDLE,       // 空闲 - 柔和靛蓝
        LISTENING,  // 聆听 - 活力蓝绿
        THINKING,   // 思考 - 神秘紫
        SPEAKING,   // 说话 - 温暖粉橙
        ERROR       // 错误 - 红色
    }

    // Siri 风格渐变颜色 - 每个状态有主色和辅助色
    private val stateColors = mapOf(
        OrbState.IDLE to StateColor(
            primary = "#6366F1".toColorInt(),      // 靛蓝
            secondary = "#8B5CF6".toColorInt(),    // 紫色
            accent = "#A855F7".toColorInt(),       // 亮紫
            glow = "#818CF8".toColorInt()          // 光晕色
        ),
        OrbState.LISTENING to StateColor(
            primary = "#06B6D4".toColorInt(),      // 青色
            secondary = "#0EA5E9".toColorInt(),    // 天蓝
            accent = "#3B82F6".toColorInt(),       // 蓝色
            glow = "#22D3EE".toColorInt()          // 光晕色
        ),
        OrbState.THINKING to StateColor(
            primary = "#8B5CF6".toColorInt(),      // 紫色
            secondary = "#A855F7".toColorInt(),    // 亮紫
            accent = "#D946EF".toColorInt(),       // 洋红
            glow = "#A78BFA".toColorInt()          // 光晕色
        ),
        OrbState.SPEAKING to StateColor(
            primary = "#F43F5E".toColorInt(),      // 玫红
            secondary = "#EC4899".toColorInt(),    // 粉色
            accent = "#FB7185".toColorInt(),       // 浅粉
            glow = "#FB7185".toColorInt()          // 光晕色
        ),
        OrbState.ERROR to StateColor(
            primary = "#EF4444".toColorInt(),      // 红色
            secondary = "#F97316".toColorInt(),    // 橙色
            accent = "#FBBF24".toColorInt(),       // 黄色
            glow = "#F87171".toColorInt()          // 光晕色
        )
    )

    data class StateColor(
        val primary: Int,
        val secondary: Int,
        val accent: Int,
        val glow: Int
    )

    // 当前状态
    private var currentState = OrbState.IDLE

    // 动画值
    private var breathPhase = 0f
    private var pulseScale = 1f
    private var rotationAngle = 0f

    // 当前颜色（用于平滑过渡）
    private var currentColors = stateColors[OrbState.IDLE]!!
    private var targetColors = stateColors[OrbState.IDLE]!!
    private var colorProgress = 1f

    // 画笔
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    // 动画器
    private var breathAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null
    private var rotationAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null

    // 渐变矩阵
    private val gradientMatrix = Matrix()

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        startBreathAnimation()
        startRotationAnimation()
    }

    /**
     * 设置状态
     */
    fun setState(state: OrbState, animate: Boolean = true) {
        if (currentState == state) return

        currentState = state
        targetColors = stateColors[state]!!

        if (animate) {
            animateColorTransition()
        } else {
            currentColors = targetColors
            invalidate()
        }

        // 状态特定动画
        when (state) {
            OrbState.LISTENING, OrbState.THINKING, OrbState.SPEAKING -> startPulseAnimation()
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
            interpolator = AccelerateDecelerateInterpolator()

            addUpdateListener { animator ->
                breathPhase = animator.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /**
     * 旋转动画
     */
    private fun startRotationAnimation() {
        rotationAnimator?.cancel()
        rotationAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 10000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()

            addUpdateListener { animator ->
                rotationAngle = animator.animatedValue as Float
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
        pulseAnimator = ValueAnimator.ofFloat(1f, 1.06f, 1f).apply {
            duration = PULSE_DURATION
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()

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
     * 颜色过渡动画
     */
    private fun animateColorTransition() {
        colorAnimator?.cancel()
        val fromColors = currentColors
        val toColors = targetColors

        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = STATE_CHANGE_DURATION
            interpolator = AccelerateDecelerateInterpolator()

            addUpdateListener { animator ->
                colorProgress = animator.animatedValue as Float
                currentColors = StateColor(
                    primary = blendColors(fromColors.primary, toColors.primary, colorProgress),
                    secondary = blendColors(fromColors.secondary, toColors.secondary, colorProgress),
                    accent = blendColors(fromColors.accent, toColors.accent, colorProgress),
                    glow = blendColors(fromColors.glow, toColors.glow, colorProgress)
                )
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val centerX = width / 2f
        val centerY = height / 2f
        val baseRadius = (min(width, height) / 2f) * 0.38f

        // 呼吸效果
        val breathScale = 1f + 0.03f * sin(breathPhase * Math.PI).toFloat()
        val finalScale = breathScale * pulseScale
        val orbRadius = baseRadius * finalScale

        // 绘制多层光晕 - 从外到内，颜色渐变融合
        drawGradientGlow(canvas, centerX, centerY, orbRadius)

        // 绘制主球体
        drawOrb(canvas, centerX, centerY, orbRadius)

        // 绘制高光
        drawHighlights(canvas, centerX, centerY, orbRadius)
    }

    /**
     * 绘制渐变光晕 - 多层融合
     */
    private fun drawGradientGlow(canvas: Canvas, centerX: Float, centerY: Float, orbRadius: Float) {
        // 最外层光晕 - 非常淡
        val glowRadius1 = orbRadius * 2.2f
        val glowAlpha1 = (40 + 25 * breathPhase).toInt()
        drawRadialGlow(canvas, centerX, centerY, glowRadius1, currentColors.glow, glowAlpha1)

        // 中层光晕
        val glowRadius2 = orbRadius * 1.7f
        val glowAlpha2 = (60 + 30 * breathPhase).toInt()
        drawRadialGlow(canvas, centerX, centerY, glowRadius2, currentColors.secondary, glowAlpha2)

        // 内层光晕 - 更亮
        val glowRadius3 = orbRadius * 1.35f
        val glowAlpha3 = (80 + 40 * breathPhase).toInt()
        drawRadialGlow(canvas, centerX, centerY, glowRadius3, currentColors.primary, glowAlpha3)
    }

    /**
     * 绘制径向渐变光晕
     */
    private fun drawRadialGlow(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, alpha: Int) {
        val colors = intArrayOf(
            Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)),
            Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
        )

        val gradient = RadialGradient(cx, cy, radius, colors, null, Shader.TileMode.CLAMP)
        glowPaint.shader = gradient
        canvas.drawCircle(cx, cy, radius, glowPaint)
    }

    /**
     * 绘制主球体 - 旋转渐变
     */
    private fun drawOrb(canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        // 创建旋转的扫描渐变
        val colors = intArrayOf(
            currentColors.primary,
            currentColors.secondary,
            currentColors.accent,
            currentColors.secondary,
            currentColors.primary
        )

        val gradient = SweepGradient(centerX, centerY, colors, null)
        gradientMatrix.setRotate(rotationAngle, centerX, centerY)
        gradient.setLocalMatrix(gradientMatrix)
        orbPaint.shader = gradient

        canvas.drawCircle(centerX, centerY, radius, orbPaint)
    }

    /**
     * 绘制高光
     */
    private fun drawHighlights(canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        // 主高光 - 左上
        val highlightAlpha = (100 + 50 * breathPhase).toInt()
        highlightPaint.alpha = highlightAlpha

        val highlightRadius = radius * 0.25f
        val highlightX = centerX - radius * 0.3f
        val highlightY = centerY - radius * 0.3f

        // 高光渐变
        val highlightGradient = RadialGradient(
            highlightX, highlightY, highlightRadius,
            intArrayOf(Color.WHITE, Color.argb(0, 255, 255, 255)),
            null,
            Shader.TileMode.CLAMP
        )
        highlightPaint.shader = highlightGradient
        canvas.drawCircle(highlightX, highlightY, highlightRadius, highlightPaint)

        // 小高光点
        highlightPaint.shader = null
        highlightPaint.alpha = (60 + 30 * breathPhase).toInt()
        canvas.drawCircle(
            centerX - radius * 0.15f,
            centerY - radius * 0.5f,
            radius * 0.08f,
            highlightPaint
        )
    }

    /**
     * 唤醒动画
     */
    fun animateWakeUp() {
        animate().scaleX(1.2f).scaleY(1.2f)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f))
            .setDuration(300)
            .withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(200).start()
            }
            .start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        breathAnimator?.cancel()
        pulseAnimator?.cancel()
        rotationAnimator?.cancel()
        colorAnimator?.cancel()
    }
}
