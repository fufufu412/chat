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
 * 加载动画：5 个胶囊呈音乐均衡器（EQ）形态规律跳动
 *
 * 设计：模拟音频播放器 / 频谱可视化
 * - 5 个胶囊宽度固定，只在**高度**上跳动（srcRect 裁切顶部，避免宽度缩放）
 * - 每条胶囊有不同的"静止高度"形成 EQ 频谱剖面，中心最高
 * - 所有胶囊**同步**跟随节拍脉冲，呈现整齐规律的鼓点节奏
 * - 节拍曲线：急升（0~15%）+ 缓降（15~100%，二次缓出），贴合打击乐的 attack-decay 特征
 * - 渐变方向：上深下浅，使短态胶囊显示明亮的"主色"（裁切顶部后保留亮色）
 *
 * 性能：
 * - 预渲染位图缓存，避免每帧重建 LinearGradient
 * - attach/detach 自动启停；startAnimating/stopAnimating 提供显式控制
 * - detach 时回收位图防泄漏
 */
class PillJumpingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        /** 胶囊数量 */
        private const val PILL_COUNT = 5

        /** 节拍周期：600ms ≈ 100 BPM，舒缓但有节奏 */
        private const val ANIM_DURATION_MS = 600L

        /**
         * 静止时的高度比例（EQ 频谱剖面：中间高，两边低）
         * 形成可视化的"频谱身份"，让用户一眼识别这是音乐节奏
         */
        private val BASE_RATIOS = floatArrayOf(0.25f, 0.40f, 0.55f, 0.40f, 0.25f)

        /**
         * 峰值高度比例（节拍冲击时所有胶囊几乎触顶）
         * 与静止态配合形成 ~55% 的跳跃幅度，节奏感强烈
         */
        private val PEAK_RATIOS = floatArrayOf(0.85f, 1.00f, 1.00f, 0.95f, 0.85f)

        /**
         * 5 个胶囊的渐变配色（**上深下浅**，裁切顶部后短态显示明亮底色）
         * 黄绿 / 蓝绿 / 暖黄（中心焦点） / 蓝绿 / 黄绿，镜像对称
         */
        private val PILL_GRADIENTS = arrayOf(
            intArrayOf(0xFFB8C870.toInt(), 0xFFDCFFB8.toInt()),  // yellow-green
            intArrayOf(0xFF5BB89A.toInt(), 0xFFB0E0CC.toInt()),  // blue-green
            intArrayOf(0xFFE0B050.toInt(), 0xFFFFE0A0.toInt()),  // warm yellow (center focus)
            intArrayOf(0xFF5BB89A.toInt(), 0xFFB0E0CC.toInt()),  // blue-green
            intArrayOf(0xFFB8C870.toInt(), 0xFFDCFFB8.toInt())   // yellow-green
        )
    }

    /** 预渲染位图（统一尺寸：maxH × pillW，所有胶囊共享同一 maxH） */
    private val pillBitmaps = arrayOfNulls<Bitmap>(PILL_COUNT)

    /** 当前动画进度 0~1，无限循环 */
    private var animationProgress = 0f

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
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) regenerateBitmaps(w, h)
    }

    /**
     * 预渲染 5 个胶囊位图。
     *
     * 所有位图统一尺寸（maxH × pillW），运行时通过 srcRect 裁切顶部实现高度变化，
     * 避免每帧重建 Shader 与位图缩放开销。
     */
    private fun regenerateBitmaps(viewW: Int, viewH: Int) {
        pillBitmaps.forEach { it?.recycle() }

        // 最大高度 = 视图高度（让峰值胶囊能触顶，留 5% 底边距）
        val maxH = viewH.coerceAtLeast(1)
        // 胶囊宽度 = viewW / 9（5 个胶囊 + 4 个等宽间隙，节奏更紧凑）
        val pillW = (viewW / 9f).toInt().coerceAtLeast(1)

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
            // 胶囊形态：圆角 = 宽度一半（完全圆头）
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
        val pillW = firstBitmap.width.toFloat()
        val bottom = viewH * 0.95f  // 胶囊底端锚定在 view 底部 95% 处
        val slotW = viewW / PILL_COUNT

        /**
         * 节拍脉冲曲线（attack-decay，类似鼓点）：
         *   0~0.15：线性急升（attack）
         *   0.15~1.0：二次缓出衰减（decay）
         */
        val phase = animationProgress
        val pulse = if (phase < 0.15f) {
            phase / 0.15f
        } else {
            val t = (phase - 0.15f) / 0.85f
            (1f - t) * (1f - t)
        }

        for (i in 0 until PILL_COUNT) {
            val bitmap = pillBitmaps[i] ?: continue
            val baseH = maxH * BASE_RATIOS[i]
            val peakH = maxH * PEAK_RATIOS[i]
            val currentH = baseH + pulse * (peakH - baseH)

            // **关键**：仅裁切顶部 srcRect，dstRect 宽度固定 = pillW
            // → 胶囊视觉上只变高、不变宽
            val cropTop = (maxH - currentH).toInt().coerceAtLeast(0)
            val srcRect = Rect(0, cropTop, bitmap.width, bitmap.height)

            // 每条胶囊居中于自己的 slot
            val cx = slotW * i + slotW / 2f
            val left = cx - pillW / 2f
            val top = bottom - currentH
            val dstRect = RectF(left, top, left + pillW, bottom)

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

    /** 显式启动动画（ViewHolder 在 [View.VISIBLE] 状态下调用） */
    fun startAnimating() {
        if (!animator.isRunning) animator.start()
    }

    /** 显式停止动画（ViewHolder 在 [View.GONE] 前调用，避免后台 60fps 重绘） */
    fun stopAnimating() {
        animator.cancel()
    }
}