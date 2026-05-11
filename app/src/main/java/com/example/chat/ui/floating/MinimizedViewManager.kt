package com.example.chat.ui.floating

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
 * 最小化视图管理器
 */
class MinimizedViewManager(
    private val context: android.content.Context,
    private val windowManager: WindowManager,
    private val onRestore: () -> Unit
) {
    companion object {
        private const val TAG = "MinimizedViewManager"
    }

    private var minimizedView: View? = null
    private var minimizedLayoutParams: WindowManager.LayoutParams? = null

    // 最小化视图位置缓存（持久化位置）
    private var cachedMinimizedX: Int? = null
    private var cachedMinimizedY: Int? = null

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
            if (!r.avatar.isNullOrBlank()) {
                val avatarFile = File(context.filesDir, r.avatar)
                if (avatarFile.exists()) {
                    avatarView?.load(avatarFile) {
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                } else {
                    avatarView?.load(r.avatar) {
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                }
            } else {
                avatarView?.setImageResource(R.drawable.default_avatar)
            }
        }

        // 设置触摸监听 - 点击恢复，拖动移动
        minimizedView?.setOnTouchListener { v, event ->
            handleMinimizedTouch(v, event)
        }

        // 获取屏幕尺寸
        val displayMetrics = context.resources.displayMetrics
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels

        // 创建布局参数 - 可拖动的小窗口
        minimizedLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            // 使用缓存的位置，如果没有缓存则使用默认位置
            x = cachedMinimizedX ?: (screenWidth - 80)
            y = cachedMinimizedY ?: (screenHeight / 2 - 32)
        }

        windowManager.addView(minimizedView, minimizedLayoutParams)

        // 入场动画
        FloatingChatAnimations.animateMinimizedEnter(minimizedView!!)
    }

    /**
     * 隐藏最小化视图
     */
    fun hide() {
        if (minimizedView == null) return

        Log.i(TAG, "隐藏最小化视图")

        // 保存当前位置到缓存（在移除视图之前）
        minimizedLayoutParams?.let { params ->
            cachedMinimizedX = params.x
            cachedMinimizedY = params.y
            Log.d(TAG, "保存最小化位置: x=${params.x}, y=${params.y}")
        }

        FloatingChatAnimations.animateMinimizedExit(minimizedView!!) {
            windowManager.removeViewImmediate(minimizedView)
            minimizedView = null
        }
    }

    /**
     * 处理最小化视图的触摸事件
     */
    private fun handleMinimizedTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                initialX = minimizedLayoutParams?.x ?: 0
                initialY = minimizedLayoutParams?.y ?: 0
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val deltaX = (event.rawX - lastTouchX).toInt()
                val deltaY = (event.rawY - lastTouchY).toInt()

                minimizedLayoutParams?.let { params ->
                    params.x = initialX + deltaX
                    params.y = initialY + deltaY
                    windowManager.updateViewLayout(minimizedView, params)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val deltaX = Math.abs(event.rawX - lastTouchX).toInt()
                val deltaY = Math.abs(event.rawY - lastTouchY).toInt()

                // 保存当前位置到缓存
                minimizedLayoutParams?.let { params ->
                    cachedMinimizedX = params.x
                    cachedMinimizedY = params.y
                }

                // 如果移动距离很小，视为点击，恢复悬浮窗
                if (deltaX < 15 && deltaY < 15) {
                    Log.d(TAG, "点击头像，恢复悬浮窗")
                    onRestore()
                }
                return true
            }
        }
        return false
    }

    /**
     * 是否正在显示
     */
    fun isShowing(): Boolean = minimizedView != null
}
