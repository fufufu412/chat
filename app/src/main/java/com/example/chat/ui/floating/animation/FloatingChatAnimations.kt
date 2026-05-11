package com.example.chat.ui.floating.animation

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator
import android.view.animation.ScaleAnimation
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * 悬浮窗动画管理
 */
object FloatingChatAnimations {

    /**
     * 入场动画 - 从顶部滑入
     */
    fun animateEnter(view: View) {
        view.translationY = -200f
        view.alpha = 0f
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(300)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
    }

    /**
     * 退出动画 - 向上滑出
     */
    fun animateExit(view: View, onEnd: () -> Unit) {
        view.animate()
            .translationY(-200f)
            .alpha(0f)
            .setDuration(200)
            .setInterpolator(AccelerateInterpolator(1.5f))
            .withEndAction(onEnd)
            .start()
    }

    /**
     * 最小化视图入场动画
     */
    fun animateMinimizedEnter(view: View) {
        view.scaleX = 0.5f
        view.scaleY = 0.5f
        view.alpha = 0f
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /**
     * 最小化视图退出动画
     */
    fun animateMinimizedExit(view: View, onEnd: () -> Unit) {
        view.animate()
            .scaleX(0.5f)
            .scaleY(0.5f)
            .alpha(0f)
            .setDuration(150)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction(onEnd)
            .start()
    }

    /**
     * 侧边栏展开/收起动画
     * 主界面添加蒙版虚化效果，不移动
     */
    fun animateSidebar(
        sidebarContainer: LinearLayout,
        mainContentArea: LinearLayout,
        sidebarWidth: Float,
        open: Boolean,
        onEnd: () -> Unit
    ) {
        sidebarContainer.visibility = View.VISIBLE

        val animator = ValueAnimator.ofFloat(
            if (open) 0f else 1f,
            if (open) 1f else 0f
        ).apply {
            duration = 250
            interpolator = DecelerateInterpolator()

            addUpdateListener { anim ->
                val fraction = anim.animatedValue as Float
                // 侧边栏从左侧滑入
                sidebarContainer.translationX = -sidebarWidth * (1 - fraction)
                // 主界面不移动，只添加蒙版效果
                mainContentArea.alpha = 1f - fraction * 0.3f
            }

            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onEnd()
                }
            })
        }
        animator.start()
    }

    /**
     * 启动思考动画 - 头像呼吸效果
     */
    fun startThinkingAnimation(view: View) {
        val avatar = view.findViewById<ImageView>(com.example.chat.R.id.imageAvatar)
        avatar?.let {
            if (it.animation == null) {
                val scaleAnimation = ScaleAnimation(
                    1f, 1.1f, 1f, 1.1f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f
                )
                scaleAnimation.duration = 1000
                scaleAnimation.repeatCount = Animation.INFINITE
                scaleAnimation.repeatMode = Animation.REVERSE
                scaleAnimation.interpolator = AccelerateDecelerateInterpolator()
                it.startAnimation(scaleAnimation)
            }
        }
    }

    /**
     * 停止思考动画
     */
    fun stopThinkingAnimation(view: View) {
        view.findViewById<ImageView>(com.example.chat.R.id.imageAvatar)?.clearAnimation()
    }

    /**
     * 启动录音动画
     */
    fun startRecordingAnimation(view: View) {
        val waves = listOf(
            view.findViewById<View>(com.example.chat.R.id.wave1),
            view.findViewById<View>(com.example.chat.R.id.wave2),
            view.findViewById<View>(com.example.chat.R.id.wave3),
            view.findViewById<View>(com.example.chat.R.id.wave4),
            view.findViewById<View>(com.example.chat.R.id.wave5)
        )

        waves.forEachIndexed { index, wave ->
            wave?.let {
                val animation = ScaleAnimation(
                    1f, 1f, 0.5f, 1.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f
                )
                animation.duration = 300
                animation.repeatCount = Animation.INFINITE
                animation.repeatMode = Animation.REVERSE
                animation.startOffset = index * 50L
                it.startAnimation(animation)
            }
        }
    }

    /**
     * 停止录音动画
     */
    fun stopRecordingAnimation(view: View) {
        val waves = listOf(
            view.findViewById<View>(com.example.chat.R.id.wave1),
            view.findViewById<View>(com.example.chat.R.id.wave2),
            view.findViewById<View>(com.example.chat.R.id.wave3),
            view.findViewById<View>(com.example.chat.R.id.wave4),
            view.findViewById<View>(com.example.chat.R.id.wave5)
        )
        waves.forEach { it?.clearAnimation() }
    }
}
