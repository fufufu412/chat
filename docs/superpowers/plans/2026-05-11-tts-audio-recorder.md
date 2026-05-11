# TTS 音频累积与语音消息组件实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在启用 TTS 后，将 TTS 生成的音频流累积保存为 WAV 文件，并在聊天界面中以类似微信语音消息的简约组件展示，支持播放控制和长按查看文本。

**Architecture:**
- 创建 `TTSAudioRecorder` 服务监听 TTS 音频流，累积 PCM 数据并封装为 WAV 格式保存
- 创建 `AudioPlayerController` 管理音频播放状态，支持多消息独立播放
- 创建 `VoiceMessageViewHolder` 展示语音消息气泡，支持播放动画和长按显示文本

**Tech Stack:** Kotlin, Android MediaCodec/WAV, MediaPlayer, StateFlow, ViewBinding

---

## 文件结构

### 新增文件
1. `app/src/main/java/com/example/chat/infra/tts/TTSAudioRecorder.kt` - 音频累积保存服务
2. `app/src/main/java/com/example/chat/ui/chat/player/AudioPlayerController.kt` - 音频播放控制器
3. `app/src/main/res/layout/item_message_voice.xml` - 语音消息布局
4. `app/src/main/res/drawable/ic_voice_wave_small.xml` - 小声波图标
5. `app/src/main/res/drawable/ic_voice_wave_medium.xml` - 中声波图标
6. `app/src/main/res/drawable/ic_voice_wave_large.xml` - 大声波图标
7. `app/src/main/res/drawable/bg_voice_message.xml` - 语音消息背景

### 修改文件
1. `app/src/main/java/com/example/chat/infra/tts/DoubaoTTSService.kt` - 添加音频数据回调接口
2. `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt` - 添加音频消息类型和字段
3. `app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt` - 添加 VoiceMessageViewHolder
4. `app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt` - 添加 TTS 音频保留配置
5. `app/src/main/java/com/example/chat/ui/settings/helpers/DataManagementHelper.kt` - 添加清理功能

---

## Task 1: 创建声波图标资源

**Files:**
- Create: `app/src/main/res/drawable/ic_voice_wave_small.xml`
- Create: `app/src/main/res/drawable/ic_voice_wave_medium.xml`
- Create: `app/src/main/res/drawable/ic_voice_wave_large.xml`
- Create: `app/src/main/res/drawable/bg_voice_message.xml`

- [ ] **Step 1: 创建小声波图标**

```xml
<!-- ic_voice_wave_small.xml -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="4dp"
    android:height="12dp"
    android:viewportWidth="4"
    android:viewportHeight="12">
    <path
        android:pathData="M2,0L2,12"
        android:strokeWidth="3"
        android:strokeColor="#666666"
        android:strokeLineCap="round"/>
</vector>
```

- [ ] **Step 2: 创建中声波图标**

```xml
<!-- ic_voice_wave_medium.xml -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="4dp"
    android:height="16dp"
    android:viewportWidth="4"
    android:viewportHeight="16">
    <path
        android:pathData="M2,2L2,14"
        android:strokeWidth="3"
        android:strokeColor="#666666"
        android:strokeLineCap="round"/>
</vector>
```

- [ ] **Step 3: 创建大声波图标**

```xml
<!-- ic_voice_wave_large.xml -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="4dp"
    android:height="20dp"
    android:viewportWidth="4"
    android:viewportHeight="20">
    <path
        android:pathData="M2,3L2,17"
        android:strokeWidth="3"
        android:strokeColor="#666666"
        android:strokeLineCap="round"/>
</vector>
```

- [ ] **Step 4: 创建语音消息背景**

```xml
<!-- bg_voice_message.xml -->
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E8E8E8"/>
    <corners android:radius="16dp"/>
    <padding
        android:left="12dp"
        android:top="8dp"
        android:right="12dp"
        android:bottom="8dp"/>
</shape>
```

- [ ] **Step 5: Commit**

```bash
git add app/src/main/res/drawable/ic_voice_wave_small.xml \
        app/src/main/res/drawable/ic_voice_wave_medium.xml \
        app/src/main/res/drawable/ic_voice_wave_large.xml \
        app/src/main/res/drawable/bg_voice_message.xml
git commit -m "feat: add voice message drawable resources"
```

---

## Task 2: 创建语音消息布局

**Files:**
- Create: `app/src/main/res/layout/item_message_voice.xml`

- [ ] **Step 1: 创建语音消息布局文件**

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- item_message_voice.xml -->
<androidx.constraintlayout.widget.ConstraintLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:padding="8dp">

    <!-- 时间戳 -->
    <TextView
        android:id="@+id/textTime"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:textColor="#999999"
        android:textSize="12sp"
        android:visibility="gone"
        app:layout_constraintTop_toTopOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintEnd_toEndOf="parent"
        tools:text="12:30"
        tools:visibility="visible"/>

    <!-- Bot 头像 -->
    <ImageView
        android:id="@+id/imageBotAvatar"
        android:layout_width="36dp"
        android:layout_height="36dp"
        android:layout_marginTop="8dp"
        android:layout_marginStart="8dp"
        android:visibility="visible"
        app:layout_constraintTop_toBottomOf="@id/textTime"
        app:layout_constraintStart_toStartOf="parent"
        tools:src="@drawable/icon"/>

    <!-- 语音消息容器 -->
    <FrameLayout
        android:id="@+id/voiceContainer"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginStart="8dp"
        android:layout_marginTop="8dp"
        android:background="@drawable/bg_voice_message"
        android:minWidth="80dp"
        android:paddingStart="12dp"
        android:paddingTop="10dp"
        android:paddingEnd="12dp"
        android:paddingBottom="10dp"
        app:layout_constraintTop_toBottomOf="@id/textTime"
        app:layout_constraintStart_toEndOf="@id/imageBotAvatar"
        app:layout_constrainedWidth="true">

        <LinearLayout
            android:id="@+id/voiceContent"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:gravity="center_vertical"
            android:orientation="horizontal">

            <!-- 声波图标组 -->
            <LinearLayout
                android:id="@+id/waveContainer"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:gravity="center_vertical"
                android:orientation="horizontal">

                <ImageView
                    android:id="@+id/wave1"
                    android:layout_width="4dp"
                    android:layout_height="12dp"
                    android:src="@drawable/ic_voice_wave_small"
                    android:alpha="0.6"/>

                <ImageView
                    android:id="@+id/wave2"
                    android:layout_width="4dp"
                    android:layout_height="16dp"
                    android:layout_marginStart="2dp"
                    android:src="@drawable/ic_voice_wave_medium"
                    android:alpha="0.8"/>

                <ImageView
                    android:id="@+id/wave3"
                    android:layout_width="4dp"
                    android:layout_height="20dp"
                    android:layout_marginStart="2dp"
                    android:src="@drawable/ic_voice_wave_large"
                    android:alpha="1.0"/>
            </LinearLayout>

            <!-- 时长显示 -->
            <TextView
                android:id="@+id/textDuration"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="8dp"
                android:textColor="#666666"
                android:textSize="14sp"
                tools:text="01:23"/>
        </LinearLayout>

        <!-- 长按显示的文本覆盖层 -->
        <LinearLayout
            android:id="@+id/textOverlay"
            android:layout_width="match_parent"
            android:layout_height="match_parent"
            android:background="#F5F5F5"
            android:orientation="vertical"
            android:padding="8dp"
            android:visibility="gone">

            <ScrollView
                android:layout_width="match_parent"
                android:layout_height="match_parent">

                <TextView
                    android:id="@+id/textContent"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:textColor="#333333"
                    android:textSize="14sp"
                    tools:text="这是语音消息对应的文本内容"/>
            </ScrollView>
        </LinearLayout>
    </FrameLayout>

</androidx.constraintlayout.widget.ConstraintLayout>
```

- [ ] **Step 2: Commit**

```bash
git add app/src/main/res/layout/item_message_voice.xml
git commit -m "feat: add voice message layout"
```

---

## Task 3: 创建 TTSAudioRecorder 服务

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/tts/TTSAudioRecorder.kt`

- [ ] **Step 1: 创建 TTSAudioRecorder 类**

```kotlin
package com.example.chat.infra.tts

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TTS 音频累积保存服务
 * 监听 TTS 音频流，累积 PCM 数据并封装为 WAV 格式保存
 */
class TTSAudioRecorder(private val context: Context) {

    companion object {
        private const val TAG = "TTSAudioRecorder"

        // WAV 文件头参数（与 DoubaoTTSService 一致）
        private const val SAMPLE_RATE = 24000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16

        // 音频目录
        private const val AUDIO_DIR = "tts_audio"
    }

    private var pcmBuffer = ByteArrayOutputStream()
    private var currentSessionId: String? = null
    private var startTime: Long = 0
    private var callback: Callback? = null

    interface Callback {
        fun onAudioSaved(sessionId: String, filePath: String, durationSeconds: Int)
        fun onError(sessionId: String, error: String)
    }

    fun setCallback(callback: Callback?) {
        this.callback = callback
    }

    /**
     * 开始累积音频
     */
    fun startSession(sessionId: String) {
        Log.d(TAG, "开始音频会话: $sessionId")
        pcmBuffer.reset()
        currentSessionId = sessionId
        startTime = System.currentTimeMillis()
    }

    /**
     * 接收 PCM 音频数据
     */
    fun appendAudioData(pcmData: ByteArray) {
        if (currentSessionId != null) {
            pcmBuffer.write(pcmData, 0, pcmData.size)
            Log.d(TAG, "累积音频数据: ${pcmData.size} bytes, 总计: ${pcmBuffer.size()} bytes")
        }
    }

    /**
     * 结束累积，保存为 WAV 文件
     */
    suspend fun finishSession(): AudioResult? = withContext(Dispatchers.IO) {
        val sessionId = currentSessionId ?: return@withContext null

        try {
            val pcmData = pcmBuffer.toByteArray()
            if (pcmData.isEmpty()) {
                Log.w(TAG, "音频数据为空，跳过保存")
                currentSessionId = null
                return@withContext null
            }

            // 计算时长
            val durationSeconds = calculateDuration(pcmData.size)

            // 创建音频目录
            val audioDir = File(context.filesDir, AUDIO_DIR)
            if (!audioDir.exists()) {
                audioDir.mkdirs()
            }

            // 保存为 WAV 文件
            val file = File(audioDir, "$sessionId.wav")
            saveAsWav(file, pcmData)

            Log.d(TAG, "音频保存成功: ${file.absolutePath}, 时长: ${durationSeconds}s")

            // 回调通知
            callback?.onAudioSaved(sessionId, file.absolutePath, durationSeconds)

            AudioResult(
                filePath = file.absolutePath,
                durationSeconds = durationSeconds,
                fileSize = file.length()
            )
        } catch (e: Exception) {
            Log.e(TAG, "保存音频失败: ${e.message}", e)
            callback?.onError(sessionId, e.message ?: "Unknown error")
            null
        } finally {
            currentSessionId = null
            pcmBuffer.reset()
        }
    }

    /**
     * 取消当前会话
     */
    fun cancelSession() {
        Log.d(TAG, "取消音频会话: $currentSessionId")
        currentSessionId = null
        pcmBuffer.reset()
    }

    /**
     * 清理旧文件
     */
    fun cleanupOldFiles(maxRetention: Int) {
        if (maxRetention <= 0) return

        val audioDir = File(context.filesDir, AUDIO_DIR)
        if (!audioDir.exists()) return

        val files = audioDir.listFiles()?.sortedByDescending { it.lastModified() }
        if (files != null && files.size > maxRetention) {
            files.drop(maxRetention).forEach { file ->
                if (file.delete()) {
                    Log.d(TAG, "删除旧音频文件: ${file.name}")
                }
            }
        }
    }

    /**
     * 清理所有音频文件
     */
    fun clearAllFiles() {
        val audioDir = File(context.filesDir, AUDIO_DIR)
        if (audioDir.exists()) {
            audioDir.listFiles()?.forEach { it.delete() }
            Log.d(TAG, "已清理所有 TTS 音频文件")
        }
    }

    /**
     * 获取音频文件总数
     */
    fun getAudioFileCount(): Int {
        val audioDir = File(context.filesDir, AUDIO_DIR)
        return audioDir.listFiles()?.size ?: 0
    }

    /**
     * 获取音频文件总大小（字节）
     */
    fun getAudioFilesTotalSize(): Long {
        val audioDir = File(context.filesDir, AUDIO_DIR)
        return audioDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    /**
     * 计算 PCM 数据时长（秒）
     */
    private fun calculateDuration(pcmSize: Int): Int {
        // PCM 16bit 单声道: 每秒字节数 = 采样率 * 2
        val bytesPerSecond = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        return pcmSize / bytesPerSecond
    }

    /**
     * 保存为 WAV 文件
     */
    private fun saveAsWav(file: File, pcmData: ByteArray) {
        FileOutputStream(file).use { fos ->
            // 写入 WAV 头
            val header = createWavHeader(pcmData.size)
            fos.write(header)

            // 写入 PCM 数据
            fos.write(pcmData)
        }
    }

    /**
     * 创建 WAV 文件头
     */
    private fun createWavHeader(pcmSize: Int): ByteArray {
        val header = ByteArray(44)
        val buffer = ByteBuffer.wrap(header)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + pcmSize)  // 文件大小 - 8
        buffer.put("WAVE".toByteArray())

        // fmt chunk
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)  // fmt chunk 大小
        buffer.putShort(1)  // 音频格式 (1 = PCM)
        buffer.putShort(CHANNELS.toShort())
        buffer.putInt(SAMPLE_RATE)
        buffer.putInt(SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8))  // 字节率
        buffer.putShort((CHANNELS * (BITS_PER_SAMPLE / 8)).toShort())  // 块对齐
        buffer.putShort(BITS_PER_SAMPLE.toShort())

        // data chunk
        buffer.put("data".toByteArray())
        buffer.putInt(pcmSize)

        return header
    }
}

/**
 * 音频保存结果
 */
data class AudioResult(
    val filePath: String,      // WAV 文件路径
    val durationSeconds: Int,  // 音频时长（秒）
    val fileSize: Long         // 文件大小
)
```

- [ ] **Step 2: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/tts/TTSAudioRecorder.kt
git commit -m "feat: add TTSAudioRecorder for accumulating TTS audio"
```

---

## Task 4: 创建 AudioPlayerController

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/player/AudioPlayerController.kt`

- [ ] **Step 1: 创建音频播放控制器**

```kotlin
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
        } else {
            // 播放新音频或继续播放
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
                prepare()
                setOnCompletionListener {
                    onPlaybackComplete(messageId)
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "播放错误: what=$what, extra=$extra")
                    onPlaybackError(messageId)
                    true
                }
                start()
            }

            currentPlayingId = messageId

            // 更新状态
            val stateFlow = _playbackStates[messageId] ?: return
            val duration = mediaPlayer?.duration?.div(1000) ?: 0
            stateFlow.value = PlaybackState(messageId, isPlaying = true, duration = duration)

            Log.d(TAG, "开始播放: $messageId, 时长: ${duration}s")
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
```

- [ ] **Step 2: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/player/AudioPlayerController.kt
git commit -m "feat: add AudioPlayerController for voice message playback"
```

---

## Task 5: 修改 ChatUiState 添加音频字段

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt`

- [ ] **Step 1: 在 ChatUiMessage 中添加音频相关字段**

找到 `ChatUiMessage` 数据类，添加以下字段：

```kotlin
data class ChatUiMessage(
    val id: String,
    val sender: Sender,
    val type: String,  // TEXT, VOICE, IMAGE, EMOJI, MULTI, VOICE_CALL, TTS_AUDIO
    val content: String,
    val timestamp: Long,
    val intent: IntentType? = null,
    val imageUrl: String? = null,
    val localImageUri: String? = null,
    val emojis: List<String>? = null,
    val hideTextInBubble: Boolean = false,
    val quotedMessage: QuotedMessage? = null,
    val logMessageId: String? = null,
    val voiceCallMetadata: VoiceCallMetadata? = null,

    // TTS 音频信息（新增）
    val audioFilePath: String? = null,  // WAV 文件路径
    val audioDuration: Int = 0,          // 音频时长（秒）
    val isAudioLoading: Boolean = false  // 是否正在生成音频
)
```

- [ ] **Step 2: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt
git commit -m "feat: add audio fields to ChatUiMessage for TTS audio messages"
```

---

## Task 6: 修改 DoubaoTTSService 添加音频回调

**Files:**
- Modify: `app/src/main/java/com/example/chat/infra/tts/DoubaoTTSService.kt`

- [ ] **Step 1: 添加音频数据回调接口**

在 `DoubaoTTSService` 类中添加：

```kotlin
// 在类属性区域添加
private var audioDataCallback: ((ByteArray) -> Unit)? = null

/**
 * 设置音频数据回调
 * 回调会在每次收到音频数据时触发，用于 TTSAudioRecorder 累积音频
 */
fun setAudioDataCallback(callback: ((ByteArray) -> Unit)?) {
    this.audioDataCallback = callback
}
```

- [ ] **Step 2: 在音频处理位置调用回调**

找到 `onMessage` 方法中的音频处理逻辑，在 `playAudioChunk(result)` 之前添加回调：

```kotlin
override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
    Log.d(TAG, "===> 收到二进制消息: ${bytes.size} bytes")
    try {
        val result = handleServerMessageStreaming(bytes.toByteArray())
        if (result != null && result.isNotEmpty()) {
            audioReceived = true
            // 回调音频数据给 Recorder（新增）
            audioDataCallback?.invoke(result)
            // 直接播放
            playAudioChunk(result)
        }
        // ... 后续代码保持不变
    } catch (e: Exception) {
        Log.e(TAG, "===> 处理服务器消息失败: ${e.message}", e)
    }
}
```

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/tts/DoubaoTTSService.kt
git commit -m "feat: add audio data callback to DoubaoTTSService"
```

---

## Task 7: 创建 VoiceMessageViewHolder

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt`

- [ ] **Step 1: 添加 VIEW_TYPE_TTS_AUDIO 常量**

在 `companion object` 中添加：

```kotlin
companion object {
    private const val VIEW_TYPE_USER = 0
    private const val VIEW_TYPE_BOT = 1
    private const val VIEW_TYPE_TYPING = 2
    private const val VIEW_TYPE_IMAGE_GEN_LOADING = 3
    private const val VIEW_TYPE_VOICE_CALL_USER = 4
    private const val VIEW_TYPE_VOICE_CALL_BOT = 5
    private const val VIEW_TYPE_TTS_AUDIO = 6  // 新增
    // ...
}
```

- [ ] **Step 2: 修改 getItemViewType 方法**

```kotlin
override fun getItemViewType(position: Int): Int {
    val message = getItem(position)
    return when {
        message.type == "IMAGE_GEN_LOADING" -> VIEW_TYPE_IMAGE_GEN_LOADING
        message.type == "VOICE_CALL" && message.sender == Sender.USER -> VIEW_TYPE_VOICE_CALL_USER
        message.type == "VOICE_CALL" && message.sender == Sender.BOT -> VIEW_TYPE_VOICE_CALL_BOT
        message.type == "TTS_AUDIO" -> VIEW_TYPE_TTS_AUDIO  // 新增
        message.sender == Sender.USER -> VIEW_TYPE_USER
        message.sender == Sender.BOT -> VIEW_TYPE_BOT
        message.sender == Sender.TYPING -> VIEW_TYPE_TYPING
        else -> VIEW_TYPE_BOT
    }
}
```

- [ ] **Step 3: 在 onCreateViewHolder 中添加 TTS_AUDIO 类型处理**

```kotlin
override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
    return when (viewType) {
        VIEW_TYPE_USER -> {
            // ... 现有代码
        }
        // ... 其他类型
        VIEW_TYPE_TTS_AUDIO -> {
            val binding = ItemMessageVoiceBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            VoiceMessageViewHolder(binding, audioPlayerController)
        }
        else -> {
            // ... 现有代码
        }
    }
}
```

- [ ] **Step 4: 在 onBindViewHolder 中添加 TTS_AUDIO 类型处理**

```kotlin
override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
    val message = getItem(position)
    val showTimestamp = shouldShowTimestamp(position)

    when (holder) {
        is UserMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath)
        is BotMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)
        is TypingMessageViewHolder -> holder.bind(message)
        is ImageGenLoadingViewHolder -> holder.bind(message)
        is VoiceCallMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath, botAvatarPath)
        is VoiceMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)  // 新增
    }
}
```

- [ ] **Step 5: 添加 audioPlayerController 属性和构造参数**

```kotlin
class ChatMessageAdapter(
    private val onImageClick: ((String) -> Unit)? = null,
    private val onBotImageClick: ((String) -> Unit)? = null,
    private val onBotMessageDoubleClick: ((String) -> Unit)? = null,
    private val onQuoteMessage: ((ChatUiMessage) -> Unit)? = null,
    private val onQuoteClick: ((QuotedMessage) -> Unit)? = null,
    private var userAvatarPath: String? = null,
    private var botAvatarPath: String? = null,
    private val audioPlayerController: AudioPlayerController? = null  // 新增
) : ListAdapter<ChatUiMessage, RecyclerView.ViewHolder>(DiffCallback()) {
    // ...
}
```

- [ ] **Step 6: 创建 VoiceMessageViewHolder 类**

```kotlin
/**
 * TTS 语音消息 ViewHolder
 */
class VoiceMessageViewHolder(
    private val binding: ItemMessageVoiceBinding,
    private val audioPlayerController: AudioPlayerController?
) : RecyclerView.ViewHolder(binding.root) {

    private var waveAnimationJob: kotlinx.coroutines.Job? = null
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob()
    )

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        val audioPath = message.audioFilePath

        // 时间戳
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        // Bot 头像
        if (botAvatarPath != null) {
            val avatarFile = java.io.File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.imageBotAvatar.load(avatarFile) {
                    crossfade(true)
                    transformations(coil.transform.CircleCropTransformation())
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
                binding.imageBotAvatar.isVisible = true
            } else {
                binding.imageBotAvatar.isVisible = false
            }
        } else {
            binding.imageBotAvatar.isVisible = false
        }

        // 时长显示
        val duration = message.audioDuration
        binding.textDuration.text = formatDuration(duration)

        // 加载状态
        if (message.isAudioLoading) {
            binding.voiceContainer.isEnabled = false
            binding.textDuration.text = "生成中..."
        } else if (audioPath != null) {
            binding.voiceContainer.isEnabled = true

            // 点击播放/暂停
            binding.voiceContainer.setOnClickListener {
                audioPlayerController?.togglePlay(audioPath, message.id)
            }

            // 长按显示文本
            binding.voiceContainer.setOnLongClickListener {
                showTextOverlay(message.content)
                true
            }
        }

        // 观察播放状态
        audioPlayerController?.getState(message.id)?.let { stateFlow ->
            // 注意：在 ViewHolder 中需要正确管理生命周期
            // 这里简化处理，实际项目中应该使用 LifecycleOwner
            scope.launch {
                stateFlow.collect { state ->
                    if (state.isPlaying) {
                        startWaveAnimation()
                    } else {
                        stopWaveAnimation()
                    }
                }
            }
        }
    }

    private fun formatDuration(seconds: Int): String {
        val minutes = seconds / 60
        val secs = seconds % 60
        return String.format("%02d:%02d", minutes, secs)
    }

    private fun startWaveAnimation() {
        waveAnimationJob?.cancel()
        waveAnimationJob = scope.launch {
            var index = 0
            while (true) {
                // 轮流高亮声波图标
                binding.wave1.alpha = if (index == 0) 1.0f else 0.4f
                binding.wave2.alpha = if (index == 1) 1.0f else 0.6f
                binding.wave3.alpha = if (index == 2) 1.0f else 0.8f
                index = (index + 1) % 3
                kotlinx.coroutines.delay(200)
            }
        }
    }

    private fun stopWaveAnimation() {
        waveAnimationJob?.cancel()
        waveAnimationJob = null
        // 恢复默认状态
        binding.wave1.alpha = 0.6f
        binding.wave2.alpha = 0.8f
        binding.wave3.alpha = 1.0f
    }

    private fun showTextOverlay(text: String) {
        binding.textContent.text = text
        binding.textOverlay.isVisible = true

        // 点击其他地方隐藏
        binding.root.setOnClickListener {
            binding.textOverlay.isVisible = false
            binding.root.setOnClickListener(null)
        }
    }

    fun unbind() {
        waveAnimationJob?.cancel()
        waveAnimationJob = null
    }
}
```

- [ ] **Step 7: 添加 import 语句**

```kotlin
import com.example.chat.databinding.ItemMessageVoiceBinding
import com.example.chat.ui.chat.player.AudioPlayerController
import kotlinx.coroutines.launch
```

- [ ] **Step 8: 在 onViewRecycled 中添加清理**

```kotlin
override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
    super.onViewRecycled(holder)
    when (holder) {
        is UserMessageViewHolder -> holder.unbind()
        is TypingMessageViewHolder -> holder.unbind()
        is ImageGenLoadingViewHolder -> holder.unbind()
        is VoiceMessageViewHolder -> holder.unbind()  // 新增
    }
}
```

- [ ] **Step 9: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt
git commit -m "feat: add VoiceMessageViewHolder for TTS audio messages"
```

---

## Task 8: 添加 TTS 音频存储配置

**Files:**
- Modify: `app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt`

- [ ] **Step 1: 在 PreferencesStorage 中添加 TTS 音频配置**

在 `PreferencesStorage` 类中添加：

```kotlin
// TTS 音频累积功能开关
var ttsAudioAccumulationEnabled: Boolean
    get() = prefs.getBoolean(KEY_TTS_AUDIO_ACCUMULATION_ENABLED, false)
    set(value) = prefs.edit().putBoolean(KEY_TTS_AUDIO_ACCUMULATION_ENABLED, value).apply()

// TTS 音频最大保留条数
var ttsAudioMaxRetention: Int
    get() = prefs.getInt(KEY_TTS_AUDIO_MAX_RETENTION, 100)
    set(value) = prefs.edit().putInt(KEY_TTS_AUDIO_MAX_RETENTION, value).apply()
```

- [ ] **Step 2: 添加常量**

在 `PreferencesStorage` 的 `companion object` 中添加：

```kotlin
companion object {
    // ... 现有常量
    private const val KEY_TTS_AUDIO_ACCUMULATION_ENABLED = "tts_audio_accumulation_enabled"
    private const val KEY_TTS_AUDIO_MAX_RETENTION = "tts_audio_max_retention"
    // ...
}
```

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt
git commit -m "feat: add TTS audio storage configuration to PreferencesStorage"
```

---

## Task 9: 添加 TTS 音频清理功能

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/settings/helpers/DataManagementHelper.kt`

- [ ] **Step 1: 添加 TTSAudioRecorder 依赖**

```kotlin
class DataManagementHelper(
    private val activity: AppCompatActivity,
    private val chatDatabase: ChatDatabase,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val roleManager: RoleManager,
    private val ttsAudioRecorder: TTSAudioRecorder? = null  // 新增
) {
    // ...
}
```

- [ ] **Step 2: 添加 TTS 音频管理方法**

```kotlin
/**
 * 显示 TTS 音频管理弹窗
 */
fun showTTSAudioManagementDialog() {
    val fileCount = ttsAudioRecorder?.getAudioFileCount() ?: 0
    val totalSize = ttsAudioRecorder?.getAudioFilesTotalSize() ?: 0L
    val sizeInMB = String.format("%.2f", totalSize / (1024.0 * 1024.0))

    ModernDialogHelper.showOptionsDialog(
        context = activity,
        title = "TTS 音频管理",
        message = "当前保存 $fileCount 条音频，共 ${sizeInMB}MB",
        items = arrayOf("立即清理所有音频")
    ) { which ->
        when (which) {
            0 -> showConfirmClearAllTTSAudio()
        }
    }
}

private fun showConfirmClearAllTTSAudio() {
    if (activity.isFinishing || activity.isDestroyed) return

    ModernDialogHelper.showConfirmDialog(
        context = activity,
        title = "确认清理",
        message = "确定要清理所有 TTS 音频文件吗？此操作不可撤销。",
        confirmText = "清理"
    ) {
        ttsAudioRecorder?.clearAllFiles()
        showToast("已清理所有 TTS 音频文件")
    }
}
```

- [ ] **Step 3: 添加 import**

```kotlin
import com.example.chat.infra.tts.TTSAudioRecorder
```

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/settings/helpers/DataManagementHelper.kt
git commit -m "feat: add TTS audio cleanup functionality to DataManagementHelper"
```

---

## Task 10: 集成到 ChatViewModel

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt`

- [ ] **Step 1: 添加 TTSAudioRecorder 和 AudioPlayerController 依赖**

在 `ChatViewModel` 类中添加属性：

```kotlin
private val ttsAudioRecorder: TTSAudioRecorder = TTSAudioRecorder(application)
private val audioPlayerController: AudioPlayerController = AudioPlayerController(application)
```

- [ ] **Step 2: 设置 TTS 音频回调**

在 init 块或适当位置添加：

```kotlin
init {
    // 设置 TTS 音频累积回调
    ttsService.setAudioDataCallback { pcmData ->
        ttsAudioRecorder.appendAudioData(pcmData)
    }
}
```

- [ ] **Step 3: 在 TTS 播放时启动音频累积**

找到 TTS 播放相关逻辑，在 `speak()` 调用前添加：

```kotlin
// 开始音频累积
val messageId = generateMessageId()  // 使用实际的消息 ID
ttsAudioRecorder.startSession(messageId)
```

- [ ] **Step 4: 在 TTS 播放完成后保存音频**

在 TTS 播放完成的回调中添加：

```kotlin
viewModelScope.launch {
    val result = ttsAudioRecorder.finishSession()
    if (result != null) {
        // 更新消息，添加音频信息
        updateMessageWithAudio(messageId, result)
    }
}
```

- [ ] **Step 5: 添加辅助方法**

```kotlin
private fun updateMessageWithAudio(messageId: String, result: AudioResult) {
    _uiState.update { state ->
        val updatedMessages = state.messages.map { message ->
            if (message.id == messageId) {
                message.copy(
                    audioFilePath = result.filePath,
                    audioDuration = result.durationSeconds,
                    isAudioLoading = false
                )
            } else {
                message
            }
        }
        state.copy(messages = updatedMessages)
    }
}
```

- [ ] **Step 6: 清理资源**

在 `onCleared()` 中添加：

```kotlin
override fun onCleared() {
    super.onCleared()
    audioPlayerController.release()
    ttsAudioRecorder.cancelSession()
}
```

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat: integrate TTSAudioRecorder and AudioPlayerController in ChatViewModel"
```

---

## Task 11: 在 ChatActivity 中传递 AudioPlayerController

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt`

- [ ] **Step 1: 从 ViewModel 获取 AudioPlayerController**

在创建 Adapter 时传递 controller：

```kotlin
// 在创建 adapter 的位置
val audioPlayerController = viewModel.getAudioPlayerController()
adapter = ChatMessageAdapter(
    onImageClick = { /* ... */ },
    onBotImageClick = { /* ... */ },
    onBotMessageDoubleClick = { /* ... */ },
    onQuoteMessage = { /* ... */ },
    onQuoteClick = { /* ... */ },
    audioPlayerController = audioPlayerController
)
```

- [ ] **Step 2: 在 ChatViewModel 中添加 getter**

```kotlin
fun getAudioPlayerController(): AudioPlayerController = audioPlayerController
```

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt \
        app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat: pass AudioPlayerController to ChatMessageAdapter"
```

---

## Task 12: 创建 TTS 音频消息

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt`

- [ ] **Step 1: 在 Bot 回复时创建 TTS_AUDIO 类型消息**

找到 Bot 回复消息创建的位置，当 TTS 启用时创建 TTS_AUDIO 类型消息：

```kotlin
// 当 TTS 启用时，创建 TTS_AUDIO 类型消息
val message = if (uiState.value.ttsEnabled) {
    ChatUiMessage(
        id = messageId,
        sender = Sender.BOT,
        type = "TTS_AUDIO",
        content = responseText,
        timestamp = System.currentTimeMillis(),
        isAudioLoading = true  // 标记音频正在生成
    )
} else {
    ChatUiMessage(
        id = messageId,
        sender = Sender.BOT,
        type = "TEXT",
        content = responseText,
        timestamp = System.currentTimeMillis()
    )
}
```

- [ ] **Step 2: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat: create TTS_AUDIO message type when TTS is enabled"
```

---

## 验证标准

1. TTS 启用后，Bot 回复显示为语音消息气泡
2. 语音消息显示声波图标和时长
3. 点击语音消息可播放/暂停，播放时声波动画
4. 长按语音消息显示文本内容，点击其他地方消失
5. 设置页面可清理 TTS 音频
6. 超过保留条数时自动清理旧文件

---

## 风险与注意事项

1. **音频文件大小**：WAV 格式较大，需要定期清理
2. **播放状态管理**：ViewHolder 复用时需要正确清理动画和状态监听
3. **生命周期管理**：AudioPlayerController 需要在 Activity/Fragment 销毁时释放
4. **并发安全**：TTSAudioRecorder 的回调可能在 IO 线程，需要注意线程安全
