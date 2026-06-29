package com.example.chat.ui.chat.adapter

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.widget.TaskStateManager
import com.example.chat.ui.chat.widget.TerminalFloatingManager
import com.example.chat.ui.chat.widget.ThinkingStreamLog
import com.example.chat.ui.chat.widget.ToolCardRenderer
import com.example.chat.ui.chat.widget.TypingStreamStore
import java.io.File
import java.util.concurrent.Executors
import androidx.core.net.toUri

class TypingMessageViewHolder(
    private val binding: ItemMessageTypingBinding,
    private val streamStore: TypingStreamStore,
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.avatar)
        applyVideoRoundedClip()
        // 终端与左侧 loading 视频生命周期一致：typing 期间一直保持可见。
        // 覆盖 XML 默认的 gone，避免"暂无流式输入"（如授权弹窗阻塞 + 工具执行间隙）
        // 时把 terminalCard 置 GONE 引发"消失再出现"的视觉跳变。
        // 真正退场（typing 结束）由 clearTerminal() 负责，回收由 unbind() 负责。
        binding.terminalCard.visibility = View.VISIBLE
        // Apple 图标点击 = 切换悬浮状态
        binding.terminalAppleIcon.setOnClickListener { toggleFloating() }
        // 注：[forceRender]（含 showSkeleton）故意下移到 onViewAttachedToWindow，
        // 因为骨架条数由 applyAdaptiveSize 按屏幕宽度动态填充，必须先填条数再启动
        // shimmer 动画（否则动画启动时 childCount=0，没有任何 view 能接受动画）。
        // View 重新 attach 到窗口时自动恢复视频（含 Activity 前后台切换），
        // detach 时释放播放器，避免后台继续解码或 Surface 失效后黑屏。
        itemView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                // 必须先于 setupVideo：按当前屏宽重新计算视频 + 终端尺寸，并填充骨架条数，
                // 让 MediaPlayer 按新尺寸创建 SurfaceTexture，避免固定 dp 在平板上挤压变形。
                applyAdaptiveSize()
                setupVideo()
                // 基于 streamLog 状态同步 UI（title / skeleton / log / 悬浮窗）。
                // 由 forceRender 内部根据 snap 决定显示骨架还是日志，不会无条件重置为 Connecting。
                forceRender(preserveScroll = true)
            }
            override fun onViewDetachedFromWindow(v: View) {
                releasePlayer()
            }
        })
    }

    /** setupVideo 是否已注册监听器（防止 onAttachedToWindow + bind() 重复注册导致重建 Surface） */
    private var videoListenerRegistered = false

    /**
     * 给 thinkingVideo TextureView 注入 14dp 圆角 outline
     *
     * 与右侧 macOS 风格终端卡片（bg_terminal 圆角 12dp）形成统一视觉语言；
     * TextureView 不像 ImageView 自带 outline clip，必须显式打开 [View.clipToOutline]。
     */
    private fun applyVideoRoundedClip() {
        val radius = binding.root.resources.displayMetrics.density * VIDEO_CORNER_DP
        binding.thinkingVideo.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        binding.thinkingVideo.clipToOutline = true
    }

    /**
     * 按屏幕宽度动态计算视频 + 终端的尺寸，并动态填充骨架条数。
     *
     * 设计目标（响应用户"按屏宽自适应 + 视频 y 与终端 y 一样大"诉求）：
     * 1. 终端 = 屏宽 × 0.55 的正方形，clamp 到 [200dp, 440dp]，
     *    手机保留原始 200dp 视觉，平板扩展到 440dp。
     * 2. 视频高度严格 == 终端高度（底边齐平，"更加和谐"）。
     * 3. 视频宽度 = 视频高度 × 115/205，保持原始素材比例不变形。
     * 4. 骨架条数 = (终端高 - 标题栏) / (条高 + 间距)，最少 3 条。
     *
     * 各屏宽下的实际尺寸（推演）：
     * - 360dp 手机：终端 200×200dp，视频 112×200dp（接近原 115×205dp），骨架 7 条
     * - 800dp 平板：终端 440×440dp，视频 247×440dp，骨架 17 条
     * - 1280dp 折叠屏：终端 440×440dp（max 限），视频 247×440dp，骨架 17 条
     *
     * 必须先于 setupVideo() 调用，让 MediaPlayer 按新尺寸创建 SurfaceTexture。
     * attach 时调用一次即可：屏幕旋转由 Activity 重建触发新 ViewHolder；
     * 多窗口/折叠屏展开由 RecyclerView 重新 attach 触发本回调。
     */
    private fun applyAdaptiveSize() {
        val dm = binding.root.resources.displayMetrics
        val density = dm.density
        val screenWidthDp = dm.widthPixels / dm.density

        // 1. 终端正方形边长 = 屏宽 × 0.55，clamp 到 [200dp, 440dp]
        val terminalSizeDp = (screenWidthDp * TERMINAL_SIZE_PERCENT)
            .coerceIn(TERMINAL_MIN_DP, TERMINAL_MAX_DP)

        // 2. 视频高度 == 终端高度（底边齐平）；宽度按 115:205 反推
        val videoHeightDp = terminalSizeDp
        val videoWidthDp = videoHeightDp * VIDEO_WIDTH_DP / VIDEO_HEIGHT_DP

        // 3. 设置 LayoutParams
        val videoParams = binding.thinkingVideo.layoutParams as? ConstraintLayout.LayoutParams ?: return
        videoParams.width = (videoWidthDp * density).toInt()
        videoParams.height = (videoHeightDp * density).toInt()
        binding.thinkingVideo.layoutParams = videoParams

        val terminalParams = binding.terminalCard.layoutParams as? ConstraintLayout.LayoutParams ?: return
        terminalParams.width = (terminalSizeDp * density).toInt()
        terminalParams.height = (terminalSizeDp * density).toInt()
        binding.terminalCard.layoutParams = terminalParams

        // 4. 动态骨架条数（按终端实际尺寸填充）
        applySkeletonRows(terminalSizeDp)
    }

    /**
     * 按终端尺寸动态填充骨架条数，让骨架视觉密度在不同屏宽下保持适度。
     *
     * 条数 = max(SKELETON_MIN_ROWS, 终端高度 / SKELETON_ROW_PER_TERMINAL_DP)。
     * 60dp/row 是经验值：在 200dp 终端上 ≈ 3 条（与原始 layout 一致），
     * 在 440dp 终端上 ≈ 7 条（翻一倍以填补平板空洞，但仍稀疏）。
     * 每条宽度按终端宽度 × 不同比例（1.0 / 0.72 / 0.82 / ...）循环，
     * 模拟"流式输入内容参差不齐"的视觉节奏。
     */
    private fun applySkeletonRows(terminalSizeDp: Float) {
        val dm = binding.root.resources.displayMetrics
        val density = dm.density

        val rowCount = (terminalSizeDp / SKELETON_ROW_PER_TERMINAL_DP)
            .toInt()
            .coerceAtLeast(SKELETON_MIN_ROWS)

        val widthRatios = floatArrayOf(1.0f, 0.72f, 0.82f, 0.62f, 0.88f, 0.55f, 0.78f)
        val backgrounds = intArrayOf(
            R.drawable.skeleton_rounded_rect,
            R.drawable.skeleton_rounded_rect_sage,
            R.drawable.skeleton_rounded_rect_dusk,
        )

        val sidePaddingPx = SKELETON_SIDE_PADDING_DP * density
        val maxRowWidthPx = terminalSizeDp * density - sidePaddingPx * 2
        val rowHeightPx = SKELETON_ROW_HEIGHT_DP * density
        val rowSpacingPx = SKELETON_ROW_SPACING_DP * density

        binding.terminalSkeleton.removeAllViews()
        for (i in 0 until rowCount) {
            val rowWidthPx = (maxRowWidthPx * widthRatios[i % widthRatios.size]).toInt()
            val row = View(binding.root.context).apply {
                layoutParams = LinearLayout.LayoutParams(rowWidthPx, rowHeightPx.toInt()).apply {
                    if (i > 0) topMargin = rowSpacingPx.toInt()
                }
                setBackgroundResource(backgrounds[i % backgrounds.size])
            }
            binding.terminalSkeleton.addView(row)
        }
    }

    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var alphaAnimator: ValueAnimator? = null
    private var videoDuration = 0L
    /** 退场时视频的静态快照替身，淡出用，避免 TextureView 参与动画掉帧 */
    private var fadeSnapshot: ImageView? = null

    /**
     * 终端日志数据（行缓冲）。
     *
     * 状态提升到 [TypingStreamStore]（进程级 Hilt 单例）——
     * 跨 Activity 重建（用户退出界面再进入 / 授权弹窗阻塞 + 工具执行间隙）时仍能保留，
     * 避免"显示空或陈旧数据"的跳变。
     * typing 真正结束时由 [clearTerminal] 调用 [TypingStreamStore.clear] 释放。
     */
    private val streamLog: ThinkingStreamLog = streamStore.acquire(TYPING_MESSAGE_ID)
    /** 上轮渲染的行数签名，避免无变化时无效 setText */
    private var lastRenderedSize = -1
    /** 上轮渲染的内容签名（行数 + 末行 hash），用于快速短路"内容未变"的重复 render */
    private var lastRenderedSignature = 0L
    /** 节流渲染：高频 chunk 合并为 ≥ FRAME_THROTTLE_MS 一帧 */
    private var pendingRender = false
    /** 缓存的任务状态 — 滑出屏幕再滑回时恢复（兼容旧 updateIsland API） */
    private var cachedTasks: List<TaskStateManager.TaskState> = emptyList()
    /** 工具任务最近一次摘要 → 用于翻转 Loading/Success/Error 同一行 */
    private val toolLastSummaryByKey = mutableMapOf<String, String>()
    /** 是否已收到流式内容（第一次收到后隐藏骨架、切换标题为 Thinking） */
    private var hasReceivedContent = false
    /** 当前是否处于悬浮状态（terminalCard 被隐藏，独立悬浮窗显示相同内容） */
    private var isFloating = false

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
        private const val FADE_OUT_MS = 600L
        private const val FADE_IN_MS = 500L
        private const val FADE_OUT_START_OFFSET_MS = 800L
        /** 终端渲染节流：约 30fps，避免高频 chunk 撑爆主线程 */
        private const val FRAME_THROTTLE_MS = 32L
        /** thinkingVideo / fadeSnapshot 的圆角半径，与右侧终端卡片 12dp 保持视觉协调 */
        private const val VIDEO_CORNER_DP = 14f
        /** thinkingVideo 的原始素材宽高比（115:205 ≈ 0.561），
         *  由 [applyAdaptiveSize] 按"视频高度 = 终端高度"反推宽度，保持比例不变形 */
        private const val VIDEO_WIDTH_DP = 115f
        private const val VIDEO_HEIGHT_DP = 205f
        /** 终端正方形尺寸 = 屏宽 × TERMINAL_SIZE_PERCENT，clamp 到 [TERMINAL_MIN_DP, TERMINAL_MAX_DP] */
        private const val TERMINAL_SIZE_PERCENT = 0.55f
        private const val TERMINAL_MIN_DP = 200f
        private const val TERMINAL_MAX_DP = 440f
        /** 骨架条的高度 / 间距 / 水平 padding，与 layout terminalSkeleton 保持一致 */
        private const val SKELETON_ROW_HEIGHT_DP = 12f
        private const val SKELETON_ROW_SPACING_DP = 10f
        private const val SKELETON_SIDE_PADDING_DP = 16f
        /** 骨架条密度：每 [SKELETON_ROW_PER_TERMINAL_DP] dp 终端高度放 1 条骨架。
         *  - 60dp/row 在 200dp 终端上 ≈ 3 条（与原始 layout 一致）
         *  - 60dp/row 在 440dp 终端上 ≈ 7 条（平板比原始 3 条翻一倍，避免空洞） */
        private const val SKELETON_ROW_PER_TERMINAL_DP = 60f
        /** 骨架最少条数，避免在极小终端上变成 0 行 */
        private const val SKELETON_MIN_ROWS = 3
        /**
         * 与 [ChatActivity] 中 [ChatActivity.Companion.TYPING_INDICATOR].id 保持一致。
         * 作为 [TypingStreamStore] 的 key，保证"跨 Activity 重建"和"新 typing 会话开始"
         * 都能命中正确的 streamLog。
         */
        private const val TYPING_MESSAGE_ID = "typing_indicator"
    }

    private fun scheduleFadeOutCheck() {
        val mp = mediaPlayer ?: return
        val dur = videoDuration
        if (dur <= 0) return

        try {
            val pos = mp.currentPosition.toLong()
            val remaining = dur - pos - FADE_OUT_START_OFFSET_MS
            if (remaining > 0) {
                handler.postDelayed({
                    animateAlpha(binding.thinkingVideo.alpha, 0f, FADE_OUT_MS)
                }, remaining)
            } else {
                animateAlpha(binding.thinkingVideo.alpha, 0f, FADE_OUT_MS)
            }
        } catch (_: Exception) {}
    }

    private val surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
            startPlayback(Surface(surface))
        }
        override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
        override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { releasePlayer(); return true }
        override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
    }

    fun bind(message: ChatUiMessage, botAvatarPath: String?) {
        loadAvatar(botAvatarPath)
        setupVideo()
        // 重新绑定时（来自 unbind 回收复用）显式恢复 terminalCard 可见性。
        // 与 init 保持同一策略：typing 期间一直可见，由 clearTerminal() / unbind() 退场。
        binding.terminalCard.visibility = View.VISIBLE
        // 注册到悬浮窗管理器：ViewHolder 复用时 Manager 能找到最新引用
        TerminalFloatingManager.getInstance().updateViewHolder(TYPING_MESSAGE_ID, this)

        // ───── 状态一致性检查：清理与 streamLog 不一致的残留状态 ─────
        // 防止"标题 Thinking + 内容空"：上一次 typing 的 fadeOut 期间 store 已被
        // ChatViewModel collector 清空，但本 ViewHolder 还持有 hasReceivedContent=true；
        // 新一轮 bind 时 streamLog 已空 → 必须重置让 forceRender 显示 Connecting。
        val snapshotSize = streamLog.snapshot().size
        if (lastRenderedSize >= 0 && hasReceivedContent && snapshotSize == 0) {
            Log.w(
                "TypingMessageViewHolder",
                "State inconsistency on bind: lastRenderedSize=$lastRenderedSize, hasReceivedContent=true, streamLog empty. Resetting."
            )
            lastRenderedSize = -1
            hasReceivedContent = false
            toolLastSummaryByKey.clear()
        }

        // 同步悬浮状态：ViewHolder 复用时若 Manager 处于悬浮，保持 isFloating 并隐藏 terminalCard。
        // 真正决定标题 / 骨架 / 内容的逻辑全部交给 forceRender（基于 streamLog 真实状态），
        // 此处仅负责"是否进入悬浮态"这个视图层开关。
        if (TerminalFloatingManager.getInstance().isFloating(TYPING_MESSAGE_ID)) {
            isFloating = true
            binding.terminalCard.visibility = View.GONE
        }

        // 整体重渲染（rebind 路径走 preserveScroll=true，保留 scrollY 避免跳变）。
        // 场景 2（"Activity 重建接续正在进行的 typing"）在这里自然被 forceRender 处理：
        // streamLog 非空 → renderTitle 给出 "Thinking…" → 不会回到 Connecting。
        forceRender(preserveScroll = true)

        // 兼容旧 API：cachedTasks 仍保留供外部查询语义
    }

    /**
     * 从后台切回前台时恢复显示状态：
     * SurfaceTexture 可能在后台被销毁，终端 View 也可能被清空，
     * 因此需要显式重启视频、重渲染已缓存的终端日志，并同步灵动岛任务。
     */
    fun restoreState(islandTasks: List<TaskStateManager.TaskState>) {
        setupVideo()
        forceRender(preserveScroll = true)
        updateIsland(islandTasks)
    }

    private fun loadAvatar(botAvatarPath: String?) {
        if (botAvatarPath != null) {
            val avatarFile = File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.avatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
                return
            }
        }
        binding.avatar.load(R.drawable.icon) {}
    }

    private fun setupVideo() {
        // 避免重复注册 surfaceTextureListener 触发 Surface 重建 → MediaPlayer 重启解码。
        // onAttachedToWindow + bind() 都可能调用 setupVideo；只要 listener 没被换过就跳过。
        if (!videoListenerRegistered) {
            binding.thinkingVideo.surfaceTextureListener = surfaceTextureListener
            videoListenerRegistered = true
        }
        // 延迟到下一帧检查 Surface 是否可用，避免 Activity/View 尚未完成布局时
        // isAvailable 为 false 或 surface 无效导致播放失败。
        binding.thinkingVideo.post {
            tryStartPlayback()
        }
    }

    /**
     * 主动尝试启动播放：Surface 已就绪则启动，未就绪则交由 surfaceTextureListener.onSurfaceTextureAvailable 接管。
     * 用于 bind/attach 时主动探测，避免仅依赖 listener 单次回调导致"先于 listener 注册的回调"被吞。
     */
    private fun tryStartPlayback() {
        val tv = binding.thinkingVideo
        if (tv.isAvailable && tv.surfaceTexture != null && mediaPlayer == null) {
            startPlayback(Surface(tv.surfaceTexture))
        }
    }

    private fun startPlayback(surface: Surface) {
        releasePlayer()
        binding.thinkingVideo.alpha = 0f
        try {
            val context = binding.root.context
            val uri = "android.resource://${context.packageName}/${R.raw.loading}".toUri()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(context, uri)
                setSurface(surface)
                isLooping = false
                setOnPreparedListener { mp ->
                    videoDuration = mp.duration.toLong()
                    mp.start()
                    animateAlpha(0f, 1f, FADE_IN_MS)
                    scheduleFadeOutCheck()
                }
                setOnCompletionListener { mp -> mp.seekTo(0) }
                setOnSeekCompleteListener { mp ->
                    mp.start()
                    animateAlpha(0f, 1f, FADE_IN_MS)
                    scheduleFadeOutCheck()
                }
                prepareAsync()
            }
        } catch (_: Exception) {}
    }

    private fun animateAlpha(from: Float, to: Float, duration: Long) {
        alphaAnimator?.cancel()
        alphaAnimator = ValueAnimator.ofFloat(from, to).apply {
            this.duration = duration
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { binding.thinkingVideo.alpha = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { alphaAnimator = null }
            })
            start()
        }
    }

    // ═════════════════════════ 终端流式 API ═════════════════════════

    /** 推理流增量（reasoning_content） */
    fun appendReasoning(text: String) {
        onFirstContentArrived()
        streamLog.appendChunk(ThinkingStreamLog.Level.THOUGHT, text)
        scheduleRender()
    }

    /** 最终回复内容流增量（仅在终端展示，不进消息列表） */
    fun appendContent(text: String) {
        onFirstContentArrived()
        streamLog.appendChunk(ThinkingStreamLog.Level.CONTENT, text)
        scheduleRender()
    }

    /** 工具事件单行（外部把 Loading/Success/Error 翻译好后追加） */
    fun appendToolLine(text: String, isError: Boolean = false) {
        onFirstContentArrived()
        val level = if (isError) ThinkingStreamLog.Level.ERROR else ThinkingStreamLog.Level.TOOL
        streamLog.appendLine(level, text)
        scheduleRender()
    }

    /** 错误行（流式异常） */
    fun appendError(text: String) {
        onFirstContentArrived()
        streamLog.appendLine(ThinkingStreamLog.Level.ERROR, text)
        scheduleRender()
    }

    /**
     * 清空终端 + 释放 [TypingStreamStore] 缓存。
     *
     * 由 fadeOut() 在 typing→done 过渡结束后调用；ChatViewModel 也会在 isTyping=false 时
     * 调 [TypingStreamStore.clear] 双重保险，避免 store 残留上一次 typing 的内容。
     */
    fun clearTerminal() {
        streamLog.clear()
        streamStore.clear(TYPING_MESSAGE_ID)
        toolLastSummaryByKey.clear()
        lastRenderedSize = -1
        lastRenderedSignature = 0L
        hasReceivedContent = false
        stopTerminalSkeletonAnimation()
        // 若处于悬浮状态：先还原再隐藏
        if (isFloating) {
            TerminalFloatingManager.getInstance().restoreFromFloat(TYPING_MESSAGE_ID)
        }
        binding.terminalCard.visibility = View.GONE
        binding.terminalLog.text = ""
    }

    private fun scheduleRender() {
        if (pendingRender) return
        pendingRender = true
        handler.postDelayed({
            pendingRender = false
            forceRender()
        }, FRAME_THROTTLE_MS)
    }

    // ═════════════════════════ 骨架加载动画 ═════════════════════════

    /**
     * 显示骨架并启动 shimmer 动画。
     *
     * 注意：本函数**只控制骨架可见性**，不再修改 terminalTitle / 悬浮窗 title。
     * title 统一由 [forceRender] / [renderTitle] 驱动。
     */
    private fun showSkeleton() {
        if (binding.terminalSkeleton.visibility == View.VISIBLE &&
            binding.terminalLog.visibility == View.GONE) {
            // 已经在骨架态，仅确保动画在转（首次显示后才会有 child，无需补启动）
            return
        }
        binding.terminalSkeleton.visibility = View.VISIBLE
        binding.terminalLog.visibility = View.GONE
        val shimmerAnim = AnimationUtils.loadAnimation(binding.root.context, R.anim.skeleton_shimmer)
        for (i in 0 until binding.terminalSkeleton.childCount) {
            binding.terminalSkeleton.getChildAt(i)?.let { child ->
                child.clearAnimation()
                child.startAnimation(shimmerAnim)
            }
        }
    }

    /**
     * 隐藏骨架 + 清除 shimmer 动画，显示 terminalLog。
     *
     * 注意：本函数**只控制骨架可见性**，不再修改 terminalTitle / 悬浮窗 title。
     */
    private fun hideSkeleton() {
        if (binding.terminalSkeleton.visibility == View.GONE) return
        for (i in 0 until binding.terminalSkeleton.childCount) {
            binding.terminalSkeleton.getChildAt(i)?.clearAnimation()
        }
        binding.terminalSkeleton.visibility = View.GONE
        binding.terminalLog.visibility = View.VISIBLE
    }

    /**
     * 首次收到流式内容时：让 [forceRender] 根据 snap 切到流式日志态。
     * hasReceivedContent 由 forceRender 内部统一更新。
     */
    private fun onFirstContentArrived() {
        forceRender()
    }

    /**
     * 仅停止骨架动画（不影响 title / log 状态），用于 clearTerminal / unbind
     * 早期退出前的清理（避免泄漏 shimmer 动画）。
     */
    private fun stopTerminalSkeletonAnimation() {
        if (binding.terminalSkeleton.visibility == View.GONE) return
        for (i in 0 until binding.terminalSkeleton.childCount) {
            binding.terminalSkeleton.getChildAt(i)?.clearAnimation()
        }
        binding.terminalSkeleton.visibility = View.GONE
    }

    // ═════════════════════════ 终端悬浮 API ═════════════════════════

    /**
     * 切换悬浮状态（点击 Apple 图标触发）
     *
     * 新方案（参考 MCPApp）：
     * - 不移动 terminalCard（避免 ConstraintLayout.LayoutParams 类型转换问题）
     * - 浮起：隐藏 terminalCard，Manager 创建独立悬浮窗，初始内容从 streamLog 渲染
     * - 还原：Manager 销毁悬浮窗，ViewHolder 重新显示 terminalCard
     *
     * 性能优化：悬浮时暂停 MediaPlayer 解码（保留 Surface），
     * 还原时 resume 即可，避免 Surface 重建 + prepareAsync 重新解码带来的卡顿。
     */
    private fun toggleFloating() {
        val manager = TerminalFloatingManager.getInstance()
        if (isFloating) {
            // 已悬浮 → 还原：恢复视频解码
            resumeVideoForTerminal()
            manager.restoreFromFloat(TYPING_MESSAGE_ID)
        } else {
            // 未悬浮 → 浮起：暂停视频解码释放 GPU
            isFloating = true
            pauseVideoForTerminal()
            binding.terminalCard.visibility = View.GONE
            if (manager.isFloating(TYPING_MESSAGE_ID)) {
                // 防御：unbind 后 isFloating 已被重置，但 Manager 里的悬浮窗还在
                // （典型场景：ViewHolder 被 RecyclerView 回收复用，但 Manager.floatingViews 残留）。
                // 直接用最新的 streamLog 同步悬浮窗，避免显示陈旧内容。
                forceRender(preserveScroll = true)
            } else {
                manager.makeFloating(
                    messageId = TYPING_MESSAGE_ID,
                    viewHolder = this,
                    initialLines = streamLog.snapshot(),
                    initialTitle = binding.terminalTitle.text.toString()
                )
            }
        }
    }

    /**
     * 外部（Manager）调用：还原完成的通知
     * 仅重置状态 + 显示 terminalCard（terminalCard 一直在 binding.root 中，未被移动）
     */
    fun onTerminalCardRestored() {
        binding.terminalCard.visibility = View.VISIBLE
        isFloating = false
        // restoreFromFloat 由 toggleFloating 主动调用 resumeVideoForTerminal，
        // 此分支处理"被外部（比如 clearTerminal）还原"的兜底
        resumeVideoForTerminal()
        Log.d("TypingMessageViewHolder", "terminalCard restored, messageId=$TYPING_MESSAGE_ID")
    }

    /** 悬浮时暂停视频解码（保留 Player 与 Surface） */
    private fun pauseVideoForTerminal() {
        try {
            mediaPlayer?.takeIf { it.isPlaying }?.pause()
        } catch (_: Exception) {}
        // 取消后续 fadeOut/fadeIn 计划，避免在暂停期间还更新 alpha
        alphaAnimator?.cancel()
    }

    /** 还原时恢复视频解码 */
    private fun resumeVideoForTerminal() {
        try {
            // 仅在 Player 还活着、已 prepared 的前提下 resume
            mediaPlayer?.takeIf { !it.isPlaying }?.start()
        } catch (_: Exception) {}
    }

    /**
     * 外部查询：是否处于悬浮状态
     */
    fun isFloating(): Boolean = isFloating

    /**
     * 单一渲染入口：把 streamLog 同步到 terminalCard 和悬浮窗。
     *
     * 数据源唯一性：
     * - terminalTitle 由 [renderTitle] 根据 snap 决定（snap 空 → Connecting；非空 → Thinking）
     * - terminalSkeleton / terminalLog 可见性同样由 snap 决定
     * - 悬浮窗 title 与 content 在 Manager 处于悬浮时同步
     *
     * 之前 terminalTitle 散落在 [startTerminalSkeleton] / [stopTerminalSkeleton] /
     * [bind] 三个分支中维护，重构后集中在 [forceRender]，消除"5+ 处修改"的状态分散问题。
     *
     * @param preserveScroll 是否保留当前 scrollY。
     * - false（默认）：流式追加，render 内部强制滚到底
     * - true：整体重渲染（bind / restoreState / onViewAttachedToWindow），保留 scrollY 避免滚动跳变
     *
     * 性能优化：
     * - 用 [contentSignature] 做"内容未变"短路，避免悬浮时双 TerminalLogView 重复 setText。
     * - 仅在 title 实际变化时 setText，避免触发 TextView 重绘。
     * - 悬浮窗同步前先查 Manager.isFloating，避免 isFloating 字段与 Manager 不一致时的脏写。
     */
    private fun forceRender(preserveScroll: Boolean = false) {
        val snap = streamLog.snapshot()
        val sig = contentSignature(snap)
        // 内容未变时短路，避免重复 setText；但 snap 为空时仍需走一次（让 title 回到 Connecting）
        if (sig == lastRenderedSignature && snap.isNotEmpty()) return
        lastRenderedSize = snap.size
        lastRenderedSignature = sig

        // ── 标题（单一数据源：snap 决定）──
        val newTitle = renderTitle(snap)
        if (binding.terminalTitle.text.toString() != newTitle) {
            binding.terminalTitle.text = newTitle
        }

        // ── 骨架 / 日志 可见性（同样由 snap 决定）──
        if (snap.isEmpty()) {
            // typing 未开始或已结束：保持 terminalCard 可见（与 loading 视频生命周期一致），
            // 但内部显示骨架 + 清空 terminalLog 文本
            binding.terminalLog.text = ""
            showSkeleton()
            hasReceivedContent = false
        } else {
            hideSkeleton()
            if (!hasReceivedContent) hasReceivedContent = true
            binding.terminalLog.render(snap, preserveScroll)
        }

        // ── 悬浮窗同步（实时查 Manager，避免 isFloating 字段陈旧）──
        val manager = TerminalFloatingManager.getInstance()
        if (manager.isFloating(TYPING_MESSAGE_ID)) {
            manager.updateFloatingContent(TYPING_MESSAGE_ID, snap, preserveScroll)
            manager.updateFloatingTitle(TYPING_MESSAGE_ID, newTitle)
        }
    }

    /**
     * 单一标题数据源：根据 streamLog 内容决定 terminalTitle。
     *
     * 任何代码都不应再直接 set terminalTitle.text，应该通过修改 streamLog（appendChunk /
     * appendLine / clear）触发 [forceRender] 让本函数统一驱动。
     */
    private fun renderTitle(snap: List<ThinkingStreamLog.Line>): String =
        if (snap.isEmpty()) "Connecting…" else "Thinking…"

    /**
     * 内容签名：行数 XOR 末行文本 hash。
     *
     * 末行最容易变化（mergeOrPush 总是在最后一行追加）；前面行已写入后通常不变，
     * 行数变化则足以覆盖"新行插入"和"trim 删除首行"两种情况。
     * 用 XOR + hashCode 即可，不需要 64-bit 严格防碰撞（碰撞只会导致一次漏渲染，可接受）。
     */
    private fun contentSignature(lines: List<ThinkingStreamLog.Line>): Long {
        if (lines.isEmpty()) return 0L
        val last = lines.last()
        val lastHash = (last.text.hashCode().toLong() shl 32) xor last.level.ordinal.toLong()
        return lines.size.toLong() xor lastHash
    }

    // ═════════════════════════ 兼容旧 API：updateIsland(tasks) ═════════════════════════

    /**
     * 旧入口：把任务状态翻译为终端日志行。
     *
     * 同 taskId 状态翻转：Loading → Success/Error 时替换最后一条 TOOL 行；
     * 新 taskId 入场：追加一条新行。
     */
    fun updateIsland(tasks: List<TaskStateManager.TaskState>) {
        cachedTasks = tasks
        if (tasks.isEmpty()) return
        onFirstContentArrived()
        for (task in tasks) {
            val key = task.taskId.sessionId + "/" + task.taskId.toolName
            val line = formatTaskLine(task)
            val prev = toolLastSummaryByKey[key]
            if (prev == line) continue
            val level = when (task) {
                is TaskStateManager.TaskState.Error -> ThinkingStreamLog.Level.ERROR
                else -> ThinkingStreamLog.Level.TOOL
            }
            if (prev == null) {
                streamLog.appendLine(level, line)
            } else {
                // 同任务状态翻转 → 替换最近一条 TOOL/ERROR 行（取 level 优先 TOOL，error 也尝试一次）
                streamLog.replaceLastOfLevel(ThinkingStreamLog.Level.TOOL, line)
                streamLog.replaceLastOfLevel(ThinkingStreamLog.Level.ERROR, line)
            }
            toolLastSummaryByKey[key] = line
        }
        scheduleRender()
    }

    private fun formatTaskLine(task: TaskStateManager.TaskState): String {
        // 行首图标已由 TerminalLogView 的 prefix 渲染，这里只输出语义文案
        val title = task.title
        return when (task) {
            is TaskStateManager.TaskState.Loading -> {
                val tool = task.taskId.toolName
                val sub = ToolCardRenderer.get().render(tool, task.toolContext).subtitle
                if (sub.isNullOrBlank()) "$tool · $title"
                else "$tool · $title — $sub"
            }
            is TaskStateManager.TaskState.Success -> {
                val sum = task.summary.takeIf { it.isNotBlank() && it != "完成" }
                if (sum == null) "完成 · $title"
                else "完成 · $title — $sum"
            }
            is TaskStateManager.TaskState.Error -> "失败 · $title — ${task.error}"
        }
    }

    // ═════════════════════════ 退场 / 复用 ═════════════════════════

    fun fadeOut(onEnd: () -> Unit) {
        handler.removeCallbacksAndMessages(null)
        alphaAnimator?.cancel()
        alphaAnimator = null
        setupFadeSnapshot()
        try { mediaPlayer?.takeIf { it.isPlaying }?.pause() } catch (_: Exception) {}
        binding.thinkingVideo.visibility = View.INVISIBLE
        binding.root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        binding.root.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(250)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                binding.root.scaleX = 1f
                binding.root.scaleY = 1f
                binding.root.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            .start()
        handler.postDelayed({
            binding.avatar.alpha = 1f
            binding.thinkingVideo.visibility = View.VISIBLE
            removeFadeSnapshot()
            clearTerminal()
            releasePlayer()
            onEnd()
        }, 260L)
    }

    /** 抓取 TextureView 当前帧，叠加一个静态 ImageView 与其完全重叠，用于退场淡出 */
    private fun setupFadeSnapshot() {
        removeFadeSnapshot()
        val tv = binding.thinkingVideo
        if (tv.visibility != View.VISIBLE || tv.width <= 0 || tv.height <= 0 || !tv.isAvailable) return
        val bmp = try { tv.bitmap } catch (_: Exception) { null } ?: return
        val iv = ImageView(binding.root.context).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_XY
            layoutParams = ConstraintLayout.LayoutParams(tv.width, tv.height)
            x = tv.x
            y = tv.y
            alpha = tv.alpha
            // 替身也用同样的圆角，避免快照淡出时的"方角→圆角"突变
            val radius = resources.displayMetrics.density * VIDEO_CORNER_DP
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
        (binding.root as ViewGroup).addView(iv)
        fadeSnapshot = iv
    }

    private fun removeFadeSnapshot() {
        fadeSnapshot?.let {
            it.animate().cancel()
            (it.parent as? ViewGroup)?.removeView(it)
            it.setImageDrawable(null)
        }
        fadeSnapshot = null
    }

    fun unbind() {
        handler.removeCallbacksAndMessages(null)
        pendingRender = false
        alphaAnimator?.cancel()
        alphaAnimator = null
        binding.root.animate().cancel()
        binding.avatar.animate().cancel()
        binding.root.alpha = 1f
        binding.root.scaleX = 1f
        binding.root.scaleY = 1f
        binding.root.setLayerType(View.LAYER_TYPE_NONE, null)
        binding.avatar.alpha = 1f
        binding.thinkingVideo.alpha = 1f
        binding.thinkingVideo.visibility = View.VISIBLE
        removeFadeSnapshot()
        // 终端 view 复位（数据保留，复用时 bind 会重渲染）
        stopTerminalSkeletonAnimation()
        // terminalCard visibility 重置：未悬浮态直接 GONE（被复用时由 bind 重新置 VISIBLE）；
        // 悬浮态由 Manager 管理，保留现状。
        if (!isFloating) {
            binding.terminalCard.visibility = View.GONE
            binding.terminalLog.text = ""
        }
        // 重置 terminalTitle 到默认 Connecting：避免下次 bind 之前看到陈旧标题。
        // 注意：不要直接 setText 来"修复"标题，而是让 bind → forceRender 根据 streamLog 重新决定。
        // 这里只是清理 unbind 期间不应有 title 显示的中间态。
        binding.terminalTitle.text = ""
        // 关键修复：必须重置 isFloating。RecyclerView 回收复用 ViewHolder 时如果不重置，
        // 复用后 toggleFloating 会走"还原"分支而不是"浮起"分支（基于旧 isFloating 状态），
        // 且 Manager.floatingViews 残留会让 makeFloating 走 Log.w + return 路径，导致
        // "ViewHolder 状态与悬浮窗状态错位"（点击 Apple 按钮无效果或行为异常）。
        isFloating = false
        lastRenderedSize = -1
        lastRenderedSignature = 0L
        hasReceivedContent = false
        releasePlayer()
    }

    private fun releasePlayer() {
        handler.removeCallbacksAndMessages(null)
        alphaAnimator?.cancel()
        alphaAnimator = null
        val player = mediaPlayer ?: return
        mediaPlayer = null
        videoDuration = 0L
        releaseExecutor.execute {
            try {
                if (player.isPlaying) player.stop()
                player.reset()
                player.release()
            } catch (_: Exception) {}
        }
    }
}
