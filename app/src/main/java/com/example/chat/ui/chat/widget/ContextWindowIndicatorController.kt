package com.example.chat.ui.chat.widget

import android.annotation.SuppressLint
import android.view.View
import android.widget.TextView

/**
 * ChatActivity 上下文窗口信息条渲染委托。
 *
 * 简洁风格：
 * - 左侧显示模型，右侧显示上下文窗口
 * - 颜色根据占用率变化
 */
class ContextWindowIndicatorController(
    private val infoBar: View,
    private val textInfo: TextView
) {

    private lateinit var textModelInfo: TextView

    constructor(
        infoBar: View,
        textInfo: TextView,
        textModelInfo: TextView
    ) : this(infoBar, textInfo) {
        this.textModelInfo = textModelInfo
    }

    /**
     * 刷新上下文窗口信息条
     */
    @SuppressLint("SetTextI18n")
    fun update(contextWindow: Int, modelId: String?, tokensUsed: Int) {
        if (contextWindow > 0) {
            infoBar.visibility = View.VISIBLE

            // 左侧：模型信息
            val modelShort = if (!modelId.isNullOrBlank()) getModelShortName(modelId) else "未知"
            if (::textModelInfo.isInitialized) {
                textModelInfo.text = "模型: $modelShort"
            }

            // 右侧：上下文窗口
            val windowText = formatWindowInfo(contextWindow, tokensUsed)
            textInfo.text = windowText

            // 根据占用率设置颜色
            val percent = if (tokensUsed > 0) tokensUsed.toFloat() / contextWindow.toFloat() else 0f
            val color = getPercentColor(percent)
            textInfo.setTextColor(color)
            if (::textModelInfo.isInitialized) {
                textModelInfo.setTextColor(0xFF8A8A8A.toInt()) // 灰色
            }
        } else {
            infoBar.visibility = View.GONE
        }
    }

    /**
     * 格式化上下文窗口显示文本
     *
     * 示例：
     * - 上下文窗口: 128K
     * - 上下文窗口: 23K/128K（18%）
     */
    @SuppressLint("DefaultLocale")
    private fun formatWindowInfo(contextWindow: Int, tokensUsed: Int): String {
        val totalSize = formatTokenCount(contextWindow)

        if (tokensUsed <= 0) {
            return "上下文窗口: $totalSize"
        }

        val usedSize = formatTokenCount(tokensUsed)
        val percentF = (tokensUsed * 100f / contextWindow).coerceIn(0f, 100f)
        val percentStr = if (percentF > 0f && percentF < 1f) {
            String.format("%.1f%%", percentF)
        } else {
            "${percentF.toInt()}%"
        }

        return "上下文窗口: $usedSize/$totalSize（$percentStr）"
    }

    /**
     * 获取模型显示名称
     */
    private fun getModelShortName(modelId: String): String {
        return when {
            modelId.startsWith("claude-") -> modelId.removePrefix("claude-")
            modelId.startsWith("deepseek-") -> modelId.removePrefix("deepseek-")
            modelId.startsWith("qwen-") -> modelId.removePrefix("qwen-")
            else -> modelId
        }
    }

    /**
     * 格式化 token 数为可读字符串
     */
    private fun formatTokenCount(tokens: Int): String = when {
        tokens >= 1_000_000 -> "${tokens / 1_000_000}M"
        tokens >= 1_000 -> "${tokens / 1_000}K"
        else -> "$tokens"
    }

    /**
     * 根据占用率返回文字颜色
     */
    private fun getPercentColor(percent: Float): Int {
        return when {
            percent >= 0.8f -> 0xFFC79B9B.toInt() // 柔红
            percent >= 0.5f -> 0xFFC4A484.toInt() // 暖杏
            else -> 0xFF6B7A62.toInt()             // 深绿
        }
    }
}