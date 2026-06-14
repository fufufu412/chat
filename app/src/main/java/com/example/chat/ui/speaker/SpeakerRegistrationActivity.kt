package com.example.chat.ui.speaker

import android.Manifest
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivitySpeakerRegistrationBinding
import com.example.chat.databinding.DialogSpeakerRegistrationBinding
import com.example.chat.infra.speaker.SherpaSpeakerService
import com.example.chat.infra.speaker.SpeakerProfile
import com.example.chat.infra.speaker.SpeakerState
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.common.UiNotifier
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.abs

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

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    private lateinit var binding: ActivitySpeakerRegistrationBinding
    private lateinit var adapter: SpeakerAdapter

    // 弹窗相关
    private var addDialog: Dialog? = null
    private var dialogBinding: DialogSpeakerRegistrationBinding? = null
    private var editingSpeaker: SpeakerProfile? = null  // 正在编辑的声纹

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

            // 新建声纹按钮
            btnAddSpeaker.setOnClickListener {
                editingSpeaker = null
                showAddSpeakerDialog()
            }

            // 开关说话人验证
            switchSpeakerVerification.isChecked = secureStorage.speakerVerificationEnabled
            switchSpeakerVerification.setOnCheckedChangeListener { _, isChecked ->
                secureStorage.speakerVerificationEnabled = isChecked
            }
        }
    }

    private fun setupAdapter() {
        adapter = SpeakerAdapter(
            userAvatarPath = preferencesStorage.userAvatarPath,
            onEditClick = { speaker -> showEditSpeakerDialog(speaker) },
            onDeleteClick = { speaker -> showDeleteConfirmDialog(speaker) }
        )

        binding.recyclerSpeakers.apply {
            layoutManager = LinearLayoutManager(this@SpeakerRegistrationActivity)
            adapter = this@SpeakerRegistrationActivity.adapter

            // RecyclerView 触摸监听 - 点击空白区域时关闭展开项
            addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (e.action == MotionEvent.ACTION_DOWN) {
                        if (this@SpeakerRegistrationActivity.adapter.currentSwipedHolder != null) {
                            this@SpeakerRegistrationActivity.adapter.closeCurrentSwiped()
                        }
                    }
                    return false
                }

                override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {}
                override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
            })
        }
    }

    /**
     * 显示新建声纹底部弹窗
     */
    private fun showAddSpeakerDialog() {
        addDialog?.dismiss()

        dialogBinding = DialogSpeakerRegistrationBinding.inflate(layoutInflater)

        addDialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding!!.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        dialogBinding!!.apply {
            textTitle.text = "新建声纹"
            editSpeakerName.text?.clear()
            textStatus.text = "点击麦克风开始录音"
            layoutPlayback.visibility = View.GONE
            btnSave.isEnabled = false
            btnSave.alpha = 0.5f

            // 关闭按钮
            btnClose.setOnClickListener { addDialog?.dismiss() }
            btnCancel.setOnClickListener { addDialog?.dismiss() }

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
        }

        addDialog!!.setCanceledOnTouchOutside(true)
        addDialog!!.show()
    }

    /**
     * 显示编辑声纹底部弹窗
     */
    private fun showEditSpeakerDialog(speaker: SpeakerProfile) {
        editingSpeaker = speaker
        addDialog?.dismiss()

        dialogBinding = DialogSpeakerRegistrationBinding.inflate(layoutInflater)

        addDialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding!!.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        dialogBinding!!.apply {
            textTitle.text = "编辑声纹"
            editSpeakerName.setText(speaker.name)
            textStatus.text = "点击麦克风重新录音，或直接修改名称"
            layoutPlayback.visibility = View.GONE
            btnSave.isEnabled = true
            btnSave.alpha = 1.0f

            // 关闭按钮
            btnClose.setOnClickListener { addDialog?.dismiss() }
            btnCancel.setOnClickListener { addDialog?.dismiss() }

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
                updateSpeakerName()
            }
        }

        addDialog!!.setCanceledOnTouchOutside(true)
        addDialog!!.show()
    }

    private fun showDeleteConfirmDialog(speaker: SpeakerProfile) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除声纹",
            message = "确定要删除「${speaker.name}」的声纹吗？\n删除后将无法恢复。",
            confirmText = "删除",
            cancelText = "取消"
        ) {
            deleteSpeaker(speaker)
        }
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
                        dialogBinding?.textStatus?.text = state.message
                    }
                    is SpeakerState.Ready -> {
                        if (!isRecording && !isPlaying) {
                            dialogBinding?.textStatus?.text = "点击麦克风开始录音"
                        }
                    }
                    is SpeakerState.Extracting -> {
                        dialogBinding?.textStatus?.text = "正在提取声纹特征..."
                    }
                    is SpeakerState.Error -> {
                        dialogBinding?.textStatus?.text = "错误: ${state.message}"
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
        adapter.submitList(speakers)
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
        val db = dialogBinding ?: return

        // 隐藏播放区域
        db.layoutPlayback.visibility = View.GONE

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
            db.btnStartRecord.setImageResource(R.drawable.ic_mic_off)
            db.textStatus.text = "正在录音..."
            db.progressBar.visibility = View.VISIBLE
            db.progressBar.progress = 0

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
                        dialogBinding?.progressBar?.progress = progress
                        dialogBinding?.textStatus?.text = "正在录音... ${progress}%"
                    }
                }

                if (offset >= totalSamples * 0.8) {
                    // 至少录到 80% 才算成功
                    recordedSamples = samples.copyOf(offset)
                    val durationSeconds = offset / SAMPLE_RATE
                    withContext(Dispatchers.Main) {
                        dialogBinding?.textStatus?.text = "录音完成，请输入用户名后保存"
                        dialogBinding?.textRecordDuration?.text = formatDuration(durationSeconds)
                        dialogBinding?.layoutPlayback?.visibility = View.VISIBLE
                        enableSaveButton(true)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        dialogBinding?.textStatus?.text = "录音时间太短，请重新录制"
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
                dialogBinding?.imageRecordBg?.alpha = animation.animatedValue as Float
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

        dialogBinding?.apply {
            btnStartRecord.setImageResource(R.drawable.ic_mic)
            imageRecordBg.alpha = 0.5f
            progressBar.visibility = View.GONE
            progressBar.progress = 0
        }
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
            dialogBinding?.btnPlay?.setImageResource(R.drawable.ic_speaker_off)
            dialogBinding?.textStatus?.text = "正在播放录音..."

            // 在后台线程播放
            lifecycleScope.launch(Dispatchers.IO) {
                audioTrack?.write(samples, 0, samples.size)

                withContext(Dispatchers.Main) {
                    stopPlayback()
                    dialogBinding?.textStatus?.text = "录音完成，请输入用户名后保存"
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

        dialogBinding?.btnPlay?.setImageResource(R.drawable.ic_play_video)
    }

    private fun formatDuration(seconds: Int): String {
        val minutes = seconds / 60
        val secs = seconds % 60
        return "${minutes}:${secs.toString().padStart(2, '0')}"
    }

    private fun enableSaveButton(enabled: Boolean) {
        dialogBinding?.btnSave?.isEnabled = enabled
        dialogBinding?.btnSave?.alpha = if (enabled) 1.0f else 0.5f
    }

    private fun saveSpeaker() {
        val db = dialogBinding ?: return
        val name = db.editSpeakerName.text.toString().trim()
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
            db.textStatus.text = "正在保存..."

            val result = speakerService.registerSpeaker(userId, name, samples)

            if (result.isSuccess) {
                val profile = result.getOrNull()
                showToast("声纹注册成功: ${profile?.name}")

                // 清空输入并关闭弹窗
                recordedSamples = null
                addDialog?.dismiss()
                addDialog = null
                dialogBinding = null

                // 刷新列表
                updateSpeakersList(speakerService.registeredSpeakers.value)
            } else {
                showToast("注册失败: ${result.exceptionOrNull()?.message}")
                db.textStatus.text = "注册失败，请重试"
            }
        }
    }

    /**
     * 更新声纹名称（不重新录音）
     */
    private fun updateSpeakerName() {
        val db = dialogBinding ?: return
        val speaker = editingSpeaker ?: return

        val newName = db.editSpeakerName.text.toString().trim()
        if (newName.isBlank()) {
            showToast("请输入用户名")
            return
        }

        // 如果有新录音，则更新声纹；否则只更新名称
        lifecycleScope.launch {
            if (recordedSamples != null) {
                // 有新录音，重新注册
                db.textStatus.text = "正在更新..."
                val result = speakerService.registerSpeaker(speaker.userId, newName, recordedSamples!!)

                if (result.isSuccess) {
                    showToast("声纹更新成功")
                    recordedSamples = null
                    addDialog?.dismiss()
                    addDialog = null
                    dialogBinding = null
                    editingSpeaker = null
                    updateSpeakersList(speakerService.registeredSpeakers.value)
                } else {
                    showToast("更新失败: ${result.exceptionOrNull()?.message}")
                    db.textStatus.text = "更新失败，请重试"
                }
            } else {
                // 只更新名称（需要服务支持）
                speakerService.updateSpeakerName(speaker.userId, newName)
                showToast("名称已更新")
                addDialog?.dismiss()
                addDialog = null
                dialogBinding = null
                editingSpeaker = null
                updateSpeakersList(speakerService.registeredSpeakers.value)
            }
        }
    }

    private fun showToast(message: String) {
        UiNotifier.info(findViewById(android.R.id.content), message)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        stopPlayback()
        addDialog?.dismiss()
    }
}