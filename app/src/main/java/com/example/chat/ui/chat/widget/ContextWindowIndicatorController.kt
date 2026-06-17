package com.example.chat.ui.chat.widget

import android.view.View
import android.widget.TextView

/**
 * ChatActivity 上下文窗口（context window）信息条渲染委托。
 *
 * 单一职责：
 * - 根据 `contextWindow` 是否 > 0 切换 [infoBar] 的可见性。
 * - 把 `modelId` / `contextWindow` / `tokensUsed` 格式化后的文案设到 [textInfo]。
 * - 把 `tokensUsed / contextWindow` 的百分比设到 [ringView]，由 `ContextWindowRingView`
 *   内部决定颜色档位（绿/橙/红）。
 *
 * 本类不持有 Activity / ViewModel 引用，纯展示委托，行为与原 `formatModelInfo` /
 * `formatTokenCount` / `updateContextWindowProgressBar` 完全等价。
 */
class ContextWindowIndicatorController(
    private val infoBar: View,
    private val textInfo: TextView,
    private val ringView: ContextWindowRingView
) {

    /**
     * 刷新上下文窗口信息条 + 环形进度。
     *
     * - `contextWindow > 0`：显示 infoBar 并渲染文案 / 百分比。
     * - `contextWindow <= 0`：隐藏 infoBar（环形进度由 [ContextWindowRingView] 自身
     *   在 `update` 之外通过 `percent = 0f` 渲染，本方法不做额外处理以保持原行为）。
     */
    fun update(contextWindow: Int, modelId: String?, tokensUsed: Int) {
        if (contextWindow > 0) {
            infoBar.visibility = View.VISIBLE
            textInfo.text = formatModelInfo(
                modelId = modelId,
                contextWindow = contextWindow,
                tokensUsed = tokensUsed
            )
            ringView.visibility = View.VISIBLE
            ringView.percent = if (tokensUsed > 0) {
                tokensUsed.toFloat() / contextWindow.toFloat()
            } else {
                0f
            }
        } else {
            infoBar.visibility = View.GONE
            ringView.visibility = View.GONE
        }
    }

    /**
     * 格式化模型上下文窗口显示文本
     *
     * 示例：
     * - gpt-4o + 128000 + 0 -> "gpt-4o · 128K"
     * - gpt-4o + 128000 + 23000 -> "gpt-4o · 23K/128K (18%)"
     * - deepseek-chat + 1000000 + 800000 -> "deepseek-chat · 800K/1M (80%)"
     */
    private fun formatModelInfo(
        modelId: String?,
        contextWindow: Int,
        tokensUsed: Int = 0
    ): String {
        if (modelId.isNullOrBlank() || contextWindow <= 0) return ""
        val totalSize = formatTokenCount(contextWindow)
        if (tokensUsed <= 0) {
            return "$modelId · $totalSize"
        }
        val usedSize = formatTokenCount(tokensUsed)
        // 用浮点计算，避免大上下文窗口下整数除法直接截断为 0
        // 占比 < 1% 时保留一位小数（如 0.3%），否则显示整数
        val percentF = (tokensUsed * 100f / contextWindow).coerceIn(0f, 100f)
        val percentStr = if (percentF > 0f && percentF < 1f) {
            String.format("%.1f", percentF)
        } else {
            percentF.toInt().toString()
        }
        return "$modelId · $usedSize/$totalSize ($percentStr%)"
    }

    /**
     * 格式化 token 数为可读字符串
     */
    private fun formatTokenCount(tokens: Int): String = when {
        tokens >= 1_000_000 -> "%.1fM".format(tokens / 1_000_000.0)
            .removeSuffix(".0M") + "M"
        tokens >= 1_000 -> "${tokens / 1000}K"
        else -> "$tokens"
    }
}