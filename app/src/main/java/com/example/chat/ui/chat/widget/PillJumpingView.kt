package com.example.chat.ui.chat.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * 加载动画：5 个彩色胶囊依次循环跳动
 *
 * 设计：时尚薯风格，5 个胶囊水平排列呈"山丘" / 镜像对称布局，
 * 正弦波从左到右依次扫过每个胶囊，使其高度在 baseHeight → maxHeight 之间变化。
 * 视觉效果类似音频均衡器 / 加载跳动指示器，但保留了时尚薯的彩色渐变美学。
 *
 * 实现：
 * - 预渲染 5 个胶囊为位图（LinearGradient 一次性烘焙），每帧只做位图缩放绘制，
 *   避免 60fps 重建 Shader 的开销
 * - ValueAnimator(0f, 1f) + LinearInterpolator，无限循环
 * - attach/detach 自动 start/cancel，节省电量
 */
class PillJumpingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        /** 胶囊数量（镜像对称结构：1↔5 黄绿，2↔4 蓝绿，3 浅蓝） */
        private const val PILL_COUNT = 5

        /** 完整动画周期：1.2s / 轮，节奏舒缓不刺眼 */
        private const val ANIM_DURATION_MS = 1200L

        /**
         * 5 个胶囊的渐变配色（[start, end]）
         * 与 bg_terminal.xml 的静态药丸保持一致：左→中→右 镜像对称
         */
        private val PILL_GRADIENTS = arrayOf(
            intArrayOf(0xFFFFD66B.toInt(), 0xFF8FD674.toInt()),  // 黄绿
            intArrayOf(0xFF9FE0BC.toInt(), 0xFF5BB89A.toInt()),  // 蓝绿
            intArrayOf(0xFFA8D8E8.toInt(), 0xFF5FB8D6.toInt()),  // 浅蓝（中心焦点）
            intArrayOf(0xFF9FE0BC.toInt(), 0xFF5BB89A.toInt()),  // 蓝绿
            intArrayOf(0xFFFFD66B.toInt(), 0xFF8FD674.toInt())   // 黄绿
        )
    }

    /** 预渲染的胶囊位图（按"最大高度"烘焙，每帧按比例缩放） */
    private val pillBitmaps = arrayOfNulls<Bitmap>(PILL_COUNT)

    /** 当前动画进度 0~1，无限循环 */
    private var animationProgress = 0f

    /** 通用位图绘制 Paint（开抗锯齿 + 双线性过滤） */
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ANIM_DURATION_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            animationProgress = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        // View 默认不透明；让胶囊以柔和姿态呈现
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) regenerateBitmaps(w, h)
    }

    /**
     * 预渲染 5 个胶囊为位图。
     *
     * 每帧绘制时只需要 Matrix 缩放，避免每帧重建 LinearGradient（GPU 操作成本高）。
     * 切换 size 时调用（例如父布局约束变化、Activity 重建）。
     */
    private fun regenerateBitmaps(viewW: Int, viewH: Int) {
        // 释放旧位图
        pillBitmaps.forEach { it?.recycle() }

        // 每个胶囊最大高度 = 视图高度的 85%（跳动峰值）
        val maxH = (viewH * 0.85f).toInt().coerceAtLeast(1)
        // 单个胶囊宽度 = 总宽 / (5 + 4*0.6) ≈ 让间距 60% 宽度，节奏舒缓
        val pillW = (viewW / (PILL_COUNT + (PILL_COUNT - 1) * 0.6f)).toInt().coerceAtLeast(1)

        for (i in 0 until PILL_COUNT) {
            val bitmap = Bitmap.createBitmap(pillW, maxH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val (startColor, endColor) = PILL_GRADIENTS[i].let { it[0] to it[1] }
            paint.shader = LinearGradient(
                0f, 0f, 0f, maxH.toFloat(),
                startColor, endColor,
                Shader.TileMode.CLAMP
            )
            // 完全圆角 = 高度一半 → 真正的"胶囊"形态
            val radius = pillW / 2f
            val rect = RectF(0f, 0f, pillW.toFloat(), maxH.toFloat())
            canvas.drawRoundRect(rect, radius, radius, paint)
            pillBitmaps[i] = bitmap
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val firstBitmap = pillBitmaps[0] ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val maxH = firstBitmap.height.toFloat()
        val baseH = maxH * 0.35f   // 基础高度（35% of max）
        val bottom = viewH * 0.95f  // 胶囊底部锚定在视图底部 5% 处

        // 等宽分配 + 中心对齐：每胶囊占据 1/5 宽度，居中放置
        val slotW = viewW / PILL_COUNT

        for (i in 0 until PILL_COUNT) {
            val bitmap = pillBitmaps[i] ?: continue

            // 正弦波动画：每个胶囊相对起点有 phaseOffset = i * (2π / 5)
            // 让"波"从左到右依次扫过每个胶囊
            val phaseOffset = i.toFloat() / PILL_COUNT
            val phase = ((animationProgress - phaseOffset) + 1f) % 1f
            // 0~0.4 区间为"上升+下落"，0.4~1.0 区间保持基础高度
            val jumpProgress = if (phase < 0.4f) (phase / 0.4f) else 0f
            // sin(π * x) 在 x=0.5 时取峰值 1，平滑过渡
            val jumpFactor = kotlin.math.sin(jumpProgress * Math.PI).toFloat().coerceAtLeast(0f)
            val currentH = baseH + jumpFactor * (maxH - baseH)

            val scale = currentH / maxH
            val dstW = bitmap.width * scale
            val dstH = currentH

            val cx = slotW * i + slotW / 2f
            val left = cx - dstW / 2f
            val top = bottom - dstH

            val srcRect = Rect(0, 0, bitmap.width, bitmap.height)
            val dstRect = RectF(left, top, left + dstW, top + dstH)
            canvas.drawBitmap(bitmap, srcRect, dstRect, bitmapPaint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isRunning) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        // 释放位图，避免 ViewHolder 复用 / Activity 重建时的内存泄漏
        pillBitmaps.forEach { it?.recycle() }
        pillBitmaps.fill(null)
        super.onDetachedFromWindow()
    }

    /**
     * 显式启动动画（ViewHolder 在 [View.VISIBLE] 状态下调用，
     * 确保 View.GONE 时不消耗 CPU 跑 60fps 重绘）
     */
    fun startAnimating() {
        if (!animator.isRunning) animator.start()
    }

    /**
     * 显式停止动画（ViewHolder 在 [View.GONE] 前调用，
     * 避免 View.GONE 状态下仍持续 60fps 重绘）
     */
    fun stopAnimating() {
        animator.cancel()
    }
}