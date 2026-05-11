# TTS 音频累积与语音消息组件设计

## 概述

在启用 TTS 后，将 TTS 生成的音频流累积保存为 MP3 文件，并在聊天界面中以类似微信语音消息的简约组件展示，支持播放控制和长按查看文本。

## 需求

1. TTS 音频每条消息独立保存为 MP3 文件
2. 语音消息以独立气泡显示（类似微信语音消息）
3. 简约 UI：声波图标 + 时长显示，点击播放/暂停
4. 播放时声波图标动画效果
5. 长按显示对应文本内容
6. 设置页面支持清理和配置最大保留条数

## 架构设计

```
┌─────────────────────────────────────────────────────────────┐
│                      ChatActivity                            │
│  ┌─────────────────────────────────────────────────────────┐ │
│  │              ChatMessageAdapter                          │ │
│  │  ┌─────────────┐  ┌─────────────┐  ┌─────────────────┐  │ │
│  │  │ TextMessage │  │ ImageMessage│  │ VoiceMessage    │  │ │
│  │  │ ViewHolder  │  │ ViewHolder  │  │ ViewHolder (新) │  │ │
│  │  └─────────────┘  └─────────────┘  └─────────────────┘  │ │
│  └─────────────────────────────────────────────────────────┘ │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                      ChatViewModel                           │
│  - 管理 TTS 音频文件路径                                      │
│  - 管理 VoiceMessageUiState                                  │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                   TTSAudioRecorder (新)                      │
│  - 监听 TTS 音频流                                           │
│  - 累积 PCM 数据                                             │
│  - 转换为 MP3 并保存                                         │
│  - 返回文件路径和时长                                         │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                   DoubaoTTSService (现有)                    │
│  - 播放时回调音频数据给 Recorder                              │
│  - 保持现有播放逻辑不变                                       │
└─────────────────────────────────────────────────────────────┘
```

## 组件设计

### 1. TTSAudioRecorder

音频累积和保存服务，与 DoubaoTTSService 解耦。

```kotlin
// TTSAudioRecorder.kt
class TTSAudioRecorder(private val context: Context) {

    private var pcmBuffer = ByteArrayOutputStream()
    private var currentSessionId: String? = null
    private var startTime: Long = 0

    interface Callback {
        fun onAudioSaved(sessionId: String, filePath: String, durationSeconds: Int)
        fun onError(sessionId: String, error: String)
    }

    // 开始累积音频
    fun startSession(sessionId: String)

    // 接收 PCM 音频数据（从 DoubaoTTSService 回调）
    fun appendAudioData(pcmData: ByteArray)

    // 结束累积，保存为 MP3
    fun finishSession(): AudioResult?

    // 取消当前会话
    fun cancelSession()

    // 清理旧文件
    fun cleanupOldFiles(maxRetention: Int)
}

data class AudioResult(
    val filePath: String,      // MP3 文件路径
    val durationSeconds: Int,  // 音频时长
    val fileSize: Long         // 文件大小
)
```

**保存路径：**
```
/data/data/com.example.chat/files/tts_audio/{messageId}.mp3
```

**PCM → MP3 转换：**
- 使用 Android MediaCodec 进行 PCM → AAC 编码
- 或封装为 WAV 格式（更简单，无需额外依赖）

### 2. VoiceMessageViewHolder

语音消息气泡组件，极简设计。

**布局结构：**
```
┌─────────────────────────────────────┐
│  [Bot Avatar]  ┌─────────────────┐  │
│                │   ) ) )  01:23  │  │
│                └─────────────────┘  │
└─────────────────────────────────────┘

静止状态：) ) ) 01:23  （从小到大）
播放状态：三个图标轮流闪烁
```

**声波图标：**
```
小  中  大
)   )   )
```

**播放动画效果：**
```
帧1: ● ) )   （第一个亮）
帧2: ) ● )   （第二个亮）
帧3: ) ) ●   （第三个亮）
循环...
```

**ViewHolder 类：**

```kotlin
class VoiceMessageViewHolder(
    private val binding: ItemMessageVoiceBinding,
    private val audioPlayerController: AudioPlayerController
) : RecyclerView.ViewHolder(binding.root) {

    fun bind(message: ChatUiMessage, showTimestamp: Boolean) {
        val audioPath = message.audioFilePath ?: return

        // 点击播放/暂停
        binding.voiceContainer.setOnClickListener {
            audioPlayerController.togglePlay(audioPath, message.id)
        }

        // 长按显示文本
        binding.voiceContainer.setOnLongClickListener {
            showTextOverlay(message.content)
            true
        }

        // 观察播放状态
        audioPlayerController.getState(message.id).observe(...) { state ->
            if (state.isPlaying) {
                startWaveAnimation()
            } else {
                stopWaveAnimation()
            }
            binding.textDuration.text = formatDuration(state.duration)
        }
    }

    private fun startWaveAnimation() {
        // 三个声波图标轮流显示/隐藏的动画
    }

    private fun stopWaveAnimation() {
        // 停止动画，显示全部三个声波
    }

    private fun showTextOverlay(text: String) {
        // 显示文本覆盖层，点击其他地方消失
    }
}
```

**布局 XML：**

```xml
<!-- item_message_voice.xml -->
<FrameLayout
    android:id="@+id/voiceContainer"
    android:layout_width="wrap_content"
    android:layout_height="wrap_content">

    <LinearLayout
        android:orientation="horizontal"
        android:gravity="center_vertical">

        <ImageView android:id="@+id/wave1"
            android:layout_width="8dp"
            android:layout_height="12dp"
            android:src="@drawable/ic_voice_wave_small"/>

        <ImageView android:id="@+id/wave2"
            android:layout_width="10dp"
            android:layout_height="16dp"
            android:src="@drawable/ic_voice_wave_medium"/>

        <ImageView android:id="@+id/wave3"
            android:layout_width="12dp"
            android:layout_height="20dp"
            android:src="@drawable/ic_voice_wave_large"/>

        <TextView android:id="@+id/textDuration"
            android:text="01:23"
            android:layout_marginStart="8dp"/>
    </LinearLayout>

    <!-- 长按显示的文本覆盖层 -->
    <LinearLayout
        android:id="@+id/textOverlay"
        android:visibility="gone"
        android:background="@drawable/bg_voice_text_overlay">
        <TextView android:id="@+id/textContent"/>
    </LinearLayout>
</FrameLayout>
```

### 3. AudioPlayerController

音频播放控制器。

```kotlin
class AudioPlayerController(private val context: Context) {

    private var mediaPlayer: MediaPlayer? = null
    private var currentPlayingId: String? = null
    private val _playbackStates = mutableMapOf<String, MutableStateFlow<PlaybackState>>()

    // 获取指定消息的播放状态
    fun getState(messageId: String): StateFlow<PlaybackState>

    // 播放/暂停切换
    fun togglePlay(filePath: String, messageId: String)

    // 停止播放
    fun stop()

    // 释放资源
    fun release()
}

data class PlaybackState(
    val messageId: String,
    val isPlaying: Boolean,
    val duration: Int  // 秒
)
```

### 4. ChatUiMessage 修改

```kotlin
data class ChatUiMessage(
    val id: String,
    val sender: Sender,
    val type: String,  // TEXT, TTS_AUDIO, IMAGE, EMOJI, VOICE_CALL
    val content: String,  // 文本内容（长按显示）
    val timestamp: Long,
    // ... 现有字段 ...

    // TTS 音频信息
    val audioFilePath: String? = null,  // MP3 文件路径
    val audioDuration: Int = 0,          // 音频时长（秒）
    val isAudioLoading: Boolean = false  // 是否正在生成音频
)
```

### 5. 数据流

```
1. Bot 回复时，TTS 启用
   - 立即创建 ChatUiMessage，type="TTS_AUDIO"，isAudioLoading=true
   - 显示语音消息占位 + 动画
2. TTS 播放中 → 累积音频数据
3. TTS 播放完成 → 保存 MP3 → 更新消息
   - isAudioLoading=false
   - audioFilePath=xxx
   - audioDuration=实际时长
4. 长按 → 显示文本内容
```

### 6. TTS 音频清理设置

**在 DataManagementHelper 中添加：**

```kotlin
fun showClearTTSAudioDialog() {
    ModernDialogHelper.showOptionsDialog(
        context = activity,
        title = "TTS 音频管理",
        items = arrayOf("立即清理所有音频", "设置最大保留条数")
    ) { which ->
        when (which) {
            0 -> showConfirmClearAllTTSAudio()
            1 -> showMaxRetentionDialog()
        }
    }
}
```

**PreferencesStorage 新增字段：**

```kotlin
var ttsAudioMaxRetention: Int
    get() = sharedPreferences.getInt("tts_audio_max_retention", 100)
    set(value) = sharedPreferences.edit().putInt("tts_audio_max_retention", value).apply()
```

**自动清理逻辑：**

```kotlin
private fun cleanupOldFiles(maxRetention: Int) {
    if (maxRetention <= 0) return  // 不限制

    val dir = File(context.filesDir, "tts_audio")
    if (!dir.exists()) return

    val files = dir.listFiles()?.sortedByDescending { it.lastModified() }
    if (files != null && files.size > maxRetention) {
        files.drop(maxRetention).forEach { it.delete() }
    }
}
```

## 文件清单

### 新增文件

1. `app/src/main/java/com/example/chat/infra/tts/TTSAudioRecorder.kt` - 音频累积保存服务
2. `app/src/main/java/com/example/chat/ui/chat/player/AudioPlayerController.kt` - 音频播放控制器
3. `app/src/main/res/layout/item_message_voice.xml` - 语音消息布局
4. `app/src/main/res/drawable/ic_voice_wave_small.xml` - 小声波图标
5. `app/src/main/res/drawable/ic_voice_wave_medium.xml` - 中声波图标
6. `app/src/main/res/drawable/ic_voice_wave_large.xml` - 大声波图标
7. `app/src/main/res/drawable/bg_voice_text_overlay.xml` - 文本覆盖层背景

### 修改文件

1. `app/src/main/java/com/example/chat/infra/tts/DoubaoTTSService.kt` - 添加音频数据回调
2. `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt` - 添加音频字段
3. `app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt` - 添加 VoiceMessageViewHolder
4. `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt` - 管理 TTS 音频状态
5. `app/src/main/java/com/example/chat/ui/settings/helpers/DataManagementHelper.kt` - 添加清理功能
6. `app/src/main/java/com/example/chat/infra/storage/PreferencesStorage.kt` - 添加配置字段
7. `app/src/main/res/layout/activity_settings.xml` - 添加清理按钮

## 验证标准

1. TTS 启用后，Bot 回复显示为语音消息气泡
2. 语音消息显示声波图标和时长
3. 点击语音消息可播放/暂停，播放时声波动画
4. 长按语音消息显示文本内容，点击其他地方消失
5. 设置页面可清理 TTS 音频和配置保留条数
6. 超过保留条数时自动清理旧文件
