package com.example.chat.ui.chat.message

import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.ui.chat.AutoScrollController
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.ScrollStateManager
import com.example.chat.ui.chat.adapter.ChatMessageAdapter
import com.example.chat.ui.chat.adapter.TypingMessageViewHolder
import java.io.File

/**
 * 消息列表控制器
 *
 * 单一职责：负责消息列表（RecyclerView）的滚动行为、typing 过渡、列表提交、头像更新。
 *
 * 职责范围：
 * - 构造 ScrollStateManager + AutoScrollController 并绑定 RecyclerView
 * - 注册 AdapterDataObserver 驱动自动滚动
 * - 绑定新消息 Badge 的显示/点击
 * - 提交 display messages（处理首次加载标记 + typing 结束淡出过渡）
 * - typing 状态过渡：itemAnimator 切换 + typing 淡出
 * - 流式更新通知 AutoScrollController
 * - 头像路径变更通知（用户/角色）
 * - onResume 时的用户头像刷新
 *
 * 不负责：
 * - Adapter 本身的构造（需要 viewModel 依赖，保留在 Activity）
 * - 灵动岛悬浮窗状态（涉及跨 Activity 状态，由 Activity 的 islandStateListener 处理）
 *
 * 通信约定：通过 [onTypingStarted] 回调通知 Activity typing 刚开始，由 Activity 持有
 * floatingLiveIslandManager 同步状态到内嵌卡片。
 */
class MessageListController(
    private val recyclerView: RecyclerView,
    private val adapter: ChatMessageAdapter,
    private val badgeContainer: View,
    private val badgeText: TextView,
    private val lifecycleScope: LifecycleCoroutineScope,
    /**
     * typing 刚开始时回调，Activity 用来同步灵动岛状态到内嵌卡片。
     */
    var onTypingStarted: (() -> Unit)? = null
) {
    private var scrollStateManager: ScrollStateManager? = null
    private var autoScrollController: AutoScrollController? = null

    /** 首次加载标记：首次提交后自动滚到底部 */
    private var isFirstMessagesLoad = true

    /** 上一次 typing 状态（用于检测 typing 刚结束/刚开始的过渡） */
    private var wasTyping = false

    /**
     * 只启用移动动画的 ItemAnimator
     *
     * typing 不可见时使用：禁用 add/remove 动画，保留 move 动画，
     * 让 item 位置变化平滑过渡而非瞬间跳位
     */
    private val moveOnlyItemAnimator = object : DefaultItemAnimator() {
        override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
            dispatchAddFinished(holder)
            return false
        }
        override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
            dispatchRemoveFinished(holder)
            return false
        }
        override fun animateMove(
            holder: RecyclerView.ViewHolder,
            fromX: Int, fromY: Int, toX: Int, toY: Int
        ): Boolean {
            // 不做 move 动画：typing 结束瞬间若内存与数据库顺序不一致，
            // RecyclerView 会触发 move 动画让 item 在屏幕上滑动到新位置。
            // 直接 dispatchMoveFinished 让其立即跳到目标位置，避免任何视觉上的"乱跳"。
            dispatchMoveFinished(holder)
            return false
        }
        override fun getMoveDuration(): Long = 200L
    }

    /**
     * 禁用所有动画的 ItemAnimator
     *
     * typing 可见时使用：配合自定义缩放淡出动画，
     * 避免 RecyclerView 的 move 动画与缩放淡出叠加产生位移感
     */
    private val noItemAnimator = object : DefaultItemAnimator() {
        override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
            dispatchAddFinished(holder)
            return false
        }
        override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
            dispatchRemoveFinished(holder)
            return false
        }
        override fun getMoveDuration(): Long = 0L
        override fun getChangeDuration(): Long = 0L
        init {
            setSupportsChangeAnimations(false)
        }
    }

    /**
     * 构造 ScrollStateManager + AutoScrollController + 注册 AdapterDataObserver + 绑定 Badge 点击
     */
    fun setupScrollBehavior() {
        val ssm = ScrollStateManager(recyclerView)
        val asc = AutoScrollController(
            recyclerView = recyclerView,
            scrollStateManager = ssm,
            onNewMessageWhileAway = { count ->
                // 显示新消息提示 Badge
                badgeContainer.isVisible = true
                badgeText.text = "$count 条新消息"
            }
        )
        scrollStateManager = ssm
        autoScrollController = asc

        // 注册 AdapterDataObserver：检测新消息插入，驱动自动滚动
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                // MCP App 卡片比较特殊：通常在 LLM 思考阶段就创建（先于最终回复），
                // 此时如果用户不在底部，会被 badge 提示但用户可能不会注意到。
                // 修复：检测新插入项中是否包含 MCP_APP 类型卡片，
                //       如果是则**强制**滚动到底部，让用户看到"工具调用即显示"的效果。
                val hasMcpApp = run {
                    val endIndex = (positionStart + itemCount).coerceAtMost(adapter.itemCount)
                    for (i in positionStart until endIndex) {
                        val type = runCatching { adapter.getItemViewType(i) }.getOrNull()
                        if (type == 8 /* VIEW_TYPE_MCP_APP = 8 */) return@run true
                    }
                    false
                }
                if (hasMcpApp) {
                    asc.scrollToBottom()
                } else {
                    asc.onItemsInserted(positionStart, itemCount)
                }
            }
        })

        // 新消息 Badge 点击 → 滚动到底部
        badgeContainer.setOnClickListener {
            asc.onScrollToBottomRequested()
            badgeContainer.isVisible = false
        }

        // 用户滚回底部时自动隐藏 Badge
        ssm.onUserReturnBottom = {
            badgeContainer.isVisible = false
        }
    }

    /**
     * 提交 display messages（处理 typing 结束过渡 + 首次加载标记）
     *
     * typing 状态由 [isTyping] 参数传入，由 controller 自行判断 typingJustEnded
     * 决定走淡出分支还是普通提交分支。
     */
    fun submitMessages(messages: List<ChatUiMessage>, isTyping: Boolean) {
        // typing 在屏期间冻结 RecyclerView 的 add 动画
        if (isTyping && recyclerView.itemAnimator !== moveOnlyItemAnimator) {
            recyclerView.itemAnimator = moveOnlyItemAnimator
        }

        val typingJustEnded = wasTyping && !isTyping
        val typingJustStarted = !wasTyping && isTyping
        wasTyping = isTyping

        if (typingJustEnded) {
            val count = adapter.itemCount
            val lastPos = if (count > 0) count - 1 else -1
            val holder = if (lastPos >= 0) recyclerView.findViewHolderForAdapterPosition(lastPos) else null

            if (holder is TypingMessageViewHolder) {
                // typing 可见：弹出消失效果 + 禁用 RecyclerView 动画
                val itemAnimator = recyclerView.itemAnimator
                recyclerView.itemAnimator = noItemAnimator
                adapter.fadeOutTyping(recyclerView) {
                    submitListInternal(messages)
                    recyclerView.itemAnimator = itemAnimator
                }
            } else {
                // typing 不可见：保留 move 动画让位置平滑过渡，避免瞬间跳位卡顿
                val itemAnimator = recyclerView.itemAnimator
                recyclerView.itemAnimator = moveOnlyItemAnimator
                submitListInternal(messages)
                recyclerView.postDelayed({
                    recyclerView.itemAnimator = itemAnimator
                }, 260L)
            }
        } else {
            submitListInternal(messages)
        }

        // typing 刚开始时通知 Activity（延迟一帧，确保 ViewHolder 已绑定）
        if (typingJustStarted) {
            recyclerView.post {
                onTypingStarted?.invoke()
            }
        }
    }

    /**
     * 内部提交：处理首次加载标记
     */
    private fun submitListInternal(messages: List<ChatUiMessage>) {
        val asc = autoScrollController ?: return
        if (isFirstMessagesLoad && messages.isNotEmpty()) {
            adapter.submitList(messages) {
                asc.onInitialLoad()
                isFirstMessagesLoad = false
            }
            return
        }
        adapter.submitList(messages)
    }

    /**
     * 流式内容更新时通知 AutoScrollController（节流滚动）
     */
    fun onStreamingUpdate() {
        autoScrollController?.onStreamingUpdate()
    }

    /**
     * 头像路径变更：用户头像 / Bot 头像
     */
    fun onAvatarPathChanged(userAvatar: String?, botAvatar: String?) {
        userAvatar?.let { path ->
            val avatarFile = File(path)
            if (avatarFile.exists()) {
                adapter.setUserAvatarPath(path)
            }
        }
        botAvatar?.let { path ->
            val avatarFile = File(path)
            if (avatarFile.exists()) {
                adapter.setBotAvatarPath(path)
            }
        }
    }

    /**
     * onResume 时刷新用户头像（用户在设置页可能更换了头像）
     */
    fun onResumeRefresh(userAvatarPath: String?) {
        userAvatarPath?.let { path ->
            val avatarFile = File(path)
            if (avatarFile.exists()) {
                adapter.setUserAvatarPath(path)
            }
        }
    }

    /**
     * 提供 AutoScrollController 访问（用于外部协调，如键盘弹起时强制滚到底）
     */
    fun getAutoScrollController(): AutoScrollController? = autoScrollController
}
