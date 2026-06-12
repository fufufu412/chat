package com.example.chat.ui.floating.submanagers

import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import com.example.chat.R
import com.example.chat.ui.floating.util.Constants

/**
 * AI 面板拖动和焦点管理器
 *
 * 负责：
 * - 面板拖动功能
 * - 窗口焦点管理
 * - 输入框焦点切换
 */
class PanelDragManager(
    private val getFloatingView: () -> View?,
    private val getWindowManager: () -> WindowManager?,
    private val onFocusChanged: (Boolean) -> Unit
) {
    companion object {
        private const val TAG = "PanelDragManager"
    }

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var initialX = 0
    private var initialY = 0

    /**
     * 设置顶部栏拖动功能
     */
    fun setupDraggable(topBar: View?) {
        var isDragging = false
        var dragStartY = 0f

        topBar?.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    isDragging = false
                    dragStartY = event.rawY
                    initialY = (getFloatingView()?.layoutParams as? WindowManager.LayoutParams)?.y ?: 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaY = (event.rawY - dragStartY).toInt()
                    if (kotlin.math.abs(deltaY) > Constants.DRAG_THRESHOLD_PX) {
                        isDragging = true
                    }
                    if (isDragging) {
                        getFloatingView()?.let { fv ->
                            val params = fv.layoutParams as? WindowManager.LayoutParams
                            if (params != null) {
                                params.y = initialY + deltaY
                                getWindowManager()?.updateViewLayout(fv, params)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isDragging) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 更新窗口的可聚焦状态
     * @param notFocusable true 时窗口不获取焦点（默认状态，允许外部触摸穿透）
     *                     false 时窗口可获取焦点（输入框需要输入法时）
     */
    fun updateWindowFocusable(notFocusable: Boolean) {
        getFloatingView()?.let { view ->
            val currentParams = view.layoutParams as? WindowManager.LayoutParams
            if (currentParams != null) {
                val newFlags = if (notFocusable) {
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                } else {
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                }
                if (currentParams.flags != newFlags) {
                    currentParams.flags = newFlags
                    getWindowManager()?.updateViewLayout(view, currentParams)
                    Log.d(TAG, "更新窗口标志: notFocusable=$notFocusable")
                }
            }
        }
    }

    /**
     * 设置输入框焦点监听
     */
    fun setupInputFocusListener(editText: EditText?) {
        editText?.setOnFocusChangeListener { _, hasFocus ->
            Log.d(TAG, "输入框焦点: $hasFocus")
            updateWindowFocusable(!hasFocus)
            onFocusChanged(hasFocus)
        }
    }

    /**
     * 清除输入框焦点
     */
    fun clearInputFocus() {
        getFloatingView()?.findViewById<EditText>(R.id.editTextInput)?.clearFocus()
    }
}