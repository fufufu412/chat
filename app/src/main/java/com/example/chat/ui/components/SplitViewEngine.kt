package com.example.chat.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.example.chat.R
import com.example.chat.ui.chat.adapter.MCPAppMessageViewHolder

/**
 * 分屏引擎核心类（手机端上下分屏版）
 *
 * 分屏面板在**上方**，聊天消息+输入框在**下方**，符合手机使用习惯。
 *
 * 设计：
 * - 1 面板：分屏面板占上 50%，聊天占下 50%
 * - 2 面板：分屏区域左右分 2 列
 * - 3 面板：分屏区域上 1 大 + 下 2 小
 * - 4 面板：分屏区域 2×2 网格
 * - 中间一条横向聊天分割线，可拖拽调整上下比例
 * - 整个聊天 LinearLayout 被下移（topMargin + 减小高度），
 *   确保输入框在屏幕底部、始终可见
 */
class SplitViewEngine private constructor() {

    companion object {
        private const val TAG = "SplitViewEngine"
        private const val MAX_PANES = 4
        private const val DEFAULT_PANE_RATIO = 0.5f  // 分屏区域默认占 50%
        private const val MIN_PANE_RATIO = 0.3f
        private const val MAX_PANE_RATIO = 0.7f

        // 动画时长
        private const val CHAT_ANIM_DURATION = 280L
        private const val PANE_ENTER_DURATION = 320L
        private const val PANE_EXIT_DURATION = 240L

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: SplitViewEngine? = null

        fun getInstance(): SplitViewEngine {
            return instance ?: synchronized(this) {
                instance ?: SplitViewEngine().also { instance = it }
            }
        }
    }

    class SplitEntry(
        val pane: SplitPane,
        var viewHolder: MCPAppMessageViewHolder,
        val appName: String
    )

    private val splitEntries = mutableMapOf<String, SplitEntry>()
    private val paneOrder = mutableListOf<String>()

    private var rootView: ViewGroup? = null
    private var splitContainer: SplitViewContainer? = null
    /**
     * rootContainer 内的主 LinearLayout（包含 topBar + messagesContainer + inputArea）
     * 分屏时给它设置 topMargin（下移）+ 减小高度，留出上方空间给分屏面板
     */
    private var chatLinearLayout: LinearLayout? = null
    /** topBar 高度 = messagesContainer.top = 分屏面板起始 Y */
    private var chatContentTopY: Int = 0
    /** 分屏面板占屏比例 */
    private var paneRatio: Float = DEFAULT_PANE_RATIO
    /** 屏幕可用高度 */
    private var screenHeight: Int = 0

    /** 分屏面板底部 Y（也是分割线 Y 坐标） */
    private var paneBottomPx: Int = 0

    /** 系统状态栏高度（某些 EMUI 设备 rootContainer 可能延伸到状态栏后方） */
    private var systemStatusBarHeight: Int = 0
    /** 顶部栏（分屏时隐藏） */
    private var chatTopBar: View? = null
    private var chatOffsetAnimator: ValueAnimator? = null
    /** 聊天 LinearLayout 原始 topMargin（用于还原） */
    private var originalTopMargin: Int = 0
    /** 聊天 LinearLayout 原始 height（用于还原） */
    private var originalHeight: Int = FrameLayout.LayoutParams.MATCH_PARENT

    private fun getStatusBarHeight(activity: Activity): Int {
        val resourceId = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) activity.resources.getDimensionPixelSize(resourceId) else 0
    }

    // ---- 公开 API ----

    fun attachToRoot(activity: Activity) {
        val rootContainer = activity.findViewById<ViewGroup>(R.id.rootContainer)
        rootView = rootContainer
        screenHeight = rootContainer?.height?.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.heightPixels
        systemStatusBarHeight = getStatusBarHeight(activity)

        val result = findChatComponents(rootView)
        chatLinearLayout = result.linearLayout
        chatContentTopY = result.topInset
        chatTopBar = result.topBarView
        Log.d(TAG, "attachToRoot: linearLayout=${chatLinearLayout != null}, topInset=$chatContentTopY, screenHeight=$screenHeight, sbHeight=$systemStatusBarHeight")

        // 监听 layout 完成
        rootContainer?.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                if (v.height > 0 && v.height != screenHeight) {
                    screenHeight = v.height
                    val r = findChatComponents(rootView)
                    chatLinearLayout = r.linearLayout
                    chatContentTopY = r.topInset
                    chatTopBar = r.topBarView
                }
            }
        })
    }

    fun isSplitView(messageId: String): Boolean = splitEntries.containsKey(messageId)

    fun getPaneCount(): Int = paneOrder.size

    fun updateViewHolder(messageId: String, viewHolder: MCPAppMessageViewHolder) {
        splitEntries[messageId]?.viewHolder = viewHolder
    }

    fun addSplitPane(
        messageId: String,
        webView: WebView,
        appName: String,
        viewHolder: MCPAppMessageViewHolder
    ): Boolean {
        if (splitEntries.containsKey(messageId)) {
            Log.w(TAG, "Already in split view: $messageId")
            return false
        }
        if (paneOrder.size >= MAX_PANES) {
            Log.w(TAG, "Split view max panes reached ($MAX_PANES)")
            return false
        }
        val root = rootView ?: return false

        if (root.height == 0) {
            root.post { addSplitPaneInternal(messageId, webView, appName, viewHolder) }
            return true
        }
        return addSplitPaneInternal(messageId, webView, appName, viewHolder)
    }

    private fun addSplitPaneInternal(
        messageId: String,
        webView: WebView,
        appName: String,
        viewHolder: MCPAppMessageViewHolder
    ): Boolean {
        val root = rootView ?: return false

        if (root.height > 0 && root.height != screenHeight) screenHeight = root.height
        val result = findChatComponents(root)
        chatLinearLayout = result.linearLayout
        chatContentTopY = result.topInset
        chatTopBar = result.topBarView
        Log.d(TAG, "addSplitPaneInternal: screenHeight=$screenHeight, chatContentTopY=$chatContentTopY")

        // 分屏时隐藏顶部栏
        chatTopBar?.visibility = View.GONE

        // 提前捕获 WebView 在消息气泡中的原始位置
        //（此时 WebView 还在 ViewHolder 的 webViewContainer 中，位置有效）
        val originalLoc = intArrayOf(0, 0)
        webView.getLocationInWindow(originalLoc)
        val origW = webView.width
        val origH = webView.height

        ensureSplitContainer(root)

        val pane = SplitPane(root.context, appName, messageId).apply {
            onRestore = { id -> restoreFromSplit(id) }
            onClose = { id -> closeSplit(id) }
        }

        splitEntries[messageId] = SplitEntry(pane, viewHolder, appName)
        paneOrder.add(messageId)

        splitContainer!!.addPane(pane)

        // 延后 2 帧后执行 hero 动画（等待 splitContainer layout 完成）
        pane.post {
            pane.post {
                pane.attachWebView(webView)
                webView.requestLayout()
                // 英雄动画：从原始消息气泡位置放大/移动到分屏面板
                pane.playHeroEnterAnimation(webView, originalLoc, origW, origH)
            }
        }

        // 核心：动画化聊天 LinearLayout 的 topMargin + height
        // 让 LinearLayout 下移到 paneBottom 之下，留出上方空间给分屏面板
        animateChatOffset(getPaneBottom(), CHAT_ANIM_DURATION)

        return true
    }

    fun restoreFromSplit(messageId: String) {
        val entry = splitEntries.remove(messageId) ?: return
        paneOrder.remove(messageId)

        playPaneExitAnimation(entry.pane) {
            val webView = entry.pane.detachWebView()
            splitContainer?.removePane(entry.pane)

            if (paneOrder.isEmpty()) {
                // 最后一个面板退出：恢复顶部栏 + LinearLayout（topMargin=0, height=MATCH_PARENT）
                chatTopBar?.visibility = View.VISIBLE
                animateChatOffset(0, CHAT_ANIM_DURATION) {
                    removeSplitContainer()
                }
            }

            if (webView != null) {
                entry.viewHolder.onWebViewRestored(webView)
            }
        }
    }

    fun closeSplit(messageId: String) { restoreFromSplit(messageId) }

    fun onActivityDestroy() {
        cancelAllAnimations()
        val ids = paneOrder.toList()
        for (id in ids) {
            val entry = splitEntries.remove(id) ?: continue
            paneOrder.remove(id)
            val webView = entry.pane.detachWebView()
            splitContainer?.removePane(entry.pane)
            if (webView != null) entry.viewHolder.onWebViewRestored(webView)
        }
        restoreChatLayoutImmediate()
        removeSplitContainerImmediate()
        rootView = null
        chatLinearLayout = null
    }

    fun getSplitWebView(messageId: String): WebView? =
        splitEntries[messageId]?.pane?.currentWebView

    fun getSplitWebViewReferences(): Set<WebView> =
        splitEntries.values.mapNotNull { it.pane.currentWebView }.toSet()

    fun getPaneRatio(): Float = paneRatio

    /** 拖拽聊天分割线时调用 */
    fun setPaneRatio(ratio: Float) {
        paneRatio = ratio.coerceIn(MIN_PANE_RATIO, MAX_PANE_RATIO)
        applyChatLayout()  // 实时跟随，无动画
    }

    /** 分屏面板底部 Y 坐标（从屏幕顶部 Y=0 开始算） */
    fun getPaneBottom(): Int {
        return (screenHeight * paneRatio).toInt()
    }

    // ---- 动画 ----

    private fun playPaneExitAnimation(pane: SplitPane, onEnd: () -> Unit) {
        pane.animate()
            .translationY(-pane.height.toFloat())
            .alpha(0f)
            .setDuration(PANE_EXIT_DURATION)
            .setInterpolator(AccelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pane.translationY = 0f
                    pane.alpha = 1f
                    pane.animate().setListener(null)
                    onEnd()
                }
            })
            .start()
    }

    /**
     * 动画化聊天 LinearLayout 的下移距离（topMargin）
     * @param targetPaneBottom 目标 paneBottom 值（0=完全还原）
     */
    private fun animateChatOffset(targetPaneBottom: Int, duration: Long, onEnd: (() -> Unit)? = null) {
        val layout = chatLinearLayout ?: run { onEnd?.invoke(); return }
        val currentBottom = paneBottomPx.takeIf { it > 0 } ?: chatContentTopY
        val safeTarget = targetPaneBottom.coerceAtLeast(0)

        // 特殊情况：还原到 0——直接恢复原始状态，不做动画
        if (safeTarget == 0) {
            restoreChatLayoutDirect()
            paneBottomPx = 0
            chatOffsetAnimator = null
            splitContainer?.updateChatOffset(0, requestLayoutOnChange = false)
            splitContainer?.requestLayout()
            splitContainer?.updateContentTopY(chatContentTopY)
            onEnd?.invoke()
            return
        }

        chatOffsetAnimator?.cancel()

        val animator = ValueAnimator.ofInt(currentBottom, safeTarget).apply {
            this.duration = duration
            this.interpolator = if (safeTarget > currentBottom) {
                DecelerateInterpolator(1.2f)
            } else {
                AccelerateInterpolator(1.2f)
            }
            addUpdateListener { anim ->
                val bottom = (anim.animatedValue as Int).coerceAtLeast(0)
                paneBottomPx = bottom
                applyPaneBottom(bottom)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    chatOffsetAnimator = null
                    onEnd?.invoke()
                }
            })
        }
        chatOffsetAnimator = animator
        animator.start()
    }

    /** 立即应用 paneBottom（拖拽时实时跟随） */
    private fun applyChatLayout() {
        paneBottomPx = getPaneBottom()
        applyPaneBottom(paneBottomPx)
    }

    /** 设置 LinearLayout topMargin + height，同步 splitContainer 的 chatOffset */
    private fun applyPaneBottom(bottom: Int) {
        val layout = chatLinearLayout ?: return
        val divider = 4 * layout.resources.displayMetrics.density  // dividerThickness
        val dp4 = divider.toInt()
        val topMargin = bottom + dp4  // LinearLayout 从分割线下方开始
        val height = (screenHeight - topMargin).coerceAtLeast(0)

        val lp = layout.layoutParams
        if (lp is FrameLayout.LayoutParams) {
            lp.topMargin = topMargin
            lp.height = height.coerceAtLeast(0)
            layout.layoutParams = lp
        } else if (lp != null) {
            lp.height = height.coerceAtLeast(0)
            layout.layoutParams = lp
        }

        // 同步更新分屏容器：chatOffset = paneBottom（分割线位置）
        splitContainer?.updateChatOffset(bottom, requestLayoutOnChange = false)
        splitContainer?.updateContentTopY(chatContentTopY)
        splitContainer?.requestLayout()
    }

    /** 直接恢复 LinearLayout 到原始状态（topMargin=0, height=MATCH_PARENT） */
    private fun restoreChatLayoutDirect() {
        val layout = chatLinearLayout ?: return
        val lp = layout.layoutParams
        if (lp is FrameLayout.LayoutParams) {
            lp.topMargin = 0
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
            layout.layoutParams = lp
        } else if (lp != null) {
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
            layout.layoutParams = lp
        }
    }

    private fun restoreChatLayoutImmediate() {
        restoreChatLayoutDirect()
        paneRatio = DEFAULT_PANE_RATIO
        paneBottomPx = 0
    }

    private fun cancelAllAnimations() {
        chatOffsetAnimator?.cancel()
        chatOffsetAnimator = null
        splitEntries.values.forEach { it.pane.animate().cancel() }
        splitContainer?.animate()?.cancel()
    }

    // ---- 容器管理 ----

    private data class ChatComponents(
        val linearLayout: LinearLayout?,
        val topInset: Int,  // messagesContainer.top = topBar 高度
        val topBarView: View?
    )

    private fun findChatComponents(root: ViewGroup?): ChatComponents {
        if (root == null) return ChatComponents(null, 0, null)
        val rootContainer = root.findViewById<ViewGroup>(R.id.rootContainer) ?: return ChatComponents(null, 0, null)
        var linearLayout: LinearLayout? = null
        var topInset = 0
        var topBarView: View? = null

        // 查找 LinearLayout（第一个垂直的 LinearLayout）和 messagesContainer
        for (i in 0 until rootContainer.childCount) {
            val child = rootContainer.getChildAt(i)
            if (child is LinearLayout && child.orientation == LinearLayout.VERTICAL) {
                linearLayout = child
                topBarView = child.findViewById(R.id.topBar)
                val msgs = child.findViewById<ViewGroup>(R.id.messagesContainer)
                topInset = msgs?.top?.takeIf { it > 0 } ?: 0
                break
            }
        }

        return ChatComponents(linearLayout, topInset, topBarView)
    }

    private fun ensureSplitContainer(root: ViewGroup) {
        if (splitContainer == null) {
            splitContainer = SplitViewContainer(root.context).apply {
                id = R.id.split_view_container
                alpha = 1f
                updateContentTopY(chatContentTopY)
                onChatDividerDrag = { dy ->
                    val newRatio = paneRatio + dy.toFloat() / screenHeight
                    setPaneRatio(newRatio)
                }
            }
            root.addView(splitContainer, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            // 传入状态栏高度（用于让 WebView 避开系统任务栏）
            splitContainer!!.updateSystemStatusBarHeight(systemStatusBarHeight)
        }
    }

    private fun removeSplitContainer() {
        splitContainer?.let { container ->
            container.animate()
                .alpha(0f)
                .setDuration(CHAT_ANIM_DURATION)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        (container.parent as? ViewGroup)?.removeView(container)
                    }
                })
                .start()
        }
        splitContainer = null
    }

    private fun removeSplitContainerImmediate() {
        splitContainer?.let {
            it.animate().cancel()
            (it.parent as? ViewGroup)?.removeView(it)
        }
        splitContainer = null
    }
}