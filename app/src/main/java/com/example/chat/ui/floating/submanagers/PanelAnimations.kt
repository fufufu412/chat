package com.example.chat.ui.floating.submanagers

import android.view.View

/**
 * AI 面板动画管理器
 *
 * 负责：
 * - 入场/退场动画
 * - 最小化视图动画
 */
object PanelAnimations {

    /**
     * 入场动画
     */
    fun animateEnter(view: View) {
        view.translationY = -200f
        view.alpha = 0f
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(300)
            .start()
    }

    /**
     * 退场动画
     */
    fun animateExit(view: View, onEnd: () -> Unit) {
        view.animate()
            .translationY(-200f)
            .alpha(0f)
            .setDuration(200)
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
            .start()
    }

    /**
     * 最小化视图退场动画
     */
    fun animateMinimizedExit(view: View, onEnd: () -> Unit) {
        view.animate()
            .scaleX(0.5f)
            .scaleY(0.5f)
            .alpha(0f)
            .setDuration(150)
            .withEndAction(onEnd)
            .start()
    }
}