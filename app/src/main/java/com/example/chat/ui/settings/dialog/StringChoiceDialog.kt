package com.example.chat.ui.settings.dialog

import android.content.Context
import com.example.chat.ui.components.ModernDialogHelper

/**
 * 单选对话框(纯字符串列表,无图标)。
 *
 * P1 协议化重构:AgentArtifactHelper 等设置面板用此弹"工具输出模式"三选一。
 *
 * 视觉一致性:与 AgentBehaviorHelper 一样,走 [ModernDialogHelper] 的底部弹窗样式
 * (`Gravity.BOTTOM` + `ThemeOverlay_Chat_BottomSheet` + `DialogSlideAnimation`),
 * 而不是旧的 `AlertDialog` 居中弹窗。
 *
 * 使用示例:
 * ```
 * StringChoiceDialog.show(
 *     context = this,
 *     title = "工具输出模式",
 *     options = listOf("AUTO", "RAW", "STRUCTURED"),
 *     descriptions = listOf("智能...", "原始...", "协议化..."),
 *     currentIndex = 0
 * ) { idx ->
 *     // 用户选了 options[idx]
 * }
 * ```
 */
object StringChoiceDialog {

    /**
     * 弹出底部单选对话框。
     *
     * @param context Context
     * @param title 对话框标题
     * @param options 选项 key 列表(返回值通过索引访问)
     * @param descriptions 选项描述列表(可空;为 null 时只显示 options)
     * @param currentIndex 当前选中的索引
     * @param onSelected 用户选中时回调(返回索引)
     */
    fun show(
        context: Context,
        title: String,
        options: List<String>,
        descriptions: List<String>? = null,
        currentIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        require(options.isNotEmpty()) { "options must not be empty" }
        if (descriptions != null) require(descriptions.size == options.size) {
            "descriptions size must match options size"
        }

        val labels: Array<String> = if (descriptions == null) {
            options.toTypedArray()
        } else {
            options.zip(descriptions).map { (opt, desc) -> "$opt — $desc" }.toTypedArray()
        }

        val safeIndex = currentIndex.coerceIn(0, options.size - 1)
        ModernDialogHelper.showListDialog(
            context = context,
            title = title,
            items = labels,
            selectedIndex = safeIndex,
        ) { which ->
            onSelected(which)
        }
    }
}
