package com.example.chat.ui.chat.player

import android.content.Context
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * 音频播放控制器
 * 管理语音消息的播放状态
 */
class AudioPlayerController(private val context: Context) {

    companion object {
        private const val TAG = "AudioPlayerController"
    }

    private var mediaPlayer: MediaPlayer? = null
    private var currentPlayingId: String? = null
    private val _playbackStates = mutableMapOf<String, MutableStateFlow<PlaybackState>>()

    /**
     * 获取指定消息的播放状态
     */
    fun getState(messageId: String): StateFlow<PlaybackState> {
        return _playbackStates.getOrPut(messageId) {
            MutableStateFlow(PlaybackState(messageId, isPlaying = false, duration = 0))
        }.asStateFlow()
    }

    /**
     * 播放/暂停切换
     */
    fun togglePlay(filePath: String, messageId: String) {
        val stateFlow = _playbackStates.getOrPut(messageId) {
            MutableStateFlow(PlaybackState(messageId, isPlaying = false, duration = 0))
        }

        if (currentPlayingId == messageId && mediaPlayer?.isPlaying == true) {
            // 当前正在播放，暂停
            pause(messageId)
        } else if (currentPlayingId == messageId && mediaPlayer?.isPlaying == false) {
            // 当前已暂停，恢复播放
            resume(messageId)
        } else {
            // 播放新音频
            play(filePath, messageId)
        }
    }

    /**
     * 播放音频
     */
    private fun play(filePath: String, messageId: String) {
        try {
            // 如果有其他音频在播放，先停止
            if (currentPlayingId != null && currentPlayingId != messageId) {
                stopCurrent()
            }

            val file = File(filePath)
            if (!file.exists()) {
                Log.e(TAG, "音频文件不存在: $filePath")
                return
            }

            if (mediaPlayer == null) {
                mediaPlayer = MediaPlayer()
            } else {
                mediaPlayer?.reset()
            }

            mediaPlayer?.apply {
                setDataSource(filePath)
                setOnPreparedListener {
                    // 准备完成后开始播放
                    start()
                    currentPlayingId = messageId

                    // 更新状态
                    val stateFlow = _playbackStates[messageId] ?: return@setOnPreparedListener
                    val duration = duration?.div(1000) ?: 0
                    stateFlow.value = PlaybackState(messageId, isPlaying = true, duration = duration)

                    Log.d(TAG, "开始播放: $messageId, 时长: ${duration}s")
                }
                setOnCompletionListener {
                    onPlaybackComplete(messageId)
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "播放错误: what=$what, extra=$extra")
                    onPlaybackError(messageId)
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "播放失败: ${e.message}", e)
        }
    }

    /**
     * 暂停播放
     */
    private fun pause(messageId: String) {
        mediaPlayer?.pause()

        val stateFlow = _playbackStates[messageId] ?: return
        stateFlow.value = stateFlow.value.copy(isPlaying = false)

        Log.d(TAG, "暂停播放: $messageId")
    }

    /**
     * 恢复播放
     */
    private fun resume(messageId: String) {
        mediaPlayer?.start()

        val stateFlow = _playbackStates[messageId] ?: return
        stateFlow.value = stateFlow.value.copy(isPlaying = true)

        Log.d(TAG, "恢复播放: $messageId")
    }

    /**
     * 停止当前播放
     */
    fun stop() {
        stopCurrent()
    }

    private fun stopCurrent() {
        mediaPlayer?.apply {
            if (isPlaying) {
                stop()
            }
            reset()
        }

        currentPlayingId?.let { id ->
            val stateFlow = _playbackStates[id] ?: return
            stateFlow.value = stateFlow.value.copy(isPlaying = false)
        }
        currentPlayingId = null
    }

    /**
     * 播放完成回调
     */
    private fun onPlaybackComplete(messageId: String) {
        Log.d(TAG, "播放完成: $messageId")

        val stateFlow = _playbackStates[messageId] ?: return
        stateFlow.value = stateFlow.value.copy(isPlaying = false)

        currentPlayingId = null
        mediaPlayer?.reset()
    }

    /**
     * 播放错误回调
     */
    private fun onPlaybackError(messageId: String) {
        val stateFlow = _playbackStates[messageId] ?: return
        stateFlow.value = stateFlow.value.copy(isPlaying = false)

        currentPlayingId = null
        mediaPlayer?.reset()
    }

    /**
     * 释放资源
     */
    fun release() {
        mediaPlayer?.release()
        mediaPlayer = null
        currentPlayingId = null
        _playbackStates.clear()
    }
}

/**
 * 播放状态
 */
data class PlaybackState(
    val messageId: String,
    val isPlaying: Boolean,
    val duration: Int  // 秒
)
