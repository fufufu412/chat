package com.example.chat.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.MotionEvent
import androidx.core.view.isVisible

/**
 * 视图动画扩展函数 - 莫兰迪色系 + 简约像素风
 * 提供平滑的 fade/slide/scale 动画
 */

/**
 * 淡入动画
 */
fun View.fadeIn(duration: Long = 250) {
    if (isVisible && alpha == 1f) return
    alpha = 0f
    isVisible = true
    setLayerType(View.LAYER_TYPE_HARDWARE, null)
    ObjectAnimator.ofFloat(this, "alpha", 0f, 1f).apply {
        this.duration = duration
        interpolator = DecelerateInterpolator(1.5f)
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                setLayerType(View.LAYER_TYPE_NONE, null)
            }
        })
        start()
    }
}

/**
 * 淡出动画
 */
fun View.fadeOut(duration: Long = 200, onEnd: (() -> Unit)? = null) {
    if (!isVisible && alpha == 0f) {
        onEnd?.invoke()
        return
    }
    // 使用硬件层加速
    setLayerType(View.LAYER_TYPE_HARDWARE, null)
    ObjectAnimator.ofFloat(this, "alpha", 1f, 0f).apply {
        this.duration = duration
        interpolator = AccelerateInterpolator(1.5f)
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                setLayerType(View.LAYER_TYPE_NONE, null)
                isVisible = false
                alpha = 1f
                onEnd?.invoke()
            }
        })
        start()
    }
}

/**
 * 向上滑动显示 - 简化为淡入动画
 */
fun View.slideUp(duration: Long = 250) {
    if (isVisible && alpha == 1f) return

    alpha = 0f
    visibility = View.VISIBLE
    setLayerType(View.LAYER_TYPE_HARDWARE, null)

    ObjectAnimator.ofFloat(this, "alpha", 0f, 1f).apply {
        this.duration = duration
        interpolator = DecelerateInterpolator(1.5f)
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                setLayerType(View.LAYER_TYPE_NONE, null)
            }
        })
        start()
    }
}

/**
 * 向下滑动隐藏 - 简化为淡出动画
 */
fun View.slideDown(duration: Long = 200, onEnd: (() -> Unit)? = null) {
    if (!isVisible && alpha == 0f) {
        onEnd?.invoke()
        return
    }

    setLayerType(View.LAYER_TYPE_HARDWARE, null)

    ObjectAnimator.ofFloat(this, "alpha", 1f, 0f).apply {
        this.duration = duration
        interpolator = AccelerateInterpolator(1.5f)
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                setLayerType(View.LAYER_TYPE_NONE, null)
                visibility = View.GONE
                alpha = 1f
                onEnd?.invoke()
            }
        })
        start()
    }
}

/**
 * 缩放弹入动画（用于工具调用胶囊等）
 */
fun View.scaleIn(duration: Long = 350) {
    scaleX = 0.5f
    scaleY = 0.5f
    alpha = 0f
    isVisible = true
    setLayerType(View.LAYER_TYPE_HARDWARE, null)

    val scaleXAnim = ObjectAnimator.ofFloat(this, "scaleX", 0.5f, 1f).apply {
        this.duration = duration
        interpolator = OvershootInterpolator(1.8f)
    }
    val scaleYAnim = ObjectAnimator.ofFloat(this, "scaleY", 0.5f, 1f).apply {
        this.duration = duration
        interpolator = OvershootInterpolator(1.8f)
    }
    val alphaAnim = ObjectAnimator.ofFloat(this, "alpha", 0f, 1f).apply {
        this.duration = duration
    }

    scaleXAnim.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            setLayerType(View.LAYER_TYPE_NONE, null)
        }
    })

    scaleXAnim.start()
    scaleYAnim.start()
    alphaAnim.start()
}

/**
 * 缩放弹出动画
 */
fun View.scaleOut(duration: Long = 200, onEnd: (() -> Unit)? = null) {
    setLayerType(View.LAYER_TYPE_HARDWARE, null)
    val scaleXAnim = ObjectAnimator.ofFloat(this, "scaleX", 1f, 0.5f).apply {
        this.duration = duration
        interpolator = AccelerateInterpolator(1.5f)
    }
    val scaleYAnim = ObjectAnimator.ofFloat(this, "scaleY", 1f, 0.5f).apply {
        this.duration = duration
        interpolator = AccelerateInterpolator(1.5f)
    }
    val alphaAnim = ObjectAnimator.ofFloat(this, "alpha", 1f, 0f).apply {
        this.duration = duration
        interpolator = AccelerateInterpolator(1.5f)
    }

    alphaAnim.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            setLayerType(View.LAYER_TYPE_NONE, null)
            isVisible = false
            scaleX = 1f
            scaleY = 1f
            alpha = 1f
            onEnd?.invoke()
        }
    })

    scaleXAnim.start()
    scaleYAnim.start()
    alphaAnim.start()
}

/**
 * 按钮按下缩放效果
 */
fun View.animatePressDown() {
    ObjectAnimator.ofFloat(this, "scaleX", 1f, 0.94f).apply {
        duration = 80
        start()
    }
    ObjectAnimator.ofFloat(this, "scaleY", 1f, 0.94f).apply {
        duration = 80
        start()
    }
}

fun View.animatePressUp() {
    ObjectAnimator.ofFloat(this, "scaleX", 0.94f, 1f).apply {
        duration = 120
        interpolator = OvershootInterpolator(2f)
        start()
    }
    ObjectAnimator.ofFloat(this, "scaleY", 0.94f, 1f).apply {
        duration = 120
        interpolator = OvershootInterpolator(2f)
        start()
    }
}

/**
 * 设置点击触摸反馈
 */
fun View.setTouchFeedback() {
    setOnTouchListener { v, event ->
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                animatePressDown()
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                animatePressUp()
            }
        }
        false
    }
}

/**
 * 安全的可见性切换，避免重复动画
 */
fun View.showWithAnimation(animator: () -> Unit) {
    if (!isVisible) {
        animator()
    }
}

fun View.hideWithAnimation(animator: () -> Unit, onEnd: (() -> Unit)? = null) {
    if (isVisible) {
        animator()
    } else {
        onEnd?.invoke()
    }
}
