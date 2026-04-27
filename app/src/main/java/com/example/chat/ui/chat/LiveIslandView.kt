package com.example.chat.ui.chat

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AnticipateOvershootInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.chat.R

/**
 * 灵动岛视图 - iOS 风格磨砂玻璃设计
 * 系统级动态状态组件
 */
class LiveIslandView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // 状态
    sealed class State {
        data class Loading(val toolName: String) : State()
        data class Success(val toolName: String) : State()
        data class Error(val toolName: String) : State()
        object Hidden : State()
    }

    // 视图引用
    private val container: View
    private val iconContainer: View
    private val rippleBackground: View
    private val iconView: ImageView
    private val titleView: TextView
    private val subtitleView: TextView
    private val statusDot: View
    private val progressIndicator: ProgressBar

    // 动画
    private var currentAnimator: Animator? = null
    private var breathingAnimator: Animator? = null
    private var rippleAnimator: Animator? = null
    private var hideRunnable: Runnable? = null
    private var currentState: State = State.Hidden

    // 尺寸
    private var collapsedWidth = 0
    private var expandedWidth = 0

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.view_live_island, this, true)
        container = view.findViewById(R.id.islandContainer)
        iconContainer = view.findViewById(R.id.iconContainer)
        rippleBackground = view.findViewById(R.id.rippleBackground)
        iconView = view.findViewById(R.id.islandIcon)
        titleView = view.findViewById(R.id.islandTitle)
        subtitleView = view.findViewById(R.id.islandSubtitle)
        statusDot = view.findViewById(R.id.statusDot)
        progressIndicator = view.findViewById(R.id.islandProgress)

        // 尺寸 - 更大更清晰
        collapsedWidth = 180.dpToPx()
        expandedWidth = 220.dpToPx()

        // 初始隐藏
        alpha = 0f
        scaleX = 0.8f
        scaleY = 0.8f
        visibility = View.GONE
    }

    fun setState(state: State, animate: Boolean = true) {
        if (currentState == state) return

        // 取消之前的隐藏任务
        cancelHideRunnable()
        cancelAllAnimations()

        currentState = state

        when (state) {
            is State.Hidden -> hide(animate)
            is State.Loading -> showLoading(state.toolName, animate)
            is State.Success -> showSuccess(state.toolName, animate)
            is State.Error -> showError(state.toolName, animate)
        }
    }

    fun getState(): State = currentState

    private fun cancelAllAnimations() {
        currentAnimator?.cancel()
        breathingAnimator?.cancel()
        rippleAnimator?.cancel()
    }

    private fun cancelHideRunnable() {
        hideRunnable?.let { handler?.removeCallbacks(it) }
        hideRunnable = null
    }

    private fun hide(animate: Boolean) {
        stopBreathingAnimation()
        stopRippleAnimation()

        if (animate) {
            animateOut()
        } else {
            visibility = View.GONE
            alpha = 0f
        }
    }

    private fun showLoading(toolName: String, animate: Boolean) {
        // 设置内容 - 简洁显示
        titleView.text = formatToolName(toolName)
        subtitleView.isVisible = false  // 不显示副标题，更简洁

        // 图标设置 - 白色图标
        iconView.setImageResource(R.drawable.ic_tool)
        iconView.setColorFilter(0xFFFFFFFF.toInt())
        iconView.isVisible = true
        progressIndicator.isVisible = true

        // 状态点 - 不显示，更简洁
        statusDot.isVisible = false

        // 启动动画
        startAppearAnimation(animate)
        startRippleAnimation()
        startBreathingAnimation()

        // 展开宽度
        animateWidth(expandedWidth)
    }

    private fun showSuccess(toolName: String, animate: Boolean) {
        // 停止加载动画
        stopRippleAnimation()

        // 设置内容 - 简洁显示
        titleView.text = formatToolName(toolName)
        subtitleView.isVisible = false

        // 图标设置 - 白色勾选
        iconView.isVisible = true
        progressIndicator.isVisible = false
        iconView.setImageResource(R.drawable.ic_check)
        iconView.setColorFilter(0xFFFFFFFF.toInt())

        // 状态点 - 不显示
        statusDot.isVisible = false

        // 启动动画
        startAppearAnimation(animate)
        startSuccessAnimation()

        // 收缩宽度
        animateWidth(collapsedWidth)

        // 2秒后自动隐藏
        scheduleHide(2000)
    }

    private fun showError(toolName: String, animate: Boolean) {
        // 停止加载动画
        stopRippleAnimation()

        // 设置内容 - 简洁显示
        titleView.text = formatToolName(toolName)
        subtitleView.isVisible = false

        // 图标设置 - 白色错误图标
        iconView.isVisible = true
        progressIndicator.isVisible = false
        iconView.setImageResource(R.drawable.ic_close_simple)
        iconView.setColorFilter(0xFFFFFFFF.toInt())

        // 状态点 - 不显示
        statusDot.isVisible = false

        // 启动动画
        startAppearAnimation(animate)
        startErrorAnimation()

        // 收缩宽度
        animateWidth(collapsedWidth)

        // 2秒后自动隐藏
        scheduleHide(2000)
    }

    // ==================== 动画效果 ====================

    /**
     * 入场动画
     */
    private fun startAppearAnimation(animate: Boolean) {
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE

            if (animate) {
                alpha = 0f
                scaleX = 0.8f
                scaleY = 0.8f

                val set = AnimatorSet()
                set.playTogether(
                    ObjectAnimator.ofFloat(this, "alpha", 0f, 1f),
                    ObjectAnimator.ofFloat(this, "scaleX", 0.8f, 1.05f, 1f),
                    ObjectAnimator.ofFloat(this, "scaleY", 0.8f, 1.05f, 1f)
                )
                set.duration = 350
                set.interpolator = OvershootInterpolator(1.5f)
                currentAnimator = set
                set.start()
            } else {
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
            }
        }
    }

    /**
     * 出场动画
     */
    private fun animateOut() {
        stopBreathingAnimation()

        val set = AnimatorSet()
        set.playTogether(
            ObjectAnimator.ofFloat(this, "alpha", alpha, 0f),
            ObjectAnimator.ofFloat(this, "scaleX", scaleX, 0.7f),
            ObjectAnimator.ofFloat(this, "scaleY", scaleY, 0.7f)
        )
        set.duration = 250
        set.interpolator = AccelerateDecelerateInterpolator()
        set.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                visibility = View.GONE
            }
        })
        currentAnimator = set
        set.start()
    }

    /**
     * 呼吸动画 - Idle 状态轻微缩放
     */
    private fun startBreathingAnimation() {
        breathingAnimator?.cancel()

        breathingAnimator = ValueAnimator.ofFloat(0.98f, 1.02f).apply {
            duration = 2000
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val scale = anim.animatedValue as Float
                scaleX = scale
                scaleY = scale
            }
        }
        breathingAnimator?.start()
    }

    private fun stopBreathingAnimation() {
        breathingAnimator?.cancel()
        breathingAnimator = null
        scaleX = 1f
        scaleY = 1f
    }

    /**
     * 波纹扩散动画 - Loading 状态
     */
    private fun startRippleAnimation() {
        rippleAnimator?.cancel()

        // 波纹扩散
        val rippleScale = ValueAnimator.ofFloat(0.6f, 1.2f).apply {
            duration = 1000
            repeatMode = ValueAnimator.RESTART
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val scale = anim.animatedValue as Float
                rippleBackground.scaleX = scale
                rippleBackground.scaleY = scale
                rippleBackground.alpha = 1f - (scale - 0.6f) / 0.6f * 0.7f
            }
        }

        // 图标旋转
        val iconRotation = ObjectAnimator.ofFloat(iconView, "rotation", 0f, 360f).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }

        val set = AnimatorSet()
        set.playTogether(rippleScale, iconRotation)
        rippleAnimator = set
        set.start()
    }

    private fun stopRippleAnimation() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        rippleBackground.alpha = 0f
        iconView.rotation = 0f
    }

    /**
     * 成功动画 - 弹跳效果
     */
    private fun startSuccessAnimation() {
        // 停止呼吸动画
        stopBreathingAnimation()

        // 弹跳缩放
        val bounceX = ObjectAnimator.ofFloat(this, "scaleX", 1f, 1.15f, 0.95f, 1.02f, 1f).apply {
            duration = 500
            interpolator = AnticipateOvershootInterpolator(2f)
        }
        val bounceY = ObjectAnimator.ofFloat(this, "scaleY", 1f, 1.15f, 0.95f, 1.02f, 1f).apply {
            duration = 500
            interpolator = AnticipateOvershootInterpolator(2f)
        }

        // 图标弹跳
        val iconBounce = ObjectAnimator.ofFloat(iconView, "scaleX", 0f, 1.3f, 1f).apply {
            duration = 400
            interpolator = OvershootInterpolator(3f)
        }
        val iconBounceY = ObjectAnimator.ofFloat(iconView, "scaleY", 0f, 1.3f, 1f).apply {
            duration = 400
            interpolator = OvershootInterpolator(3f)
        }

        val set = AnimatorSet()
        set.playTogether(bounceX, bounceY, iconBounce, iconBounceY)
        currentAnimator = set
        set.start()
    }

    /**
     * 错误动画 - 抖动效果
     */
    private fun startErrorAnimation() {
        // 停止呼吸动画
        stopBreathingAnimation()

        // 抖动
        val shake = ValueAnimator.ofFloat(0f, 10f, -10f, 8f, -8f, 5f, -5f, 3f, -3f, 0f).apply {
            duration = 500
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                translationX = anim.animatedValue as Float
            }
        }

        // 轻微变红
        val shakeY = ValueAnimator.ofFloat(1f, 1.05f, 0.98f, 1.02f, 1f).apply {
            duration = 500
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                scaleY = anim.animatedValue as Float
            }
        }

        val set = AnimatorSet()
        set.playTogether(shake, shakeY)
        currentAnimator = set
        set.start()
    }

    /**
     * 宽度动画
     */
    private fun animateWidth(targetWidth: Int) {
        val currentWidth = container.width
        if (currentWidth == targetWidth) return

        val widthAnim = ValueAnimator.ofInt(currentWidth, targetWidth).apply {
            duration = 300
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val lp = container.layoutParams
                lp.width = anim.animatedValue as Int
                container.layoutParams = lp
            }
        }
        widthAnim.start()
    }

    /**
     * 延迟隐藏
     */
    private fun scheduleHide(delayMs: Long) {
        cancelHideRunnable()

        hideRunnable = Runnable {
            if (currentState is State.Success || currentState is State.Error) {
                setState(State.Hidden)
            }
        }
        handler?.postDelayed(hideRunnable!!, delayMs)
    }

    /**
     * 格式化工具名 - 只取第一个单词
     */
    private fun formatToolName(name: String): String {
        return name
            .replace("_", " ")
            .replace("([a-z])([A-Z])".toRegex(), "$1 $2")
            .split(" ")
            .firstOrNull()
            ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            ?: name
    }

    private fun Int.dpToPx(): Int {
        return (this * context.resources.displayMetrics.density).toInt()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAllAnimations()
        cancelHideRunnable()
    }
}
