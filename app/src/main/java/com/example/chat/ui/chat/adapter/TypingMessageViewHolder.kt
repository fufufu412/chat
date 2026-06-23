package com.example.chat.ui.chat.adapter

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.constraintlayout.widget.ConstraintLayout
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.widget.TaskStateManager
import com.example.chat.ui.chat.widget.ToolCardRenderer
import com.example.chat.ui.chat.widget.ToolDisplayInfo
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import androidx.core.net.toUri
import java.util.concurrent.Executors

class TypingMessageViewHolder(
    private val binding: ItemMessageTypingBinding
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.avatar)
    }

    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var alphaAnimator: ValueAnimator? = null
    private var videoDuration = 0L
    /** 退场时视频的静态快照替身，淡出用，避免 TextureView 参与动画掉帧 */
    private var fadeSnapshot: ImageView? = null

    /** 缓存的任务状态 — 滑出屏幕再滑回时恢复 */
    private var cachedTasks: List<TaskStateManager.TaskState> = emptyList()
    /** 上次渲染的任务签名，用于脏检查避免重复渲染 */
    private var lastRenderSignature: String = ""

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
        private const val FADE_OUT_MS = 600L
        private const val FADE_IN_MS = 500L
        private const val FADE_OUT_START_OFFSET_MS = 800L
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
        // 恢复缓存的任务状态（滑出再滑回时）
        if (cachedTasks.isNotEmpty()) {
            renderIsland(cachedTasks)
        }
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
        if (binding.thinkingVideo.isAvailable) {
            startPlayback(Surface(binding.thinkingVideo.surfaceTexture))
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

    /**
     * 更新内嵌任务信息
     *
     * 缓存状态，滑出屏幕再滑回时自动恢复。
     */
    fun updateIsland(tasks: List<TaskStateManager.TaskState>) {
        cachedTasks = tasks
        if (tasks.isEmpty()) {
            clearIsland()
            return
        }
        // 脏检查：内容未变化时跳过重渲染
        val sig = tasks.joinToString("|") { "${it.javaClass.simpleName}:${it.promptPreview}:${when(it) { is TaskStateManager.TaskState.Loading -> it.toolName ?: ""; is TaskStateManager.TaskState.Success -> it.summary; is TaskStateManager.TaskState.Error -> it.error } }" }
        if (sig == lastRenderSignature && binding.islandContainer.visibility == View.VISIBLE) return
        lastRenderSignature = sig
        renderIsland(tasks)
    }

    /**
     * 渲染任务信息到 islandContainer
     *
     * 纯白背景 + 文字直显，不用胶囊卡片：
     * - 标题 13sp 加粗
     * - 副标题 11sp
     * - Loading 时显示小进度圈
     * - Success 时显示 ✓
     * - Error 时显示 ✗
     */
    private fun renderIsland(tasks: List<TaskStateManager.TaskState>) {
        val container = binding.islandContainer
        container.removeAllViews()

        val dp = binding.root.context.resources.displayMetrics.density
        val padH = (10 * dp).toInt()
        val padV = (6 * dp).toInt()
        val smallPadV = (3 * dp).toInt()

        for ((index, task) in tasks.withIndex()) {
            val row = LinearLayout(binding.root.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH, if (index == 0) padV else smallPadV, padH, if (index == tasks.lastIndex) padV else smallPadV)
                setBackgroundResource(R.drawable.bg_island_embedded)
            }

            // 状态图标
            when (task) {
                is TaskStateManager.TaskState.Loading -> {
                    val progress = ProgressBar(binding.root.context).apply {
                        isIndeterminate = true
                        indeterminateTintList = android.content.res.ColorStateList.valueOf(0xFF8B9A82.toInt())
                        layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt())
                    }
                    row.addView(progress)
                }
                is TaskStateManager.TaskState.Success -> {
                    val icon = TextView(binding.root.context).apply {
                        text = "✓"
                        setTextColor(0xFF8B9A82.toInt())
                        textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    }
                    row.addView(icon)
                }
                is TaskStateManager.TaskState.Error -> {
                    val icon = TextView(binding.root.context).apply {
                        text = "✗"
                        setTextColor(0xFFC79B9B.toInt())
                        textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    }
                    row.addView(icon)
                }
            }

            // 文字区域：标题和副标题左右排列
            val textWrap = LinearLayout(binding.root.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                lp.marginStart = (8 * dp).toInt()
                layoutParams = lp
            }

            // 标题和副标题统一使用同一样式：11sp 浅灰、不加粗
            val title = TextView(binding.root.context).apply {
                text = task.promptPreview
                setTextColor(0xFFB0B0B0.toInt())
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                setHorizontallyScrolling(true)
                isSingleLine = true
                isSelected = true
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                layoutParams = lp
            }
            textWrap.addView(title)

            // 副标题（右侧，同一样式）
            val subtitleText = when (task) {
                is TaskStateManager.TaskState.Loading -> {
                    // 使用 ToolCardRenderer 渲染副标题，并收集参数行
                    task.toolName?.let { ToolCardRenderer.get().render(it, task.toolContext).subtitle }
                        ?: ""
                }
                is TaskStateManager.TaskState.Success -> if (task.summary.isNotEmpty() && task.summary != "完成") task.summary else null
                is TaskStateManager.TaskState.Error -> task.error
            }
            if (!subtitleText.isNullOrEmpty()) {
                val subtitle = TextView(binding.root.context).apply {
                    text = subtitleText
                    setTextColor(0xFFB0B0B0.toInt())
                    textSize = 11f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
                    marqueeRepeatLimit = -1
                    setHorizontallyScrolling(true)
                    isSingleLine = true
                    isSelected = true
                    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    lp.marginStart = (6 * dp).toInt()
                    layoutParams = lp
                }
                textWrap.addView(subtitle)
            }

            row.addView(textWrap)
            container.addView(row)

            // 参数行（Loading 状态且为特殊/本地工具时展示）
            if (task is TaskStateManager.TaskState.Loading) {
                val toolName = task.toolName
                if (!toolName.isNullOrEmpty()) {
                    val content = ToolCardRenderer.get().render(toolName, task.toolContext)
                    for (line in content.paramLines) {
                        val paramRow = LinearLayout(binding.root.context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(padH, smallPadV, padH, smallPadV)
                        }

                        // 左侧占位，与图标对齐
                        val spacer = View(binding.root.context).apply {
                            layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), 1)
                        }
                        paramRow.addView(spacer)

                        val paramLabel = TextView(binding.root.context).apply {
                            text = "${line.label}："
                            setTextColor(0xFFB0B0B0.toInt())
                            textSize = 11f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
                            marqueeRepeatLimit = -1
                            setHorizontallyScrolling(true)
                            isSingleLine = true
                            isSelected = true
                        }
                        paramRow.addView(paramLabel)

                        val paramValue = TextView(binding.root.context).apply {
                            text = line.value
                            setTextColor(0xFFB0B0B0.toInt())
                            textSize = 11f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
                            marqueeRepeatLimit = -1
                            setHorizontallyScrolling(true)
                            isSingleLine = true
                            isSelected = true
                        }
                        paramRow.addView(paramValue)

                        container.addView(paramRow)
                    }
                }
            }
        }

        container.visibility = View.VISIBLE
    }

    private fun clearIsland() {
        binding.islandContainer.removeAllViews()
        binding.islandContainer.visibility = View.GONE
        lastRenderSignature = ""
    }

    fun fadeOut(onEnd: () -> Unit) {
        handler.removeCallbacksAndMessages(null)
        alphaAnimator?.cancel()
        alphaAnimator = null
        // 用静态快照替身代替 TextureView 参与退场动画：
        // TextureView 一旦参与 alpha/scale，render thread 每帧都要重采样 Surface 纹理而掉帧
        // （暂停推帧也消不掉这个合成成本）。抓取当前帧为静态 Bitmap 顶替，淡出几乎零成本。
        setupFadeSnapshot()
        // 暂停并隐藏真实视频，让它彻底退出动画
        try { mediaPlayer?.takeIf { it.isPlaying }?.pause() } catch (_: Exception) {}
        binding.thinkingVideo.visibility = View.INVISIBLE
        // 开启硬件加速层，让缩放动画在 GPU 上执行（此时子树只剩静态内容，可干净快照）
        binding.root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        // 原地弹出消失效果：缩放 + 淡出，不产生位移。
        // 快照替身作为 root 子 View，自动随 root 一起缩放淡出，得到平滑的视频淡出效果
        binding.root.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(250)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                // 动画结束后复位并释放硬件层
                binding.root.scaleX = 1f
                binding.root.scaleY = 1f
                binding.root.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            .start()
        handler.postDelayed({
            // 头像透明度复位（item 可能被复用）
            binding.avatar.alpha = 1f
            // 恢复视频可见性、移除快照，避免 item 复用时显示异常
            binding.thinkingVideo.visibility = View.VISIBLE
            removeFadeSnapshot()
            clearIsland()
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
            // 与 TextureView 完全重叠（无约束的子 View 默认布局在 (0,0)，用平移对齐）
            x = tv.x
            y = tv.y
            alpha = tv.alpha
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
        // 复位视频可见性：fadeOut 期间可能被设为 INVISIBLE，复用前必须恢复
        binding.thinkingVideo.visibility = View.VISIBLE
        // 移除退场快照替身，避免复用时残留
        removeFadeSnapshot()
        // 不清理 cachedTasks — 滑出再滑回时需要恢复
        // 但清理视图
        clearIsland()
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
