package com.example.chat.ui.floating.submanagers

import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.ui.floating.animation.FloatingChatAnimations
import com.example.chat.core.role.BotRole
import java.io.File

/**
 * AI 面板最小化管理器
 *
 * 负责：
 * - 最小化视图显示/隐藏
 * - 最小化视图拖动
 * - 最小化位置缓存
 */
class PanelMinimizedManager(
    private val context: android.content.Context,
    private val getWindowManager: () -> WindowManager?,
    private val onRestore: () -> Unit
) {
    companion object {
        private const val TAG = "PanelMinimizedManager"
        private const val TAP_THRESHOLD = 15
    }

    private var minimizedView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    // 位置缓存
    private var cachedX: Int? = null
    private var cachedY: Int? = null

    // 拖动相关
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var initialX = 0
    private var initialY = 0

    /**
     * 显示最小化视图
     */
    fun show(role: BotRole?) {
        if (minimizedView != null) return

        Log.i(TAG, "显示最小化视图")

        val inflater = LayoutInflater.from(context)
        minimizedView = inflater.inflate(R.layout.floating_chat_minimized, null)

        // 加载角色头像
        role?.let { r ->
            val avatarView = minimizedView?.findViewById<ImageView>(R.id.imageAvatar)
            loadAvatar(avatarView, r)
        }

        // 设置触摸监听
        minimizedView?.setOnTouchListener { v, event ->
            handleTouch(v, event)
        }

        // 获取屏幕尺寸
        val displayMetrics = context.resources.displayMetrics
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels

        // 创建布局参数
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = cachedX ?: (screenWidth - 80)
            y = cachedY ?: (screenHeight / 2 - 32)
        }

        getWindowManager()?.addView(minimizedView, layoutParams)
        FloatingChatAnimations.animateMinimizedEnter(minimizedView!!)
    }

    /**
     * 隐藏最小化视图
     */
    fun hide() {
        if (minimizedView == null) return

        // 保存位置
        layoutParams?.let { params ->
            cachedX = params.x
            cachedY = params.y
        }

        FloatingChatAnimations.animateMinimizedExit(minimizedView!!) {
            getWindowManager()?.removeViewImmediate(minimizedView)
            minimizedView = null
        }
    }

    /**
     * 处理触摸事件
     */
    private fun handleTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                initialX = layoutParams?.x ?: 0
                initialY = layoutParams?.y ?: 0
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val deltaX = (event.rawX - lastTouchX).toInt()
                val deltaY = (event.rawY - lastTouchY).toInt()

                layoutParams?.let { params ->
                    params.x = initialX + deltaX
                    params.y = initialY + deltaY
                    getWindowManager()?.updateViewLayout(minimizedView, params)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 保存位置
                layoutParams?.let { params ->
                    cachedX = params.x
                    cachedY = params.y
                }

                // 点击恢复
                val deltaX = kotlin.math.abs(event.rawX - lastTouchX).toInt()
                val deltaY = kotlin.math.abs(event.rawY - lastTouchY).toInt()

                if (deltaX < TAP_THRESHOLD && deltaY < TAP_THRESHOLD) {
                    Log.d(TAG, "点击头像，恢复悬浮窗")
                    onRestore()
                }
                return true
            }
        }
        return false
    }

    /**
     * 加载头像
     */
    private fun loadAvatar(avatarView: ImageView?, role: BotRole) {
        if (!role.avatar.isNullOrBlank()) {
            val avatarFile = File(context.filesDir, role.avatar)
            if (avatarFile.exists()) {
                avatarView?.load(avatarFile) {
                    transformations(CircleCropTransformation())
                }
            } else {
                avatarView?.load(role.avatar) {
                    transformations(CircleCropTransformation())
                }
            }
        } else {
            avatarView?.setImageResource(R.drawable.default_avatar)
        }
    }

    /**
     * 是否正在显示
     */
    fun isShowing(): Boolean = minimizedView != null
}