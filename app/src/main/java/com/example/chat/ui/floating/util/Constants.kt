package com.example.chat.ui.floating.util

/**
 * 悬浮窗模块常量
 */
object Constants {
    /** 悬浮窗顶部留出的状态栏空间 (dp) */
    const val STATUS_BAR_OFFSET_DP = 48

    /** 最小化视图默认右边距 (dp) */
    const val MINIMIZED_DEFAULT_RIGHT_MARGIN_DP = 80

    /** 最小化视图默认垂直偏移 (dp) */
    const val MINIMIZED_DEFAULT_VERTICAL_OFFSET_DP = 32

    /** 拖拽判定阈值 (px) */
    const val DRAG_THRESHOLD_PX = 10

    /** 点击判定阈值 (px) — 用于区分点击和拖拽 */
    const val TAP_THRESHOLD_PX = 15

    /** 悬浮窗最大宽度占屏幕比例 */
    const val MAX_WIDTH_RATIO = 0.95f

    /** 悬浮窗默认高度占屏幕比例 */
    const val DEFAULT_HEIGHT_RATIO = 0.5f

    /** 悬浮窗最小宽度 (dp) */
    const val MIN_WIDTH_DP = 200

    /** 悬浮窗最小高度 (dp) */
    const val MIN_HEIGHT_DP = 250

    /** 悬浮窗最大高度占屏幕比例 */
    const val MAX_HEIGHT_RATIO = 0.85f

    /** 侧边栏宽度 (dp) */
    const val SIDEBAR_WIDTH_DP = 140

    /** 侧边栏摘要最大字符数 */
    const val SIDEBAR_SUMMARY_MAX_LENGTH = 20

    /** 截屏延迟 (ms) */
    const val SCREENSHOT_DELAY_MS = 100L
}
