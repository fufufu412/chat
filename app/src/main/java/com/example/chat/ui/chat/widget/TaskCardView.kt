package com.example.chat.ui.chat.widget

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.chat.R

/**
 * 单个任务卡片视图
 *
 * 风格与 LiveIslandView 一致：
 * - 磨砂玻璃背景
 * - 圆角胶囊形状
 * - 触摸穿透（父容器处理）
 */
class TaskCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // 视图引用
    private val container: View
    private val rippleBackground: View
    private val iconContainer: View
    private val cardIcon: ImageView
    private val cardProgress: ProgressBar
    private val cardTitle: TextView
    private val cardSubtitle: TextView
    private val paramContainer: LinearLayout

    // 动画
    private var rippleAnimator: Animator? = null
    private var currentAnimator: Animator? = null

    /**
     * 设置内嵌模式下的卡片宽度
     *
     * 悬浮窗模式使用 XML 定义的 280dp，
     * 内嵌到 typing 视频右侧时需要缩小以适配屏幕
     */
    fun setEmbeddedWidth(widthPx: Int) {
        container.layoutParams = container.layoutParams?.apply { width = widthPx }
    }

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.view_task_card, this, true)
        container = view.findViewById(R.id.cardContainer)
        rippleBackground = view.findViewById(R.id.rippleBackground)
        iconContainer = view.findViewById(R.id.iconContainer)
        cardIcon = view.findViewById(R.id.cardIcon)
        cardProgress = view.findViewById(R.id.cardProgress)
        cardTitle = view.findViewById(R.id.cardTitle)
        cardSubtitle = view.findViewById(R.id.cardSubtitle)
        paramContainer = view.findViewById(R.id.paramContainer)

        // 初始状态
        cardProgress.isVisible = false
    }

    /**
     * 设置任务状态
     */
    fun setState(state: TaskStateManager.TaskState) {
        cancelAllAnimations()

        when (state) {
            is TaskStateManager.TaskState.Loading -> showLoading(state)
            is TaskStateManager.TaskState.Success -> showSuccess(state)
            is TaskStateManager.TaskState.Error -> showError(state)
        }
    }

    private fun showLoading(state: TaskStateManager.TaskState.Loading) {
        // Loading 状态：隐藏图标，仅显示 ProgressBar 旋转圆圈
        cardIcon.isVisible = false
        cardProgress.isVisible = true

        // 使用 ToolCardRenderer 统一渲染标题、副标题、参数
        val toolName = state.toolName
        val renderer = ToolCardRenderer.get()
        val content = if (!toolName.isNullOrEmpty()) {
            renderer.render(toolName, state.toolContext)
        } else {
            ToolCardRenderer.CardContent(
                title = state.promptPreview,
                subtitle = ""
            )
        }

        // 标题：优先使用 promptPreview，自定义渲染器有覆盖时采用
        cardTitle.text = state.promptPreview.takeIf { it.isNotEmpty() } ?: content.title
        cardTitle.kickMarquee()

        // 副标题
        if (content.subtitle.isNotEmpty()) {
            cardSubtitle.text = content.subtitle
            cardSubtitle.isVisible = true
            cardSubtitle.kickMarquee()
        } else {
            cardSubtitle.isVisible = false
        }

        // 参数行
        renderParamLines(content.paramLines)

        // 启动波纹动画
        startRippleAnimation()
    }

    private fun showSuccess(state: TaskStateManager.TaskState.Success) {
        stopRippleAnimation()
        cardProgress.isVisible = false
        cardIcon.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_check)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 设置标题
        cardTitle.text = state.promptPreview
        cardTitle.kickMarquee()

        // 有 summary 时显示为副标题，让用户看到结果详情（如规划的具体步骤）
        if (state.summary.isNotEmpty() && state.summary != "完成") {
            cardSubtitle.text = state.summary
            cardSubtitle.isVisible = true
            cardSubtitle.kickMarquee()
        } else {
            cardSubtitle.isVisible = false
        }

        // 成功状态不显示参数
        renderParamLines(emptyList())

        // 成功动画
        startSuccessAnimation()
    }

    private fun showError(state: TaskStateManager.TaskState.Error) {
        stopRippleAnimation()
        cardProgress.isVisible = false
        cardIcon.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_close_simple)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 设置标题
        cardTitle.text = state.promptPreview
        cardTitle.kickMarquee()

        cardSubtitle.isVisible = false
        renderParamLines(emptyList())

        // 错误动画
        startErrorAnimation()
    }

    /**
     * 渲染参数行。
     *
     * 每行一个参数，左侧参数描述（灰色小字），右侧参数值。
     */
    private fun renderParamLines(paramLines: List<ToolCardRenderer.ParamLine>) {
        paramContainer.removeAllViews()
        if (paramLines.isEmpty()) {
            paramContainer.isVisible = false
            return
        }

        val dp = resources.displayMetrics.density
        val textSizeSp = 11f
        val labelColor = 0xB0FFFFFF.toInt()
        val valueColor = 0xFFFFFFFF.toInt()

        for ((index, line) in paramLines.withIndex()) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }

            val labelView = TextView(context).apply {
                text = "${line.label}："
                setTextColor(labelColor)
                textSize = textSizeSp
                includeFontPadding = false
            }
            row.addView(labelView)

            val valueView = TextView(context).apply {
                text = line.value
                setTextColor(valueColor)
                textSize = textSizeSp
                includeFontPadding = false
                ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                setHorizontallyScrolling(true)
                isSingleLine = true
                isSelected = true
            }
            row.addView(valueView)

            paramContainer.addView(row)
        }

        paramContainer.isVisible = true
    }

    // ==================== 动画效果 ====================

    private fun startRippleAnimation() {
        rippleAnimator?.cancel()

        // 仅保留波纹扩散动画（移除图标旋转，Loading 状态已隐藏图标）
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

        rippleAnimator = rippleScale
        rippleScale.start()
    }

    private fun stopRippleAnimation() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        rippleBackground.alpha = 0f
    }

    private fun startSuccessAnimation() {
        // 启用硬件加速层，与 LiveIslandView 保持一致
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val iconBounceX = ObjectAnimator.ofFloat(cardIcon, "scaleX", 0f, 1.3f, 1f).apply {
            duration = 400
            interpolator = OvershootInterpolator(3f)
        }
        val iconBounceY = ObjectAnimator.ofFloat(cardIcon, "scaleY", 0f, 1.3f, 1f).apply {
            duration = 400
            interpolator = OvershootInterpolator(3f)
        }

        val set = AnimatorSet()
        set.playTogether(iconBounceX, iconBounceY)
        set.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                setLayerType(View.LAYER_TYPE_NONE, null)
            }
        })
        currentAnimator = set
        set.start()
    }

    private fun startErrorAnimation() {
        // 启用硬件加速层，与 LiveIslandView 保持一致
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val shake = ValueAnimator.ofFloat(0f, 8f, -8f, 6f, -6f, 4f, -4f, 2f, -2f, 0f).apply {
            duration = 400
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                translationX = anim.animatedValue as Float
            }
        }

        shake.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                setLayerType(View.LAYER_TYPE_NONE, null)
            }
        })
        currentAnimator = shake
        shake.start()
    }

    private fun cancelAllAnimations() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        currentAnimator?.cancel()
        currentAnimator = null
        translationX = 0f
        // 安全释放硬件层（与 LiveIslandView 保持一致）
        setLayerType(View.LAYER_TYPE_NONE, null)
    }

    /**
     * 启动跑马灯滚动。
     *
     * 悬浮窗为 TYPE_APPLICATION_OVERLAY + FLAG_NOT_FOCUSABLE，永远不会获得窗口/控件焦点，
     * 而 TextView 的 marquee 只能由焦点/窗口焦点/选中状态变化事件启动。若在 setState 中同步
     * 置 isSelected=true，此刻控件常常尚未完成 layout（mLayout 为 null 或可用宽度为 0），
     * startMarquee 前置条件不满足而静默放弃，之后再无事件重试，导致滚动不可用。
     *
     * 解决：先复位 isSelected=false（保证文本变化后能重新触发），再 post 到下一帧——
     * 此时 layout 已完成、文本宽度已知，置 isSelected=true 即可真正启动滚动。
     */
    private fun TextView.kickMarquee() {
        isSelected = false
        post { isSelected = true }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAllAnimations()
    }
}