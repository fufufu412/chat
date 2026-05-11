package com.example.chat.ui.role.common

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.LinearLayout

/**
 * 侧边栏快速索引视图，支持触摸滑动选择字母
 */
class SidebarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private var onTouchListener: ((Float, Int) -> Unit)? = null

    fun setOnSidebarTouchListener(listener: (y: Float, action: Int) -> Unit) {
        onTouchListener = listener
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        onTouchListener?.invoke(event.y, event.action)
        performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
