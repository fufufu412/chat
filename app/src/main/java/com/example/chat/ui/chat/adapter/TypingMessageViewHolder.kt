package com.example.chat.ui.chat.adapter

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.widget.TaskStateManager
import com.example.chat.ui.chat.widget.ThinkingStreamLog
import com.example.chat.ui.chat.widget.ToolCardRenderer
import java.io.File
import java.util.concurrent.Executors
import androidx.core.net.toUri

class TypingMessageViewHolder(
    private val binding: ItemMessageTypingBinding
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.avatar)
        applyVideoRoundedClip()
        // View 重新 attach 到窗口时自动恢复视频（含 Activity 前后台切换），
        // detach 时释放播放器，避免后台继续解码或 Surface 失效后黑屏。
        itemView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                setupVideo()
            }
            override fun onViewDetachedFromWindow(v: View) {
                releasePlayer()
            }
        })
    }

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

    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var alphaAnimator: ValueAnimator? = null
    private var videoDuration = 0L
    /** 退场时视频的静态快照替身，淡出用，避免 TextureView 参与动画掉帧 */
    private var fadeSnapshot: ImageView? = null

    /** 终端日志数据（行缓冲）— 跨 onViewRecycled 不丢，滑回时复用 */
    private val streamLog = ThinkingStreamLog()
    /** 上轮渲染的行数签名，避免无变化时无效 setText */
    private var lastRenderedSize = -1
    /** 节流渲染：高频 chunk 合并为 ≥ FRAME_THROTTLE_MS 一帧 */
    private var pendingRender = false
    /** 缓存的任务状态 — 滑出屏幕再滑回时恢复（兼容旧 updateIsland API） */
    private var cachedTasks: List<TaskStateManager.TaskState> = emptyList()
    /** 工具任务最近一次摘要 → 用于翻转 Loading/Success/Error 同一行 */
    private val toolLastSummaryByKey = mutableMapOf<String, String>()

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
        private const val FADE_OUT_MS = 600L
        private const val FADE_IN_MS = 500L
        private const val FADE_OUT_START_OFFSET_MS = 800L
        /** 终端渲染节流：约 30fps，避免高频 chunk 撑爆主线程 */
        private const val FRAME_THROTTLE_MS = 32L
        /** thinkingVideo / fadeSnapshot 的圆角半径，与右侧终端卡片 12dp 保持视觉协调 */
        private const val VIDEO_CORNER_DP = 14f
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
        // 复用 ViewHolder 时把已积累的终端日志重新渲染出来；
        // 包括 Activity 重建后回到前台、onResume 触发 notifyItemChanged 等场景。
        // 注意：forceRender 内部 snap 为空时会主动把 terminalCard 设回 GONE，因此这里无条件调用是安全的。
        forceRender()
        // 兼容旧 API：滑出再滑回时恢复任务列表（已经被 appendToolEvent 翻译进 streamLog 了，
        // 但 cachedTasks 仍保留供外部查询语义）
    }

    /**
     * 从后台切回前台时恢复显示状态：
     * SurfaceTexture 可能在后台被销毁，终端 View 也可能被清空，
     * 因此需要显式重启视频、重渲染已缓存的终端日志，并同步灵动岛任务。
     */
    fun restoreState(islandTasks: List<TaskStateManager.TaskState>) {
        setupVideo()
        forceRender()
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
        binding.thinkingVideo.surfaceTextureListener = surfaceTextureListener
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
        streamLog.appendChunk(ThinkingStreamLog.Level.THOUGHT, text)
        scheduleRender()
    }

    /** 最终回复内容流增量（仅在终端展示，不进消息列表） */
    fun appendContent(text: String) {
        streamLog.appendChunk(ThinkingStreamLog.Level.CONTENT, text)
        scheduleRender()
    }

    /** 工具事件单行（外部把 Loading/Success/Error 翻译好后追加） */
    fun appendToolLine(text: String, isError: Boolean = false) {
        val level = if (isError) ThinkingStreamLog.Level.ERROR else ThinkingStreamLog.Level.TOOL
        streamLog.appendLine(level, text)
        scheduleRender()
    }

    /** 错误行（流式异常） */
    fun appendError(text: String) {
        streamLog.appendLine(ThinkingStreamLog.Level.ERROR, text)
        scheduleRender()
    }

    /** 清空终端 */
    fun clearTerminal() {
        streamLog.clear()
        toolLastSummaryByKey.clear()
        lastRenderedSize = -1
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

    private fun forceRender() {
        val snap = streamLog.snapshot()
        if (snap.size == lastRenderedSize) {
            // 即使行数没变也可能内容变了（mergeOrPush 合并到最后一行），重绘开销可控
        }
        lastRenderedSize = snap.size
        if (snap.isEmpty()) {
            binding.terminalCard.visibility = View.GONE
            binding.terminalLog.text = ""
            return
        }
        binding.terminalCard.visibility = View.VISIBLE
        binding.terminalLog.render(snap)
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
        binding.terminalCard.visibility = View.GONE
        binding.terminalLog.text = ""
        lastRenderedSize = -1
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
