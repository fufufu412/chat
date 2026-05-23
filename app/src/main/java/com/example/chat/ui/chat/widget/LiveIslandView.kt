package com.example.chat.ui.chat.widget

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
        /** 上下文行（如 "子任务: 打开微信"），为空则不显示 */
        abstract val context: String

        data class Loading(val title: String, val subtitle: String = "", override val context: String = "") : State()
        data class Success(val title: String, val subtitle: String = "", override val context: String = "") : State()
        data class Error(val title: String, val subtitle: String = "", override val context: String = "") : State()
        object Hidden : State() {
            override val context: String = ""
        }
    }

    // 视图引用
    private val container: View
    private val iconContainer: View
    private val rippleBackground: View
    private val iconView: ImageView
    private val contextView: TextView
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
    private var pendingStateRunnable: Runnable? = null  // 延迟状态切换任务

    // 最小显示时间（毫秒）- 确保用户能感知到状态变化
    private var stateStartTime: Long = 0
    private val minDisplayTimeMs: Long = 1500  // 最小显示 1.5 秒

    // 尺寸
    private var collapsedWidth = 0
    private var expandedWidth = 0

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.view_live_island, this, true)
        container = view.findViewById(R.id.islandContainer)
        iconContainer = view.findViewById(R.id.iconContainer)
        rippleBackground = view.findViewById(R.id.rippleBackground)
        iconView = view.findViewById(R.id.islandIcon)
        contextView = view.findViewById(R.id.islandContext)
        titleView = view.findViewById(R.id.islandTitle)
        subtitleView = view.findViewById(R.id.islandSubtitle)
        statusDot = view.findViewById(R.id.statusDot)
        progressIndicator = view.findViewById(R.id.islandProgress)

        // 尺寸
        collapsedWidth = 200.dpToPx()
        expandedWidth = 260.dpToPx()

        // 初始隐藏
        alpha = 0f
        scaleX = 0.8f
        scaleY = 0.8f
        visibility = View.GONE

        // 初始化状态时间戳
        stateStartTime = 0
    }

    fun setState(state: State, animate: Boolean = true) {
        android.util.Log.d("LiveIslandView", "setState: currentState=$currentState, newState=$state, animate=$animate")

        if (currentState == state) {
            android.util.Log.d("LiveIslandView", "setState: same state, skipping")
            return
        }

        // 取消之前的隐藏任务和延迟状态切换任务
        cancelHideRunnable()
        cancelPendingStateRunnable()
        cancelAllAnimations()

        // 检查是否需要延迟状态切换（确保最小显示时间）
        val now = System.currentTimeMillis()
        val elapsed = now - stateStartTime
        val needDelay = currentState is State.Loading &&
                        state is State.Success &&
                        elapsed < minDisplayTimeMs &&
                        stateStartTime > 0

        if (needDelay) {
            val delayMs = minDisplayTimeMs - elapsed
            android.util.Log.d("LiveIslandView", "setState: delaying state change by ${delayMs}ms (elapsed=${elapsed}ms)")
            pendingStateRunnable = Runnable {
                applyState(state, animate)
            }
            handler?.postDelayed(pendingStateRunnable!!, delayMs)
        } else {
            applyState(state, animate)
        }
    }

    private fun cancelPendingStateRunnable() {
        pendingStateRunnable?.let { handler?.removeCallbacks(it) }
        pendingStateRunnable = null
    }

    private fun applyState(state: State, animate: Boolean) {
        currentState = state
        stateStartTime = System.currentTimeMillis()
        android.util.Log.d("LiveIslandView", "setState: applying new state")

        when (state) {
            is State.Hidden -> hide(animate)
            is State.Loading -> showLoading(state.title, state.subtitle, state.context, animate)
            is State.Success -> showSuccess(state.title, state.subtitle, state.context, animate)
            is State.Error -> showError(state.title, state.subtitle, state.context, animate)
        }
    }

    fun getState(): State = currentState

    private fun cancelAllAnimations() {
        currentAnimator?.cancel()
        currentAnimator = null
        breathingAnimator?.cancel()
        breathingAnimator = null
        rippleAnimator?.cancel()
        rippleAnimator = null
        // 取消动画后确保释放硬件层，避免颜色混合问题
        setLayerType(View.LAYER_TYPE_NONE, null)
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

    /** 更新上下文行（子智能体信息） */
    private fun updateContextLine(context: String) {
        if (context.isNotEmpty()) {
            contextView.text = context
            contextView.isVisible = true
        } else {
            contextView.isVisible = false
        }
    }

    private fun showLoading(title: String, subtitle: String, context: String, animate: Boolean) {
        android.util.Log.d("LiveIslandView", "showLoading: title=$title, subtitle=$subtitle, context=$context")

        // 记录 Loading 状态开始时间
        stateStartTime = System.currentTimeMillis()

        // 设置上下文行
        updateContextLine(context)

        // 设置内容
        titleView.text = title
        if (subtitle.isNotEmpty()) {
            subtitleView.text = subtitle
            subtitleView.isVisible = true
        } else {
            subtitleView.isVisible = false
        }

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

    private fun showSuccess(title: String, subtitle: String, context: String, animate: Boolean) {
        // 停止加载动画
        stopRippleAnimation()

        // 设置上下文行
        updateContextLine(context)

        // 设置内容
        titleView.text = title
        if (subtitle.isNotEmpty()) {
            subtitleView.text = subtitle
            subtitleView.isVisible = true
        } else {
            subtitleView.isVisible = false
        }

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

        // 不自动隐藏，等待外部调用隐藏或新的工具信息
    }

    private fun showError(title: String, subtitle: String, context: String, animate: Boolean) {
        // 停止加载动画
        stopRippleAnimation()

        // 设置上下文行
        updateContextLine(context)

        // 设置内容
        titleView.text = title
        if (subtitle.isNotEmpty()) {
            subtitleView.text = subtitle
            subtitleView.isVisible = true
        } else {
            subtitleView.isVisible = false
        }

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

        // 不自动隐藏，等待外部调用隐藏或新的工具信息
    }

    // ==================== 动画效果 ====================

    /**
     * 入场动画
     * 使用硬件加速层将动画合成交给 GPU RenderThread，避免主线程竞争
     */
    private fun startAppearAnimation(animate: Boolean) {
        android.util.Log.d("LiveIslandView", "startAppearAnimation: animate=$animate, visibility=$visibility")

        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            android.util.Log.d("LiveIslandView", "startAppearAnimation: set visibility to VISIBLE")

            if (animate) {
                // 启用硬件加速层，将合成工作交给 GPU RenderThread
                // 这样即使主线程被 WebView 操作阻塞，动画帧也不会丢失
                setLayerType(View.LAYER_TYPE_HARDWARE, null)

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
                set.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        // 动画结束后释放硬件层，避免内存占用
                        setLayerType(View.LAYER_TYPE_NONE, null)
                    }
                })
                currentAnimator = set
                set.start()
                android.util.Log.d("LiveIslandView", "startAppearAnimation: animation started with hardware layer")
            } else {
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
                android.util.Log.d("LiveIslandView", "startAppearAnimation: set final state without animation")
            }
        } else {
            // 视图已可见时，确保状态正确（可能被呼吸动画修改）
            android.util.Log.d("LiveIslandView", "startAppearAnimation: already visible, ensuring correct state")
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
        }
    }

    /**
     * 出场动画
     * 使用硬件加速层确保动画流畅
     */
    private fun animateOut() {
        stopBreathingAnimation()

        // 启用硬件加速层
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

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
                // 释放硬件层
                setLayerType(View.LAYER_TYPE_NONE, null)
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
     * 使用硬件加速层确保动画流畅
     */
    private fun startSuccessAnimation() {
        // 停止呼吸动画
        stopBreathingAnimation()

        // 启用硬件加速层
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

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
        set.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                // 释放硬件层
                setLayerType(View.LAYER_TYPE_NONE, null)
            }
        })
        currentAnimator = set
        set.start()
    }

    /**
     * 错误动画 - 抖动效果
     * 使用硬件加速层确保动画流畅
     */
    private fun startErrorAnimation() {
        // 停止呼吸动画
        stopBreathingAnimation()

        // 启用硬件加速层
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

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
        set.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                // 释放硬件层
                setLayerType(View.LAYER_TYPE_NONE, null)
            }
        })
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
        cancelPendingStateRunnable()
    }
}
