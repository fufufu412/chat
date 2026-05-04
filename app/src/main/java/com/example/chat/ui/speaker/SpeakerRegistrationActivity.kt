package com.example.chat.ui.speaker

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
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

    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordedSamples: ShortArray? = null

    // 权限请求
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startRecording()
        } else {
            Toast.makeText(this, "需要录音权限才能注册声纹", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySpeakerRegistrationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupViews()
        observeState()
        loadRegisteredSpeakers()

        // 初始化服务
        lifecycleScope.launch {
            speakerService.start()
        }
    }

    private fun setupViews() {
        binding.apply {
            // 开始录音按钮
            btnStartRecord.setOnClickListener {
                if (isRecording) {
                    stopRecording()
                } else {
                    checkPermissionAndRecord()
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

            // 返回按钮
            btnBack.setOnClickListener {
                finish()
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            speakerService.state.collect { state ->
                when (state) {
                    is SpeakerState.Loading -> {
                        binding.textStatus.text = state.message
                    }
                    is SpeakerState.Ready -> {
                        binding.textStatus.text = "准备就绪"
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

    private fun loadRegisteredSpeakers() {
        val speakers = speakerService.registeredSpeakers.value
        updateSpeakersList(speakers)
    }

    private fun updateSpeakersList(speakers: List<SpeakerProfile>) {
        val sb = StringBuilder()
        if (speakers.isEmpty()) {
            sb.append("暂无已注册的说话人")
        } else {
            sb.append("已注册说话人:\n")
            speakers.forEach { speaker ->
                sb.append("• ${speaker.name} (ID: ${speaker.userId.take(8)}...)\n")
            }
        }
        binding.textRegisteredSpeakers.text = sb.toString()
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

            binding.btnStartRecord.text = "停止录音"
            binding.textStatus.text = "正在录音..."
            binding.progressBar.isIndeterminate = true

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
                        binding.textStatus.text = "正在录音... $progress%"
                    }
                }

                if (offset >= totalSamples * 0.8) {
                    // 至少录到 80% 才算成功
                    recordedSamples = samples.copyOf(offset)
                    withContext(Dispatchers.Main) {
                        binding.textStatus.text = "录音完成，请输入用户名后保存"
                        binding.btnSave.isEnabled = true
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
            Toast.makeText(this, "录音权限被拒绝", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "录音失败", e)
            Toast.makeText(this, "录音失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopRecording() {
        isRecording = false
        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null

        binding.btnStartRecord.text = "开始录音"
        binding.progressBar.isIndeterminate = false
        binding.progressBar.progress = 0
    }

    private fun saveSpeaker() {
        val name = binding.editSpeakerName.text.toString().trim()
        if (name.isBlank()) {
            Toast.makeText(this, "请输入用户名", Toast.LENGTH_SHORT).show()
            return
        }

        val samples = recordedSamples
        if (samples == null) {
            Toast.makeText(this, "请先录制语音", Toast.LENGTH_SHORT).show()
            return
        }

        val userId = "user_${System.currentTimeMillis()}"

        lifecycleScope.launch {
            binding.textStatus.text = "正在保存..."

            val result = speakerService.registerSpeaker(userId, name, samples)

            if (result.isSuccess) {
                val profile = result.getOrNull()
                Toast.makeText(
                    this@SpeakerRegistrationActivity,
                    "声纹注册成功: ${profile?.name}",
                    Toast.LENGTH_SHORT
                ).show()

                // 清空输入
                binding.editSpeakerName.text?.clear()
                recordedSamples = null
                binding.btnSave.isEnabled = false
                binding.textStatus.text = "准备就绪"

                // 刷新列表
                loadRegisteredSpeakers()
            } else {
                Toast.makeText(
                    this@SpeakerRegistrationActivity,
                    "注册失败: ${result.exceptionOrNull()?.message}",
                    Toast.LENGTH_SHORT
                ).show()
                binding.textStatus.text = "注册失败"
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
    }
}
