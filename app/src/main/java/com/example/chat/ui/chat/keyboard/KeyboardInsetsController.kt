package com.example.chat.ui.chat.keyboard

import android.content.Context
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 键盘弹起/收起的 UI 联动控制器（单一职责）。
 *
 * 负责：
 * 1. 监听 IME 高度变化，将输入区上移、把消息区底部加上等量 padding；
 * 2. 通过 [onImeVisibilityChanged] 回调通知 Activity 键盘可见状态；
 * 3. 提供主动隐藏软键盘的能力。
 *
 * 使用方式：
 * - 在 Activity 中创建实例并调用 [attach] 开启监听；
 * - 在 [android.app.Activity.onDestroy] 中调用 [detach] 解绑监听，避免内存泄漏。
 */
class KeyboardInsetsController(
    private val rootView: View,
    private val inputArea: View,
    private val messagesContainer: View,
    private val onImeVisibilityChanged: (Boolean) -> Unit
) {

    /**
     * 键盘从隐藏变为可见瞬间的回调。
     * 由 Activity 设置，用于执行"键盘弹起时强制滚动到末尾"等行为。
     * 不在每次 IME dispatch 触发，仅在状态从 false→true 时触发一次。
     */
    var onKeyboardShown: (() -> Unit)? = null

    /** 上一次的 IME 可见状态，用于检测从 false→true 的状态切换 */
    private var previousImeVisible: Boolean = false

    /**
     * 安装 WindowInsets 监听器并触发首次 dispatch。
     * 监听 IME 高度变化，驱动 UI 联动效果。
     */
    fun attach() {
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val imeHeight = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val isImeVisible = imeHeight > 0

            // 输入框上移到键盘上方（顶栏保持原位）
            inputArea.translationY = if (isImeVisible) -imeHeight.toFloat() else 0f
            // 消息区域底部加 padding，让 RecyclerView 高度收缩，最新消息自然停留在键盘上方
            messagesContainer.setPadding(0, 0, 0, if (isImeVisible) imeHeight else 0)

            // 同步可见状态给 Activity（dispatchTouchEvent 会用到）
            onImeVisibilityChanged(isImeVisible)

            // 状态从 false→true 的瞬间触发"键盘弹起"回调
            if (isImeVisible && !previousImeVisible) {
                onKeyboardShown?.invoke()
            }
            previousImeVisible = isImeVisible

            // 不消费 insets，让其他 View 继续处理
            insets
        }
        // 确保首次进入时 insets 被 dispatch
        ViewCompat.requestApplyInsets(rootView)
    }

    /**
     * 解绑 WindowInsets 监听器，避免持有 Activity 引用。
     */
    fun detach() {
        ViewCompat.setOnApplyWindowInsetsListener(rootView, null)
    }

    /**
     * 主动隐藏软键盘。
     * 由 [inputArea] 的 windowToken 获取 InputMethodManager。
     */
    fun hideKeyboard() {
        val imm = rootView.context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager
        imm?.hideSoftInputFromWindow(inputArea.windowToken, 0)
    }
}
