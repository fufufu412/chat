package com.example.chat.ui.chat.adapter

import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.Animatable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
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
import java.io.FileOutputStream

class TypingMessageViewHolder(
    private val binding: ItemMessageTypingBinding,
    private val streamStore: TypingStreamStore,
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.avatar)
        applyRoundedClip()
        // 终端与左侧 loading 动画生命周期一致：typing 期间一直保持可见。
        // 覆盖 XML 默认的 gone，避免"暂无流式输入"（如授权弹窗阻塞 + 工具执行间隙）
        // 时把 terminalCard 置 GONE 引发"消失再出现"的视觉跳变。
        binding.terminalCard.visibility = View.VISIBLE
        // Apple 图标点击 = 切换悬浮状态
        binding.terminalAppleIcon.setOnClickListener { toggleFloating() }
        // attach 时启动 GIF，detach 时释放。
        itemView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                applyAdaptiveSize()
                setupGif()
                forceRender(preserveScroll = true)
            }
            override fun onViewDetachedFromWindow(v: View) {
                releaseGif()
            }
        })
    }

    /** 自定义 GIF 路径（null = 使用内置 nothing.gif） */
    private val loadingAnimationCustomPath: String? by lazy {
        binding.root.context.getSharedPreferences("chat_prefs", Context.MODE_PRIVATE)
            .getString(KEY_LOADING_ANIMATION_CUSTOM_PATH, null)
    }

    /** 给 thinkingVideo ImageView 注入 14dp 圆角 outline */
    private fun applyRoundedClip() {
        val radius = binding.root.resources.displayMetrics.density * CORNER_DP
        binding.thinkingVideo.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        binding.thinkingVideo.clipToOutline = true
    }

    /**
     * 按屏幕宽度动态计算 GIF + 终端尺寸，并填充骨架条数。
     *
     * GIF 宽度 = GIF 高度 × 115/205（保持素材比例），高度 == 终端高度。
     */
    private fun applyAdaptiveSize() {
        val dm = binding.root.resources.displayMetrics
        val density = dm.density
        val screenWidthDp = dm.widthPixels / dm.density

        val terminalSizeDp = (screenWidthDp * TERMINAL_SIZE_PERCENT)
            .coerceIn(TERMINAL_MIN_DP, TERMINAL_MAX_DP)

        val fixedWidthDp = 24f + 38f + 10f + 10f + 12f
        val availableWidthDp = screenWidthDp - fixedWidthDp
        val maxFitTerminalDp =
            availableWidthDp * GIF_HEIGHT_DP / (GIF_WIDTH_DP + GIF_HEIGHT_DP)
        val actualTerminalSizeDp = terminalSizeDp.coerceAtMost(maxFitTerminalDp)

        val gifHeightDp = actualTerminalSizeDp
        val gifWidthDp = gifHeightDp * GIF_WIDTH_DP / GIF_HEIGHT_DP
        val gifW = (gifWidthDp * density).toInt()
        val gifH = (gifHeightDp * density).toInt()

        val videoParams = binding.thinkingVideo.layoutParams as? ConstraintLayout.LayoutParams ?: return
        videoParams.width = gifW
        videoParams.height = gifH
        binding.thinkingVideo.layoutParams = videoParams

        val terminalParams = binding.terminalCard.layoutParams as? ConstraintLayout.LayoutParams ?: return
        terminalParams.width = (actualTerminalSizeDp * density).toInt()
        terminalParams.height = (actualTerminalSizeDp * density).toInt()
        binding.terminalCard.layoutParams = terminalParams

        applySkeletonRows(actualTerminalSizeDp)
    }

    private fun applySkeletonRows(terminalSizeDp: Float) {
        val dm = binding.root.resources.displayMetrics
        val density = dm.density
        val rowCount = (terminalSizeDp / SKELETON_ROW_PER_TERMINAL_DP)
            .toInt().coerceAtLeast(SKELETON_MIN_ROWS)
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

    private val handler = Handler(Looper.getMainLooper())
    /** 退场静态快照替身 */
    private var fadeSnapshot: ImageView? = null

    private val streamLog: ThinkingStreamLog = streamStore.acquire(TYPING_MESSAGE_ID)
    private var lastRenderedSize = -1
    private var lastRenderedSignature = 0L
    private var pendingRender = false
    private var cachedTasks: List<TaskStateManager.TaskState> = emptyList()
    private val toolLastSummaryByKey = mutableMapOf<String, String>()
    private var hasReceivedContent = false
    private var isFloating = false

    companion object {
        /** 终端渲染节流 */
        private const val FRAME_THROTTLE_MS = 32L
        /** GIF 圆角半径 */
        private const val CORNER_DP = 14f
        /** GIF 素材宽高比（115:205 ≈ 0.561） */
        private const val GIF_WIDTH_DP = 115f
        private const val GIF_HEIGHT_DP = 205f
        private const val TERMINAL_SIZE_PERCENT = 0.55f
        private const val TERMINAL_MIN_DP = 200f
        private const val TERMINAL_MAX_DP = 440f
        private const val SKELETON_ROW_HEIGHT_DP = 12f
        private const val SKELETON_ROW_SPACING_DP = 10f
        private const val SKELETON_SIDE_PADDING_DP = 16f
        private const val SKELETON_ROW_PER_TERMINAL_DP = 60f
        private const val SKELETON_MIN_ROWS = 3
        private const val TYPING_MESSAGE_ID = "typing_indicator"
        private const val KEY_LOADING_ANIMATION_CUSTOM_PATH = "loading_animation_custom_path"
    }

    fun bind(message: ChatUiMessage, botAvatarPath: String?) {
        loadAvatar(botAvatarPath)
        setupGif()
        binding.terminalCard.visibility = View.VISIBLE
        TerminalFloatingManager.getInstance().updateViewHolder(TYPING_MESSAGE_ID, this)

        val snapshotSize = streamLog.snapshot().size
        if (lastRenderedSize >= 0 && hasReceivedContent && snapshotSize == 0) {
            Log.w("TypingMessageViewHolder",
                "State inconsistency on bind: lastRenderedSize=$lastRenderedSize, hasReceivedContent=true, streamLog empty. Resetting.")
            lastRenderedSize = -1
            hasReceivedContent = false
            toolLastSummaryByKey.clear()
        }
        if (TerminalFloatingManager.getInstance().isFloating(TYPING_MESSAGE_ID)) {
            isFloating = true
            binding.terminalCard.visibility = View.GONE
        }
        forceRender(preserveScroll = true)
    }

    fun restoreState(islandTasks: List<TaskStateManager.TaskState>) {
        setupGif()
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

    /** 加载并显示 GIF（内置 nothing.gif 或用户自定义 GIF） */
    private fun setupGif() {
        binding.thinkingVideo.visibility = View.VISIBLE
        val gifFile = loadingAnimationCustomPath?.let { File(it) }
        val sourceFile = if (gifFile != null && gifFile.exists()) gifFile else exportRawGifToCache()
        if (sourceFile != null && sourceFile.exists()) {
            // 先按 GIF 实际宽高比重新计算 GIF + 终端尺寸，再加载显示。
            // 这一步会覆盖 applyAdaptiveSize 基于固定 115:205 比例的计算结果。
            resizeWithGifAspectRatio(sourceFile)
            loadGifFile(sourceFile)
        }
    }

    /**
     * 按 GIF 实际宽高比重新计算 GIF 视图 + 终端卡片的尺寸，确保两者在可用宽度内共存。
     *
     * 核心约束：
     *   gifWidth + terminalWidth ≤ availableWidth
     *   gifHeight = terminalHeight（底边齐平）
     *   gifWidth = gifHeight × gifRatio（GIF 原始比例）
     *   → terminalHeight × (1 + gifRatio) ≤ availableWidth
     *
     * 相较于 applyAdaptiveSize 固定 115:205 比例的做法，此方法让 GIF 和终端
     * 按实际内容比例弹性分配可用宽度——窄 GIF 终端更宽，宽 GIF 终端相应缩小。
     */
    private fun resizeWithGifAspectRatio(gifFile: File) {
        // 1. 测量 GIF 实际宽高
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(gifFile.absolutePath, opts)
        val gifW = opts.outWidth
        val gifH = opts.outHeight
        val gifRatio = if (gifW > 0 && gifH > 0) gifW.toFloat() / gifH
                      else GIF_WIDTH_DP / GIF_HEIGHT_DP // 兜底

        // 2. 可用宽度（扣除固定元素）
        val dm = binding.root.resources.displayMetrics
        val density = dm.density
        val screenWidthDp = dm.widthPixels / density
        val fixedWidthDp = 24f + 38f + 10f + 10f + 12f
        val availableWidthDp = screenWidthDp - fixedWidthDp

        // 3. 终端正方形边长 = 最小(屏宽×0.55, 可用宽÷(1+gifRatio))，clamp 到 [min, max]
        //    当 GIF 较宽时 (gifRatio 大) → 分母变大 → 终端自动缩小，为 GIF 让空间
        val fitLimitDp = availableWidthDp / (1f + gifRatio)
        val terminalSizeDp = (screenWidthDp * TERMINAL_SIZE_PERCENT)
            .coerceIn(TERMINAL_MIN_DP, TERMINAL_MAX_DP)
            .coerceAtMost(fitLimitDp)

        // 4. GIF 宽度 = 终端高度 × gifRatio，高度 = 终端高度（底边齐平）
        val gifWidthDp = terminalSizeDp * gifRatio

        val gifW_px = (gifWidthDp * density).toInt()
        val gifH_px = (terminalSizeDp * density).toInt()
        val terminalPx = (terminalSizeDp * density).toInt()

        // 5. 设置 thinkingVideo（GIF 视图）
        val vp = binding.thinkingVideo.layoutParams as? ConstraintLayout.LayoutParams
        vp?.let {
            it.width = gifW_px.coerceAtLeast(1)
            it.height = gifH_px
            binding.thinkingVideo.layoutParams = it
        }

        // 6. 设置 terminalCard
        val tp = binding.terminalCard.layoutParams as? ConstraintLayout.LayoutParams
        tp?.let {
            it.width = terminalPx
            it.height = terminalPx
            binding.terminalCard.layoutParams = it
            binding.terminalCard.requestLayout()
        }

        // 7. 骨架按新终端尺寸重新填充
        applySkeletonRows(terminalSizeDp)
    }

    /** 将内置 R.raw.nothing 导出为缓存文件 */
    private fun exportRawGifToCache(): File? {
        try {
            val cacheFile = File(binding.root.context.cacheDir, "gif_nothing_export.gif")
            if (cacheFile.exists() && cacheFile.length() > 0) return cacheFile
            val input = binding.root.resources.openRawResource(R.raw.nothing)
            FileOutputStream(cacheFile).use { out -> input.copyTo(out) }
            input.close()
            return cacheFile
        } catch (_: Exception) { return null }
    }

    /**
     * 用 Android ImageDecoder（API 28+）解码 → AnimatedImageDrawable 自动循环；
     * 低版本回退 Coil。
     */
    private fun loadGifFile(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = android.graphics.ImageDecoder.createSource(file)
                val drawable = android.graphics.ImageDecoder.decodeDrawable(source)
                if (drawable is Animatable && !drawable.isRunning) {
                    drawable.start()
                }
                binding.thinkingVideo.setImageDrawable(drawable)
                return
            } catch (_: Exception) { /* 回退 Coil */ }
        }
        binding.thinkingVideo.load(file) {
            crossfade(false)
        }
    }

    // ═════════════════════════ 终端流式 API ═════════════════════════

    fun appendReasoning(text: String) {
        onFirstContentArrived()
        streamLog.appendChunk(ThinkingStreamLog.Level.THOUGHT, text)
        scheduleRender()
    }

    fun appendContent(text: String) {
        onFirstContentArrived()
        streamLog.appendChunk(ThinkingStreamLog.Level.CONTENT, text)
        scheduleRender()
    }

    fun appendToolLine(text: String, isError: Boolean = false) {
        onFirstContentArrived()
        val level = if (isError) ThinkingStreamLog.Level.ERROR else ThinkingStreamLog.Level.TOOL
        streamLog.appendLine(level, text)
        scheduleRender()
    }

    fun appendError(text: String) {
        onFirstContentArrived()
        streamLog.appendLine(ThinkingStreamLog.Level.ERROR, text)
        scheduleRender()
    }

    fun clearTerminal() {
        streamLog.clear()
        streamStore.clear(TYPING_MESSAGE_ID)
        toolLastSummaryByKey.clear()
        lastRenderedSize = -1
        lastRenderedSignature = 0L
        hasReceivedContent = false
        stopTerminalSkeletonAnimation()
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

    private fun showSkeleton() {
        if (binding.terminalSkeleton.visibility == View.VISIBLE &&
            binding.terminalLog.visibility == View.GONE) return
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

    private fun hideSkeleton() {
        if (binding.terminalSkeleton.visibility == View.GONE) return
        for (i in 0 until binding.terminalSkeleton.childCount) {
            binding.terminalSkeleton.getChildAt(i)?.clearAnimation()
        }
        binding.terminalSkeleton.visibility = View.GONE
        binding.terminalLog.visibility = View.VISIBLE
    }

    private fun onFirstContentArrived() {
        forceRender()
    }

    private fun stopTerminalSkeletonAnimation() {
        if (binding.terminalSkeleton.visibility == View.GONE) return
        for (i in 0 until binding.terminalSkeleton.childCount) {
            binding.terminalSkeleton.getChildAt(i)?.clearAnimation()
        }
        binding.terminalSkeleton.visibility = View.GONE
    }

    // ═════════════════════════ 终端悬浮 API ═════════════════════════

    private fun toggleFloating() {
        val manager = TerminalFloatingManager.getInstance()
        if (isFloating) {
            manager.restoreFromFloat(TYPING_MESSAGE_ID)
        } else {
            isFloating = true
            binding.terminalCard.visibility = View.GONE
            if (manager.isFloating(TYPING_MESSAGE_ID)) {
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

    fun onTerminalCardRestored() {
        binding.terminalCard.visibility = View.VISIBLE
        isFloating = false
        Log.d("TypingMessageViewHolder", "terminalCard restored, messageId=$TYPING_MESSAGE_ID")
    }

    fun isFloating(): Boolean = isFloating

    // ═════════════════════════ 渲染入口 ═════════════════════════

    private fun forceRender(preserveScroll: Boolean = false) {
        val snap = streamLog.snapshot()
        val sig = contentSignature(snap)
        if (sig == lastRenderedSignature && snap.isNotEmpty()) return
        lastRenderedSize = snap.size
        lastRenderedSignature = sig

        val newTitle = renderTitle(snap)
        if (binding.terminalTitle.text.toString() != newTitle) {
            binding.terminalTitle.text = newTitle
        }

        if (snap.isEmpty()) {
            binding.terminalLog.text = ""
            showSkeleton()
            hasReceivedContent = false
        } else {
            hideSkeleton()
            if (!hasReceivedContent) hasReceivedContent = true
            binding.terminalLog.render(snap, preserveScroll)
        }

        val manager = TerminalFloatingManager.getInstance()
        if (manager.isFloating(TYPING_MESSAGE_ID)) {
            manager.updateFloatingContent(TYPING_MESSAGE_ID, snap, preserveScroll)
            manager.updateFloatingTitle(TYPING_MESSAGE_ID, newTitle)
        }
    }

    private fun renderTitle(snap: List<ThinkingStreamLog.Line>): String =
        if (snap.isEmpty()) "Connecting…" else "Thinking…"

    private fun contentSignature(lines: List<ThinkingStreamLog.Line>): Long {
        if (lines.isEmpty()) return 0L
        val last = lines.last()
        val lastHash = (last.text.hashCode().toLong() shl 32) xor last.level.ordinal.toLong()
        return lines.size.toLong() xor lastHash
    }

    // ═════════════════════════ 兼容旧 API：updateIsland ═════════════════════════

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
                streamLog.replaceLastOfLevel(ThinkingStreamLog.Level.TOOL, line)
                streamLog.replaceLastOfLevel(ThinkingStreamLog.Level.ERROR, line)
            }
            toolLastSummaryByKey[key] = line
        }
        scheduleRender()
    }

    private fun formatTaskLine(task: TaskStateManager.TaskState): String {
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
        // 抓取当前帧快照用于淡出动画
        setupFadeSnapshot()
        binding.thinkingVideo.visibility = View.INVISIBLE
        binding.root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        binding.root.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(250)
            .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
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
            releaseGif()
            onEnd()
        }, 260L)
    }

    /** 从 thinkingVideo ImageView 的当前帧截取 Bitmap 作为淡出替身 */
    private fun setupFadeSnapshot() {
        removeFadeSnapshot()
        val v = binding.thinkingVideo
        if (v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return
        val bmp = try {
            val d = v.drawable ?: return
            val w = d.intrinsicWidth.coerceAtLeast(1)
            val h = d.intrinsicHeight.coerceAtLeast(1)
            val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            d.setBounds(0, 0, canvas.width, canvas.height)
            d.draw(canvas)
            bitmap
        } catch (_: Exception) { null } ?: return
        val iv = ImageView(binding.root.context).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_XY
            layoutParams = ConstraintLayout.LayoutParams(v.width, v.height)
            x = v.x
            y = v.y
            val radius = resources.displayMetrics.density * CORNER_DP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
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
        stopTerminalSkeletonAnimation()
        if (!isFloating) {
            binding.terminalCard.visibility = View.GONE
            binding.terminalLog.text = ""
        }
        binding.terminalTitle.text = ""
        isFloating = false
        lastRenderedSize = -1
        lastRenderedSignature = 0L
        hasReceivedContent = false
        releaseGif()
    }

    /** 清除 GIF 显示内存 */
    private fun releaseGif() {
        handler.removeCallbacksAndMessages(null)
        binding.thinkingVideo.setImageDrawable(null)
    }
}
