package com.example.chat.ui.chat.topbar

import android.annotation.SuppressLint
import android.app.Activity
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.chat.ui.chat.ChatUiState

/**
 * ChatActivity 顶栏（topBar）状态渲染与点击入口委托。
 *
 * 单一职责：
 * - 应用状态栏 inset 到 topBar 的 paddingTop / minimumHeight（替代 Activity 直接 setPadding）。
 * - 把 `ChatUiState.isTyping` / `typingMessage` / `isGeneratingImage` 投影到 `textTypingStatus`
 *   的可见性与文案上，保留原防抖逻辑。
 * - 把 `ChatUiState.currentRole.name` 投影到 `textRoleName`，并在 typing 期间自动隐藏角色名。
 * - 把 `btnBack` / `btnRoleSettings` 的点击透传给 Activity，避免本类直接持有 Activity 业务依赖
 *   （如 `sessionSettingsLauncher`、`RoleConfigActivity` 跳转）。
 *
 * Controller 本身不持有 ViewModel/Activity 业务引用，可单测。
 */
class TopBarController(
    private val activity: Activity,
    private val topBar: View,
    private val btnBack: View,
    private val textRoleName: TextView,
    private val textTypingStatus: TextView,
    private val btnRoleSettings: View,
    private val onBackClicked: () -> Unit,
    private val onRoleSettingsClicked: () -> Unit
) {

    init {
        // 绑定点击事件：行为由 Activity 注入，本类不感知具体路由
        btnBack.setOnClickListener { onBackClicked() }
        btnRoleSettings.setOnClickListener { onRoleSettingsClicked() }
    }

    /**
     * 根据系统状态栏高度设置 topBar 的 paddingTop 与 minimumHeight，
     * 行为与原 onCreate 中直接对 `binding.topBar` 的 setPadding 等价。
     */
    @SuppressLint("InternalInsetResource")
    fun applyStatusBarInset() {
        val statusBarResId = activity.resources.getIdentifier(
            "status_bar_height",
            "dimen",
            "android"
        )
        if (statusBarResId > 0) {
            val statusBarHeight = activity.resources.getDimensionPixelSize(statusBarResId)
            val contentHeight = (48 * activity.resources.displayMetrics.density).toInt()
            topBar.setPadding(
                topBar.paddingLeft,
                statusBarHeight,
                topBar.paddingRight,
                topBar.paddingBottom
            )
            topBar.minimumHeight = statusBarHeight + contentHeight
        }
    }

    /**
     * 把 [ChatUiState] 中与顶栏相关的字段渲染到对应 view 上。
     * 包含：
     * - `textTypingStatus` 可见性与文案（防抖）
     * - `textRoleName` 可见性（typing 时隐藏）与文案（防抖）
     */
    fun update(state: ChatUiState) {
        // Top bar typing status (类似微信) - 防抖：只在值变化时更新
        if (textTypingStatus.isVisible != state.isTyping) {
            textTypingStatus.isVisible = state.isTyping
        }
        if (state.isTyping) {
            val newTypingText = when {
                state.isGeneratingImage -> "正在火急火燎的绘制中..."
                state.typingMessage.isNotBlank() -> state.typingMessage
                else -> "思考中..."
            }
            if (textTypingStatus.text?.toString() != newTypingText) {
                textTypingStatus.text = newTypingText
            }
        }

        // 思考时隐藏昵称，不思考时显示昵称 - 防抖
        val shouldShowRoleName = !state.isTyping
        if (textRoleName.isVisible != shouldShowRoleName) {
            textRoleName.isVisible = shouldShowRoleName
        }

        // 角色名 - 防抖
        state.currentRole?.let { role ->
            val newName = role.name
            if (textRoleName.text?.toString() != newName) {
                textRoleName.text = newName
            }
        }
    }

    /**
     * 直接设置角色名（保留入口，便于 Activity 在非 update 路径下调用）。
     */
    fun setRoleName(name: String) {
        if (textRoleName.text?.toString() != name) {
            textRoleName.text = name
        }
    }

    /**
     * 直接设置 typing 状态（保留入口，便于 Activity 在非 update 路径下调用）。
     */
    fun setTypingStatus(visible: Boolean, text: String) {
        if (textTypingStatus.isVisible != visible) {
            textTypingStatus.isVisible = visible
        }
        if (textTypingStatus.text?.toString() != text) {
            textTypingStatus.text = text
        }
    }
}
