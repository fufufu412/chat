package com.example.chat.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.chat.R

/**
 * 灵动岛样式的生成进度胶囊组件
 * 显示在顶部，带有动画效果
 */
class GeneratingCapsule @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val container: LinearLayout
    private val iconView: ImageView
    private val textView: TextView
    private val progressView: View

    private var pulseAnimator: ValueAnimator? = null
    private var isShowing = false

    init {
        // 创建容器 - 放大尺寸
        container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_generating_capsule)
            setPadding(24, 16, 24, 16)
        }

        // 创建图标 - 放大
        iconView = ImageView(context).apply {
            setImageResource(R.drawable.ic_sparkle)
            setColorFilter(ContextCompat.getColor(context, R.color.primary))
            layoutParams = LinearLayout.LayoutParams(32, 32).apply {
                marginEnd = 12
            }
        }

        // 创建文字 - 放大字体
        textView = TextView(context).apply {
            text = "正在生成..."
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 16
            }
        }

        // 创建进度指示器（三个点动画）- 放大
        progressView = createProgressIndicator(context)

        container.addView(iconView)
        container.addView(textView)
        container.addView(progressView)

        addView(container, LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL
        ))

        // 初始隐藏
        visibility = View.GONE
        alpha = 0f
    }

    /**
     * 创建进度指示器（三个点动画）- 放大尺寸
     */
    private fun createProgressIndicator(context: Context): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )

            for (i in 0 until 3) {
                addView(View(context).apply {
                    setBackgroundResource(R.drawable.bg_progress_dot)
                    layoutParams = LinearLayout.LayoutParams(10, 10).apply {
                        marginStart = if (i > 0) 6 else 0
                    }
                    tag = "dot_$i"
                })
            }
        }
    }

    /**
     * 显示胶囊
     */
    fun show(message: String = "正在生成...") {
        if (isShowing) return
        isShowing = true

        textView.text = message
        visibility = View.VISIBLE

        // 入场动画
        animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(300)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        // 开始脉冲动画
        startPulseAnimation()
        startDotAnimation()
    }

    /**
     * 隐藏胶囊
     */
    fun hide(onComplete: (() -> Unit)? = null) {
        if (!isShowing) {
            onComplete?.invoke()
            return
        }
        isShowing = false

        // 停止动画
        stopAnimations()

        // 退出动画
        animate()
            .alpha(0f)
            .translationY(-50f)
            .setDuration(250)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    visibility = View.GONE
                    onComplete?.invoke()
                }
            })
            .start()
    }

    /**
     * 更新消息
     */
    fun updateMessage(message: String) {
        textView.text = message
    }

    /**
     * 显示成功状态
     */
    fun showSuccess(message: String = "生成完成") {
        stopAnimations()
        textView.text = message
        iconView.setImageResource(R.drawable.ic_check)
        iconView.setColorFilter(ContextCompat.getColor(context, R.color.success))

        // 2秒后自动隐藏
        postDelayed({ hide() }, 2000)
    }

    /**
     * 显示失败状态
     */
    fun showError(message: String = "生成失败") {
        stopAnimations()
        textView.text = message
        iconView.setImageResource(R.drawable.ic_close)
        iconView.setColorFilter(ContextCompat.getColor(context, R.color.error))

        // 3秒后自动隐藏
        postDelayed({ hide() }, 3000)
    }

    /**
     * 开始脉冲动画
     */
    private fun startPulseAnimation() {
        pulseAnimator = ValueAnimator.ofFloat(1f, 1.03f, 1f).apply {
            duration = 1200
            repeatMode = ValueAnimator.RESTART
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { animator ->
                val scale = animator.animatedValue as Float
                container.scaleX = scale
                container.scaleY = scale
            }
        }
        pulseAnimator?.start()
    }

    /**
     * 开始点动画
     */
    private fun startDotAnimation() {
        val dotsContainer = progressView as LinearLayout
        for (i in 0 until 3) {
            val dot = dotsContainer.getChildAt(i)
            dot.animate()
                .alpha(0.3f)
                .setStartDelay(i * 200L)
                .setDuration(300)
                .withEndAction {
                    dot.animate()
                        .alpha(1f)
                        .setDuration(300)
                        .start()
                }
                .start()
        }

        // 循环动画
        postDelayed({ if (isShowing) startDotAnimation() }, 600)
    }

    /**
     * 停止所有动画
     */
    private fun stopAnimations() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        container.animate().cancel()
        container.scaleX = 1f
        container.scaleY = 1f

        val dotsContainer = progressView as LinearLayout
        for (i in 0 until 3) {
            dotsContainer.getChildAt(i).animate().cancel()
            dotsContainer.getChildAt(i).alpha = 1f
        }

        removeCallbacks(null)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAnimations()
    }
}