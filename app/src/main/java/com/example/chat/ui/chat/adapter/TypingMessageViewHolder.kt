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
import android.view.animation.AccelerateDecelerateInterpolator
import coil.load
import coil.transform.CircleCropTransformation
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

    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastPosition = 0L
    private var isFadingOut = false
    private var alphaAnimator: ValueAnimator? = null

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
        private const val FADE_OUT_MS = 500L
        private const val FADE_IN_MS = 300L
        private const val CHECK_INTERVAL_MS = 60L
        private const val LOOP_DETECT_THRESHOLD_MS = 500L
        private const val FADE_OUT_START_OFFSET_MS = 600L
    }

    private val positionChecker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer ?: return
            try {
                if (!mp.isPlaying) { handler.postDelayed(this, CHECK_INTERVAL_MS); return }

                val pos = mp.currentPosition.toLong()
                val dur = mp.duration.toLong()
                if (dur <= 0) { handler.postDelayed(this, CHECK_INTERVAL_MS); return }

                // 接近结尾 → 淡出
                if (!isFadingOut && pos >= dur - FADE_OUT_START_OFFSET_MS) {
                    isFadingOut = true
                    animateAlpha(binding.thinkingVideo.alpha, 0f, FADE_OUT_MS)
                }

                // 位置大幅回落 → 循环发生，淡入
                if (isFadingOut && lastPosition > dur / 2 && pos < LOOP_DETECT_THRESHOLD_MS) {
                    isFadingOut = false
                    animateAlpha(binding.thinkingVideo.alpha, 1f, FADE_IN_MS)
                }

                lastPosition = pos
            } catch (_: Exception) {}
            handler.postDelayed(this, CHECK_INTERVAL_MS)
        }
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
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
                return
            }
        }
        binding.avatar.load(R.drawable.icon) { transformations(CircleCropTransformation()) }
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
        lastPosition = 0L
        isFadingOut = false
        try {
            val context = binding.root.context
            val uri = "android.resource://${context.packageName}/${R.raw.loading}".toUri()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(context, uri)
                setSurface(surface)
                isLooping = true
                setOnPreparedListener { mp ->
                    mp.start()
                    animateAlpha(0f, 1f, FADE_IN_MS)
                    handler.post(positionChecker)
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
        handler.removeCallbacks(positionChecker)
        alphaAnimator?.cancel()
        alphaAnimator = null
        binding.root.animate()
            .alpha(0f)
            .setDuration(300)
            .withEndAction { releasePlayer(); onEnd() }
            .start()
    }

    fun unbind() {
        handler.removeCallbacks(positionChecker)
        alphaAnimator?.cancel()
        alphaAnimator = null
        binding.root.animate().cancel()
        binding.root.alpha = 1f
        binding.thinkingVideo.alpha = 1f
        releasePlayer()
    }

    private fun releasePlayer() {
        handler.removeCallbacks(positionChecker)
        alphaAnimator?.cancel()
        alphaAnimator = null
        val player = mediaPlayer ?: return
        mediaPlayer = null
        isFadingOut = false
        lastPosition = 0L
        releaseExecutor.execute {
            try {
                if (player.isPlaying) player.stop()
                player.reset()
                player.release()
            } catch (_: Exception) {}
        }
    }
}
