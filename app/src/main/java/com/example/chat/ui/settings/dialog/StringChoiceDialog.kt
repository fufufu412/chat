package com.example.chat.ui.settings.dialog

import android.content.Context
import androidx.appcompat.app.AlertDialog

/**
 * 单选对话框(纯字符串列表,无图标)。
 *
 * P1 协议化重构:AgentArtifactHelper 等设置面板用此弹"工具输出模式"三选一。
 * 替代 [ModernDialogHelper] 暂未提供的 setSingleChoiceItems 入口。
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
     * 弹出单选对话框。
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

        val labels: Array<CharSequence> = if (descriptions == null) {
            options.map { it as CharSequence }.toTypedArray()
        } else {
            options.zip(descriptions).map { (opt, desc) -> "$opt — $desc" as CharSequence }
                .toTypedArray()
        }

        val safeIndex = currentIndex.coerceIn(0, options.size - 1)
        AlertDialog.Builder(context)
            .setTitle(title)
            .setSingleChoiceItems(labels, safeIndex) { dialog, which ->
                onSelected(which)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
