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
    private val cardSkillTag: TextView

    // 动画
    private var rippleAnimator: Animator? = null
    private var currentAnimator: Animator? = null

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.view_task_card, this, true)
        container = view.findViewById(R.id.cardContainer)
        rippleBackground = view.findViewById(R.id.rippleBackground)
        iconContainer = view.findViewById(R.id.iconContainer)
        cardIcon = view.findViewById(R.id.cardIcon)
        cardProgress = view.findViewById(R.id.cardProgress)
        cardTitle = view.findViewById(R.id.cardTitle)
        cardSkillTag = view.findViewById(R.id.cardSkillTag)

        // 初始状态
        cardProgress.isVisible = false
    }

    /**
     * 设置任务状态
     */
    fun setState(state: TaskStateManager.TaskState) {
        cancelAllAnimations()

        // 设置标题
        cardTitle.text = state.promptPreview

        // 设置 skill 标签
        val skillId = state.skillId
        if (!skillId.isNullOrEmpty()) {
            cardSkillTag.text = formatSkillId(skillId)
            cardSkillTag.isVisible = true
        } else {
            cardSkillTag.isVisible = false
        }

        when (state) {
            is TaskStateManager.TaskState.Loading -> showLoading(state)
            is TaskStateManager.TaskState.Success -> showSuccess(state)
            is TaskStateManager.TaskState.Error -> showError(state)
        }
    }

    private fun showLoading(state: TaskStateManager.TaskState.Loading) {
        cardIcon.isVisible = true
        cardProgress.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_tool)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 启动波纹动画
        startRippleAnimation()
    }

    private fun showSuccess(state: TaskStateManager.TaskState.Success) {
        stopRippleAnimation()
        cardProgress.isVisible = false
        cardIcon.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_check)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 成功动画
        startSuccessAnimation()
    }

    private fun showError(state: TaskStateManager.TaskState.Error) {
        stopRippleAnimation()
        cardProgress.isVisible = false
        cardIcon.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_close_simple)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 错误动画
        startErrorAnimation()
    }

    // ==================== 动画效果 ====================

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
        val iconRotation = ObjectAnimator.ofFloat(cardIcon, "rotation", 0f, 360f).apply {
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
        cardIcon.rotation = 0f
    }

    private fun startSuccessAnimation() {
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
        currentAnimator = set
        set.start()
    }

    private fun startErrorAnimation() {
        val shake = ValueAnimator.ofFloat(0f, 8f, -8f, 6f, -6f, 4f, -4f, 2f, -2f, 0f).apply {
            duration = 400
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                translationX = anim.animatedValue as Float
            }
        }

        currentAnimator = shake
        shake.start()
    }

    private fun cancelAllAnimations() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        currentAnimator?.cancel()
        currentAnimator = null
        translationX = 0f
    }

    private fun formatSkillId(skillId: String): String {
        return skillId
            .replace("_", " ")
            .replace("-", " ")
            .split(" ")
            .firstOrNull()
            ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            ?: skillId
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAllAnimations()
    }
}