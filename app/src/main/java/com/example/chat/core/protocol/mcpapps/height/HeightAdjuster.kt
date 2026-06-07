package com.example.chat.core.protocol.mcpapps.height

import android.util.Log
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout

/**
 * WebView 高度调整器
 *
 * 职责：
 * - 中位数稳定检测 + 防抖 + 振荡检测（A→B→A 模式锁定）
 * - 每个 WebView 独立维护状态（按 webViewId 隔离）
 * - 支持暂停/恢复（用于悬浮窗还原场景）
 *
 * 振荡场景：WebView 在两个高度值之间来回切换（如 1057→620→1057→620...）
 * 原因：WebView 内容高度依赖于容器高度——设为大值后内容收缩上报小值，
 *       设为小值后内容展开上报大值，形成反馈循环。
 *
 * 改进检测方法：
 * 1. 记录最近 N 次上报值，计算中位数
 * 2. 连续 M 次接近中位数，判定为稳定
 * 3. 检测 A→B→A 模式，锁定到较大值
 * 4. 防抖：短时间内重复上报忽略
 */
class HeightAdjuster(
    private val isFullscreenWebView: (WebView) -> Boolean = { false }
) {
    companion object {
        private const val TAG = "HeightAdjuster"
        private const val HEIGHT_DEBOUNCE_MS = 100L       // 防抖间隔（毫秒）
        private const val STABLE_THRESHOLD = 3            // 稳定检测阈值：连续 N 次接近中位数
        private const val MIN_CHANGE_THRESHOLD = 50       // 最小变化阈值（像素）
        private const val RECENT_HEIGHTS_MAX = 5          // 历史高度保留数量
    }

    private data class HeightState(
        val recentHeights: ArrayDeque<Int> = ArrayDeque(RECENT_HEIGHTS_MAX),
        val stableHeight: Int? = null,       // 稳定高度（中位数）
        val stableCount: Int = 0,            // 稳定计数
        val lockedHeight: Int? = null,       // 振荡锁定高度（null=未锁定）
        val lastReportTime: Long = 0         // 上次上报时间（防抖）
    ) {
        val prevReport: Int? get() = if (recentHeights.size >= 3) recentHeights[recentHeights.size - 3] else null
        val lastReport: Int? get() = if (recentHeights.size >= 2) recentHeights[recentHeights.size - 2] else null
    }

    // 每个 WebView 的高度调整状态（只在主线程访问，无需同步）
    private val heightStates = mutableMapOf<String, HeightState>()

    /**
     * 暂停高度调整的 WebView 集合
     * 用于还原场景：稳定检测期间不允许 adjustWebViewHeight 修改 layoutParams，
     * 否则布局变化会导致 center_vertical gravity 重新计算 Y，稳定检测永远无法通过
     */
    private val pausedWebViews = mutableSetOf<WebView>()

    /**
     * 调整 WebView 高度以适应内容（中位数稳定检测 + 防抖 + 振荡检测）
     *
     * @param webView 目标 WebView
     * @param webViewId WebView 唯一标识符
     * @param contentHeight 报告的内容高度
     */
    fun adjust(webView: WebView, webViewId: String, contentHeight: Int) {
        if (contentHeight <= 0) return

        // 还原场景稳定检测期间，暂停高度调整
        if (pausedWebViews.contains(webView)) {
            Log.d(TAG, "adjust: paused for restore stability check, webViewId=$webViewId")
            return
        }

        // 全屏模式不调整高度
        if (isFullscreenWebView(webView)) {
            Log.d(TAG, "adjust: skipped for fullscreen WebView $webViewId")
            return
        }

        fun doAdjust() {
            if (webView.width <= 0) {
                webView.post { doAdjust() }
                return
            }

            val currentHeight = webView.layoutParams.height
            val now = System.currentTimeMillis()

            // 获取或创建状态
            var state = heightStates.getOrPut(webViewId) { HeightState() }

            // 防抖：短时间内重复上报忽略
            if (now - state.lastReportTime < HEIGHT_DEBOUNCE_MS) {
                Log.d(TAG, "adjust: debounced, interval=${now - state.lastReportTime}ms")
                return
            }

            // 添加到历史（限制最多 RECENT_HEIGHTS_MAX 个）
            state.recentHeights.addLast(contentHeight)
            if (state.recentHeights.size > RECENT_HEIGHTS_MAX) {
                state.recentHeights.removeFirst()
            }

            // 计算中位数
            val medianHeight = if (state.recentHeights.size >= 3) {
                state.recentHeights.sorted()[state.recentHeights.size / 2]
            } else {
                contentHeight
            }

            // 检查是否稳定（当前值接近中位数）
            val isStable = state.recentHeights.count {
                kotlin.math.abs(it - medianHeight) < MIN_CHANGE_THRESHOLD
            } >= STABLE_THRESHOLD

            // 容差计算
            val tolerance = if (currentHeight > 0) {
                (currentHeight * 0.1).toInt().coerceAtLeast(MIN_CHANGE_THRESHOLD)
            } else {
                MIN_CHANGE_THRESHOLD
            }

            // 与当前高度接近，无需调整
            if (currentHeight > 0 && kotlin.math.abs(currentHeight - contentHeight) < tolerance) {
                heightStates[webViewId] = state.copy(lastReportTime = now)
                return
            }

            // 只扩展，不收缩
            if (currentHeight == FrameLayout.LayoutParams.MATCH_PARENT) {
                val containerHeight = (webView.parent as? FrameLayout)?.height ?: 0
                if (containerHeight > 0 && contentHeight < containerHeight) {
                    Log.d(TAG, "adjust: content ($contentHeight) smaller than container ($containerHeight), keeping MATCH_PARENT")
                    heightStates[webViewId] = state.copy(lastReportTime = now)
                    return
                }
            } else if (currentHeight > 0 && contentHeight < currentHeight) {
                Log.d(TAG, "adjust: content ($contentHeight) smaller than current ($currentHeight), not shrinking")
                heightStates[webViewId] = state.copy(lastReportTime = now)
                return
            }

            // 检查是否已锁定
            val locked = state.lockedHeight
            if (locked != null) {
                if (kotlin.math.abs(contentHeight - locked) < tolerance) {
                    heightStates[webViewId] = state.copy(lastReportTime = now)
                    return
                }
                // 差异大，解锁
                Log.d(TAG, "adjust: unlocking from $locked, new report=$contentHeight")
                state = HeightState(
                    recentHeights = ArrayDeque(listOf(contentHeight)),
                    lastReportTime = now
                )
                heightStates[webViewId] = state
            } else {
                // 振荡检测：A→B→A 模式
                val prev = state.prevReport
                val last = state.lastReport
                if (prev != null && last != null && prev != last && contentHeight == prev) {
                    val maxHeight = maxOf(prev, last)
                    Log.d(TAG, "adjust: oscillation detected! $prev→$last→$contentHeight, locking to $maxHeight")
                    heightStates[webViewId] = state.copy(lockedHeight = maxHeight, lastReportTime = now)

                    if (currentHeight != maxHeight) {
                        webView.layoutParams = webView.layoutParams.apply { height = maxHeight }
                    }
                    return
                }

                // 更新状态
                state = if (isStable) {
                    state.copy(
                        stableHeight = medianHeight,
                        stableCount = state.stableCount + 1,
                        lastReportTime = now
                    )
                } else {
                    state.copy(lastReportTime = now)
                }
                heightStates[webViewId] = state
            }

            // 计算最终高度
            val finalHeight = when {
                state.lockedHeight != null -> state.lockedHeight!!
                isStable -> medianHeight
                else -> contentHeight
            }

            webView.layoutParams = webView.layoutParams.apply { height = finalHeight }
            Log.d(TAG, "adjust: contentH=$contentHeight, finalH=$finalHeight, stable=$isStable, median=$medianHeight")
        }

        webView.post { doAdjust() }
    }

    /**
     * 重置指定 WebView 的高度调整状态
     * 用于悬浮窗还原等场景：WebView 从不同尺寸的容器移回时，
     * 之前的高度上报历史（含振荡锁定值）已失效，需要清空让振荡检测器重新学习
     */
    fun reset(webViewId: String) {
        heightStates.remove(webViewId)
        Log.d(TAG, "reset: height state removed for $webViewId")
    }

    /**
     * 暂停指定 WebView 的高度调整
     * 用于还原场景：稳定检测期间不允许 adjust 修改 layoutParams
     */
    fun pause(webView: WebView) {
        pausedWebViews.add(webView)
    }

    /**
     * 恢复指定 WebView 的高度调整
     * 稳定检测完成后调用，调用方需自行 reset 状态
     */
    fun resume(webView: WebView) {
        pausedWebViews.remove(webView)
    }
}
