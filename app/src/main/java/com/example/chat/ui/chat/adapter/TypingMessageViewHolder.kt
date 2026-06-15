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
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.ui.chat.ChatUiMessage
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
    private var isFadingOut = false
    private var alphaAnimator: ValueAnimator? = null
    private var videoDuration = 0L

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
        /** 淡出持续时间 */
        private const val FADE_OUT_MS = 600L
        /** 淡入持续时间 */
        private const val FADE_IN_MS = 500L
        /** 在视频结束前多久开始淡出（需 > FADE_OUT_MS 以确保淡出在循环前完成） */
        private const val FADE_OUT_START_OFFSET_MS = 800L
        /** 淡出完成后到淡入开始的交叉区域（淡出还没完全结束时就开始淡入） */
        private const val CROSSFADE_OVERLAP_MS = 150L
    }

    /**
     * 视频循环时的淡入回调
     * 替代旧的 60ms positionChecker 轮询，避免 MediaPlayer native 日志轰炸
     *
     * 使用交叉淡入淡出（crossfade）：
     * 淡出尚未完全结束时就开始淡入，消除循环接缝处的黑屏间隙
     */
    private val onLoopFadeIn = Runnable {
        if (isFadingOut) {
            isFadingOut = false
            // 从当前 alpha 平滑过渡到 1.0，而非从 0 开始
            // 配合 CROSSFADE_OVERLAP_MS，淡入在淡出尚未完全结束时启动，
            // 实现交叉过渡，消除视觉间隙
            animateAlpha(binding.thinkingVideo.alpha, 1f, FADE_IN_MS)
        }
        // 重新安排淡出检测
        scheduleFadeOutCheck()
    }

    /**
     * 安排淡出检测：在视频接近结尾时触发淡出
     * 使用单次 postDelayed 替代持续轮询 isPlaying
     */
    private fun scheduleFadeOutCheck() {
        handler.removeCallbacks(onLoopFadeIn)
        val mp = mediaPlayer ?: return
        val dur = videoDuration
        if (dur <= 0) return

        try {
            val pos = mp.currentPosition.toLong()
            val remaining = dur - pos - FADE_OUT_START_OFFSET_MS
            if (remaining > 0) {
                // 在淡出触发点之前安排回调
                handler.postDelayed({
                    if (!isFadingOut) {
                        isFadingOut = true
                        animateAlpha(binding.thinkingVideo.alpha, 0f, FADE_OUT_MS)
                    }
                    // 交叉淡入淡出：淡出完成前 CROSSFADE_OVERLAP_MS 就启动淡入
                    // 这样淡入和淡出在时间上重叠，消除循环接缝的黑屏间隙
                    val fadeInDelay = (FADE_OUT_MS - CROSSFADE_OVERLAP_MS).coerceAtLeast(50)
                    handler.postDelayed(onLoopFadeIn, fadeInDelay)
                }, remaining)
            } else {
                // 已经在淡出区间，直接开始淡出
                if (!isFadingOut) {
                    isFadingOut = true
                    animateAlpha(binding.thinkingVideo.alpha, 0f, FADE_OUT_MS)
                }
                // 交叉淡入淡出
                val fadeInDelay = (FADE_OUT_MS - CROSSFADE_OVERLAP_MS).coerceAtLeast(50)
                handler.postDelayed(onLoopFadeIn, fadeInDelay)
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
        isFadingOut = false
        try {
            val context = binding.root.context
            val uri = "android.resource://${context.packageName}/${R.raw.loading}".toUri()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(context, uri)
                setSurface(surface)
                isLooping = true
                setOnPreparedListener { mp ->
                    videoDuration = mp.duration.toLong()
                    mp.start()
                    animateAlpha(0f, 1f, FADE_IN_MS)
                    // 开始淡出检测调度（替代旧的 60ms 轮询）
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

    fun fadeOut(onEnd: () -> Unit) {
        handler.removeCallbacks(onLoopFadeIn)
        alphaAnimator?.cancel()
        alphaAnimator = null
        // 先淡出视频，再淡出整个 item 并将高度收缩为 0
        // 淡出完成后不再触发 RecyclerView 的移除动画，由调用方在 submitList 前禁用 ItemAnimator
        binding.thinkingVideo.animate()
            .alpha(0f)
            .setDuration(200)
            .withEndAction {
                releasePlayer()
            }
            .start()
        binding.root.animate()
            .alpha(0f)
            .setDuration(300)
            .withEndAction {
                // 将 item 高度收缩为 0，避免 submitList 移除时的高度跳变
                binding.root.layoutParams = binding.root.layoutParams.apply {
                    height = 0
                }
                binding.root.requestLayout()
                onEnd()
            }
            .start()
    }

    fun unbind() {
        handler.removeCallbacks(onLoopFadeIn)
        alphaAnimator?.cancel()
        alphaAnimator = null
        binding.root.animate().cancel()
        binding.root.alpha = 1f
        binding.thinkingVideo.alpha = 1f
        // 恢复高度为 wrap_content，防止 fadeOut 收缩为 0 后 ViewHolder 复用异常
        binding.root.layoutParams = binding.root.layoutParams.apply {
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
        releasePlayer()
    }

    private fun releasePlayer() {
        handler.removeCallbacks(onLoopFadeIn)
        alphaAnimator?.cancel()
        alphaAnimator = null
        val player = mediaPlayer ?: return
        mediaPlayer = null
        isFadingOut = false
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
