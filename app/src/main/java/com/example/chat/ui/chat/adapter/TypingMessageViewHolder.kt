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
import android.widget.FrameLayout
import android.view.animation.AccelerateDecelerateInterpolator
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.widget.TaskCardView
import com.example.chat.ui.chat.widget.TaskStackContainer
import com.example.chat.ui.chat.widget.TaskStateManager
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

    /** 内嵌灵动岛容器 */
    private var embeddedIslandContainer: TaskStackContainer? = null

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
        /** 淡出持续时间 */
        private const val FADE_OUT_MS = 600L
        /** 淡入持续时间 */
        private const val FADE_IN_MS = 500L
        /** 在视频结束前多久开始淡出（需 > FADE_OUT_MS 以确保淡出在循环前完成） */
        private const val FADE_OUT_START_OFFSET_MS = 800L
    }

    /**
     * 安排淡出检测：在视频接近结尾时触发淡出
     * 使用单次 postDelayed 替代持续轮询 isPlaying
     *
     * 循环机制：isLooping = false + OnCompletionListener + seekTo(0)
     * 淡出完成后保持 alpha = 0，循环切换时卡顿帧不可见；
     * seek 完成后再淡入，避免 crossfade 时序问题导致卡顿帧暴露
     */
    private fun scheduleFadeOutCheck() {
        val mp = mediaPlayer ?: return
        val dur = videoDuration
        if (dur <= 0) return

        try {
            val pos = mp.currentPosition.toLong()
            val remaining = dur - pos - FADE_OUT_START_OFFSET_MS
            if (remaining > 0) {
                handler.postDelayed({
                    // 在视频接近结尾时淡出，循环切换期间 alpha=0 隐藏卡顿帧
                    animateAlpha(binding.thinkingVideo.alpha, 0f, FADE_OUT_MS)
                }, remaining)
            } else {
                // 已经在淡出区间，直接开始淡出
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
                // 视频播放完成时 seekTo 开头，循环切换期间 alpha=0 隐藏卡顿帧
                setOnCompletionListener { mp ->
                    mp.seekTo(0)
                }
                // seek 完成后开始播放并淡入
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
                override fun onAnimationEnd(animation: Animator) {
                    alphaAnimator = null
                }
            })
            start()
        }
    }

    /**
     * 更新内嵌灵动岛的任务状态
     *
     * 有任务时创建/复用 TaskStackContainer 并显示；
     * 无任务时隐藏容器。
     */
    fun updateIsland(tasks: List<TaskStateManager.TaskState>) {
        if (tasks.isEmpty()) {
            clearIsland()
            return
        }

        // 确保 TaskStackContainer 已创建
        if (embeddedIslandContainer == null) {
            val container = TaskStackContainer(binding.root.context)
            embeddedIslandContainer = container
            binding.islandContainer.addView(container)
        }

        embeddedIslandContainer?.updateTasks(tasks)

        // 内嵌模式：根据 itemView 实际可用宽度动态计算卡片宽度
        // 已占用水平空间（item 内部）：avatar(38dp) + marginStart(8dp)
        //   + thinkingVideo(169dp) + islandContainer.marginStart(6dp) = 221dp
        val density = binding.root.context.resources.displayMetrics.density
        val occupiedDp = 221
        val occupiedPx = (occupiedDp * density).toInt()
        // 留 4dp 安全边距防止曲面屏/圆角截断
        val safetyMarginPx = (4 * density).toInt()

        val applyWidth = {
            val itemViewWidth = binding.root.width
            if (itemViewWidth > 0) {
                val embeddedWidthPx = (itemViewWidth - occupiedPx - safetyMarginPx)
                    .coerceAtMost((280 * density).toInt())
                    .coerceAtLeast((120 * density).toInt())
                for (i in 0 until (embeddedIslandContainer?.childCount ?: 0)) {
                    val child = embeddedIslandContainer?.getChildAt(i)
                    if (child is TaskCardView) {
                        child.setEmbeddedWidth(embeddedWidthPx)
                    }
                }
            }
        }

        if (binding.root.width > 0) {
            applyWidth()
        } else {
            binding.root.post { applyWidth() }
        }

        binding.islandContainer.visibility = View.VISIBLE
    }

    /**
     * 清理内嵌灵动岛
     */
    fun clearIsland() {
        embeddedIslandContainer?.let { container ->
            container.clearTasks()
        }
        binding.islandContainer.visibility = View.GONE
    }

    fun fadeOut(onEnd: () -> Unit) {
        handler.removeCallbacksAndMessages(null)
        alphaAnimator?.cancel()
        alphaAnimator = null
        // 隐藏内嵌灵动岛
        clearIsland()
        // 先淡出视频，再淡出整个 item
        // 用 Handler.postDelayed 兜底调用 onEnd，不依赖 ViewPropertyAnimator.withEndAction
        // （ViewPropertyAnimator 在 RecyclerView item view 上不可靠，item 布局变化时
        //  withEndAction 不会触发，导致 typing 永远常驻）
        binding.thinkingVideo.animate()
            .alpha(0f)
            .setDuration(200)
            .start()
        binding.root.animate()
            .alpha(0f)
            .setDuration(300)
            .start()
        handler.postDelayed({
            releasePlayer()
            onEnd()
        }, 300L)
    }

    fun unbind() {
        handler.removeCallbacksAndMessages(null)
        alphaAnimator?.cancel()
        alphaAnimator = null
        binding.root.animate().cancel()
        binding.root.alpha = 1f
        binding.thinkingVideo.alpha = 1f
        // 清理内嵌灵动岛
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
