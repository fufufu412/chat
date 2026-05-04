package com.example.chat.ui.speaker

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.databinding.ActivitySpeakerRegistrationBinding
import com.example.chat.infra.speaker.SherpaSpeakerService
import com.example.chat.infra.speaker.SpeakerProfile
import com.example.chat.infra.speaker.SpeakerState
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import androidx.lifecycle.lifecycleScope

/**
 * 声纹注册 Activity
 *
 * 用于注册和管理用户声纹
 */
@AndroidEntryPoint
class SpeakerRegistrationActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "SpeakerRegistration"
        private const val SAMPLE_RATE = 16000
        private const val RECORD_DURATION_MS = 5000  // 录音时长 5 秒
    }

    @Inject
    lateinit var speakerService: SherpaSpeakerService

    @Inject
    lateinit var secureStorage: SecureStorage

    private lateinit var binding: ActivitySpeakerRegistrationBinding
    private lateinit var adapter: SpeakerAdapter

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var isRecording = false
    private var isPlaying = false
    private var recordedSamples: ShortArray? = null
    private var recordAnimator: ValueAnimator? = null
    private val handler = Handler(Looper.getMainLooper())

    // 权限请求
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startRecording()
        } else {
            showToast("需要录音权限才能注册声纹")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySpeakerRegistrationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupViews()
        setupAdapter()
        observeState()

        // 初始化服务
        lifecycleScope.launch {
            speakerService.start()
        }
    }

    private fun setupViews() {
        binding.apply {
            // 返回按钮
            btnBack.setOnClickListener {
                finish()
            }

            // 开始录音按钮
            btnStartRecord.setOnClickListener {
                if (isPlaying) {
                    stopPlayback()
                }
                if (isRecording) {
                    stopRecording()
                } else {
                    checkPermissionAndRecord()
                }
            }

            // 播放按钮
            btnPlay.setOnClickListener {
                if (isPlaying) {
                    stopPlayback()
                } else {
                    playRecordedAudio()
                }
            }

            // 保存按钮
            btnSave.setOnClickListener {
                saveSpeaker()
            }

            // 开关说话人验证
            switchSpeakerVerification.isChecked = secureStorage.speakerVerificationEnabled
            switchSpeakerVerification.setOnCheckedChangeListener { _, isChecked ->
                secureStorage.speakerVerificationEnabled = isChecked
            }
        }
    }

    private fun setupAdapter() {
        adapter = SpeakerAdapter { speaker ->
            showDeleteConfirmDialog(speaker)
        }

        binding.recyclerSpeakers.apply {
            layoutManager = LinearLayoutManager(this@SpeakerRegistrationActivity)
            adapter = this@SpeakerRegistrationActivity.adapter
        }
    }

    private fun showDeleteConfirmDialog(speaker: SpeakerProfile) {
        androidx.appcompat.app.AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("删除确认")
            .setMessage("确定要删除「${speaker.name}」的声纹吗？")
            .setPositiveButton("删除") { _, _ ->
                deleteSpeaker(speaker)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteSpeaker(speaker: SpeakerProfile) {
        speakerService.removeSpeaker(speaker.userId)
        showToast("已删除 ${speaker.name}")
        updateSpeakersList(speakerService.registeredSpeakers.value)
    }

    private fun observeState() {
        lifecycleScope.launch {
            speakerService.state.collect { state ->
                when (state) {
                    is SpeakerState.Loading -> {
                        binding.textStatus.text = state.message
                    }
                    is SpeakerState.Ready -> {
                        if (!isRecording && !isPlaying) {
                            binding.textStatus.text = "点击麦克风开始录音"
                        }
                    }
                    is SpeakerState.Extracting -> {
                        binding.textStatus.text = "正在提取声纹特征..."
                    }
                    is SpeakerState.Error -> {
                        binding.textStatus.text = "错误: ${state.message}"
                    }
                    else -> {}
                }
            }
        }

        lifecycleScope.launch {
            speakerService.registeredSpeakers.collect { speakers ->
                updateSpeakersList(speakers)
            }
        }
    }

    private fun updateSpeakersList(speakers: List<SpeakerProfile>) {
        adapter.setData(speakers)
        binding.textSpeakerCount.text = "(${speakers.size})"
        binding.textEmptyState.visibility = if (speakers.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun checkPermissionAndRecord() {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            startRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startRecording() {
        // 隐藏播放区域
        binding.layoutPlayback.visibility = View.GONE

        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2
            )

            audioRecord?.startRecording()
            isRecording = true

            // 更新 UI
            binding.btnStartRecord.setImageResource(R.drawable.ic_mic_off)
            binding.textStatus.text = "正在录音..."
            binding.progressBar.visibility = View.VISIBLE
            binding.progressBar.progress = 0

            // 启动录音动画
            startRecordingAnimation()

            // 在后台线程录音
            lifecycleScope.launch(Dispatchers.IO) {
                val totalSamples = SAMPLE_RATE * RECORD_DURATION_MS / 1000
                val samples = ShortArray(totalSamples)
                var offset = 0

                while (isRecording && offset < totalSamples) {
                    val read = audioRecord?.read(samples, offset, minOf(bufferSize / 2, totalSamples - offset)) ?: -1
                    if (read > 0) {
                        offset += read
                    } else {
                        break
                    }

                    // 更新进度
                    withContext(Dispatchers.Main) {
                        val progress = (offset * 100 / totalSamples)
                        binding.progressBar.progress = progress
                        binding.textStatus.text = "正在录音... ${progress}%"
                    }
                }

                if (offset >= totalSamples * 0.8) {
                    // 至少录到 80% 才算成功
                    recordedSamples = samples.copyOf(offset)
                    val durationSeconds = offset / SAMPLE_RATE
                    withContext(Dispatchers.Main) {
                        binding.textStatus.text = "录音完成，请输入用户名后保存"
                        binding.textRecordDuration.text = formatDuration(durationSeconds)
                        binding.layoutPlayback.visibility = View.VISIBLE
                        enableSaveButton(true)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        binding.textStatus.text = "录音时间太短，请重新录制"
                    }
                }

                withContext(Dispatchers.Main) {
                    stopRecording()
                }
            }
        } catch (e: SecurityException) {
            showToast("录音权限被拒绝")
        } catch (e: Exception) {
            Log.e(TAG, "录音失败", e)
            showToast("录音失败: ${e.message}")
        }
    }

    private fun startRecordingAnimation() {
        recordAnimator?.cancel()
        recordAnimator = ValueAnimator.ofFloat(0.3f, 0.8f).apply {
            duration = 500
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                binding.imageRecordBg.alpha = animation.animatedValue as Float
            }
            start()
        }
    }

    private fun stopRecording() {
        isRecording = false
        recordAnimator?.cancel()
        recordAnimator = null

        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null

        binding.btnStartRecord.setImageResource(R.drawable.ic_mic)
        binding.imageRecordBg.alpha = 0.3f
        binding.progressBar.visibility = View.GONE
        binding.progressBar.progress = 0
    }

    private fun playRecordedAudio() {
        val samples = recordedSamples
        if (samples == null || samples.isEmpty()) {
            showToast("没有可播放的录音")
            return
        }

        try {
            val bufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            audioTrack = AudioTrack(
                android.media.AudioManager.STREAM_MUSIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
                AudioTrack.MODE_STREAM
            )

            audioTrack?.play()
            isPlaying = true

            // 更新 UI
            binding.btnPlay.setImageResource(R.drawable.ic_speaker_off)
            binding.textStatus.text = "正在播放录音..."

            // 在后台线程播放
            lifecycleScope.launch(Dispatchers.IO) {
                audioTrack?.write(samples, 0, samples.size)

                withContext(Dispatchers.Main) {
                    stopPlayback()
                    binding.textStatus.text = "录音完成，请输入用户名后保存"
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "播放失败", e)
            showToast("播放失败: ${e.message}")
            stopPlayback()
        }
    }

    private fun stopPlayback() {
        isPlaying = false

        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null

        binding.btnPlay.setImageResource(R.drawable.ic_play_video)
    }

    private fun formatDuration(seconds: Int): String {
        val minutes = seconds / 60
        val secs = seconds % 60
        return "${minutes}:${secs.toString().padStart(2, '0')}"
    }

    private fun enableSaveButton(enabled: Boolean) {
        binding.btnSave.isEnabled = enabled
        binding.btnSave.alpha = if (enabled) 1.0f else 0.5f
    }

    private fun saveSpeaker() {
        val name = binding.editSpeakerName.text.toString().trim()
        if (name.isBlank()) {
            showToast("请输入用户名")
            return
        }

        val samples = recordedSamples
        if (samples == null) {
            showToast("请先录制语音")
            return
        }

        val userId = "user_${System.currentTimeMillis()}"

        lifecycleScope.launch {
            binding.textStatus.text = "正在保存..."

            val result = speakerService.registerSpeaker(userId, name, samples)

            if (result.isSuccess) {
                val profile = result.getOrNull()
                showToast("声纹注册成功: ${profile?.name}")

                // 清空输入
                binding.editSpeakerName.text?.clear()
                recordedSamples = null
                binding.layoutPlayback.visibility = View.GONE
                enableSaveButton(false)
                binding.textStatus.text = "点击麦克风开始录音"

                // 刷新列表
                updateSpeakersList(speakerService.registeredSpeakers.value)
            } else {
                showToast("注册失败: ${result.exceptionOrNull()?.message}")
                binding.textStatus.text = "注册失败，请重试"
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        stopPlayback()
    }
}