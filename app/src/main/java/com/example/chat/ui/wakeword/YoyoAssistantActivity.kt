package com.example.chat.ui.wakeword

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.View
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.media.MediaManager
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/**
 * YOYO 风格的语音助手界面
 * 类似荣耀 YOYO 的全屏交互体验
 */
@AndroidEntryPoint
class YoyoAssistantActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "YoyoAssistantActivity"
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_KEYWORD = "keyword"

        fun start(context: Context, roleId: String, keyword: String = "") {
            val intent = Intent(context, YoyoAssistantActivity::class.java).apply {
                putExtra(EXTRA_ROLE_ID, roleId)
                putExtra(EXTRA_KEYWORD, keyword)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
        }
    }

    @Inject
    lateinit var chatCoordinator: ChatCoordinator

    @Inject
    lateinit var mediaManager: MediaManager

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var mcpManager: MCPManager

    @Inject
    lateinit var slidingWindowMemory: SlidingWindowMemory

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var secureStorage: SecureStorage

    private var currentRole: BotRole? = null
    private var sessionId: String = ""

    // 录音状态
    private var isRecording = false

    // 语音输入模式
    private var isVoiceInputMode = false

    // 待发送的截图
    private var pendingScreenshotPath: String? = null

    // 截屏相关
    private var mediaProjectionManager: MediaProjectionManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    // 截屏请求
    private val screenshotLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            // 截屏权限获取成功，执行截屏
            startMediaProjection(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "截屏权限被拒绝", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 设置全屏沉浸式
        setupFullScreen()

        setContentView(R.layout.activity_yoyo_assistant)

        // 初始化截屏相关
        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        // 获取角色信息
        val roleId = intent.getStringExtra(EXTRA_ROLE_ID) ?: ""
        val keyword = intent.getStringExtra(EXTRA_KEYWORD) ?: ""

        currentRole = roleManager.getRole(roleId)
        if (currentRole == null) {
            finish()
            return
        }

        // 创建 sessionId
        sessionId = "yoyo_${roleId}_${System.currentTimeMillis()}"

        // 清空之前的对话历史
        slidingWindowMemory.forget(sessionId)

        // 初始化 UI
        setupUI()

        // 加载 MCP 服务器
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        lifecycleScope.launch {
            mcpManager.connectAllEnabled()
        }

        // 如果有关键词，自动发送
        if (keyword.isNotBlank()) {
            sendMessage(keyword)
        }

        // 返回键处理
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finishWithAnimation()
            }
        })

        // 入场动画
        overridePendingTransition(R.anim.slide_up, 0)
    }

    private fun setupFullScreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupUI() {
        // 设置角色信息
        findViewById<TextView>(R.id.textRoleName)?.text = currentRole?.name

        // 加载头像
        val avatarView = findViewById<ImageView>(R.id.imageAvatar)
        currentRole?.let { role ->
            if (!role.avatar.isNullOrBlank()) {
                val avatarFile = File(filesDir, role.avatar)
                if (avatarFile.exists()) {
                    avatarView?.load(avatarFile) {
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                } else {
                    avatarView?.load(role.avatar) {
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                }
            } else {
                avatarView?.setImageResource(R.drawable.default_avatar)
            }
        }

        // 输入框
        val editTextInput = findViewById<EditText>(R.id.editTextInput)
        editTextInput?.doAfterTextChanged { text ->
            updateSendButtonState()
        }
        editTextInput?.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendMessage()
                true
            } else false
        }

        // 发送按钮
        findViewById<FrameLayout>(R.id.btnSend)?.setOnClickListener {
            sendMessage()
        }

        // 语音/键盘切换按钮
        findViewById<FrameLayout>(R.id.btnVoice)?.setOnClickListener {
            toggleVoiceInputMode()
        }

        // 语音输入容器点击录音
        findViewById<FrameLayout>(R.id.voiceInputContainer)?.setOnClickListener {
            if (isVoiceInputMode) {
                if (isRecording) {
                    stopRecording()
                } else {
                    startRecording()
                }
            }
        }

        // TTS 开关
        findViewById<FrameLayout>(R.id.btnSpeaker)?.setOnClickListener {
            toggleSpeaker()
        }

        // 关闭按钮
        findViewById<FrameLayout>(R.id.btnClose)?.setOnClickListener {
            finishWithAnimation()
        }

        // 截屏按钮
        findViewById<FrameLayout>(R.id.btnScreenshot)?.setOnClickListener {
            requestScreenshotPermission()
        }

        // 打断按钮
        findViewById<FrameLayout>(R.id.btnInterrupt)?.setOnClickListener {
            mediaManager.stopSpeaking()
        }

        // 取消截图按钮
        findViewById<FrameLayout>(R.id.btnCancelScreenshot)?.setOnClickListener {
            cancelScreenshot()
        }

        // 观察媒体状态
        observeMediaStates()
    }

    private fun toggleVoiceInputMode() {
        if (isVoiceInputMode) {
            switchToTextInputMode()
        } else {
            switchToVoiceInputMode()
        }
    }

    private fun switchToVoiceInputMode() {
        isVoiceInputMode = true

        findViewById<EditText>(R.id.editTextInput)?.visibility = View.GONE
        findViewById<FrameLayout>(R.id.voiceInputContainer)?.visibility = View.VISIBLE
        findViewById<ImageView>(R.id.imageVoice)?.setImageResource(R.drawable.ic_keyboard)
        findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
        findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
        findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.GONE
    }

    private fun switchToTextInputMode(text: String = "") {
        isVoiceInputMode = false

        if (isRecording) {
            stopRecording()
        }

        findViewById<EditText>(R.id.editTextInput)?.visibility = View.VISIBLE
        findViewById<FrameLayout>(R.id.voiceInputContainer)?.visibility = View.GONE
        findViewById<ImageView>(R.id.imageVoice)?.setImageResource(R.drawable.ic_mic)

        if (text.isNotBlank()) {
            findViewById<EditText>(R.id.editTextInput)?.setText(text)
        }
    }

    private fun startRecording() {
        if (isRecording) return

        isRecording = true

        findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.GONE
        findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.VISIBLE
        findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.GONE

        startRecordingAnimation()

        lifecycleScope.launch {
            val result = mediaManager.startRecording()
            if (result.isFailure) {
                isRecording = false
                stopRecordingAnimation()
                withContext(Dispatchers.Main) {
                    findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
                    findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
                }
            }
        }
    }

    private fun stopRecording() {
        if (!isRecording) return

        isRecording = false
        stopRecordingAnimation()

        findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
        findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE

        val text = mediaManager.stopRecording()
        if (text.isNotBlank()) {
            switchToTextInputMode(text)
            sendMessage(text)
        }
    }

    private fun startRecordingAnimation() {
        val waves = listOf(
            findViewById<View>(R.id.wave1),
            findViewById<View>(R.id.wave2),
            findViewById<View>(R.id.wave3),
            findViewById<View>(R.id.wave4),
            findViewById<View>(R.id.wave5)
        )

        waves.forEachIndexed { index, wave ->
            wave?.let {
                val animation = ScaleAnimation(
                    1f, 1f,
                    0.5f, 1.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f
                )
                animation.duration = 300
                animation.repeatCount = Animation.INFINITE
                animation.repeatMode = Animation.REVERSE
                animation.startOffset = index * 50L
                it.startAnimation(animation)
            }
        }
    }

    private fun stopRecordingAnimation() {
        val waves = listOf(
            findViewById<View>(R.id.wave1),
            findViewById<View>(R.id.wave2),
            findViewById<View>(R.id.wave3),
            findViewById<View>(R.id.wave4),
            findViewById<View>(R.id.wave5)
        )
        waves.forEach { it?.clearAnimation() }
    }

    private fun toggleSpeaker() {
        mediaManager.toggleTtsEnabled()
        val enabled = mediaManager.ttsEnabled.value
        findViewById<ImageView>(R.id.imageSpeaker)?.setImageResource(
            if (enabled) R.drawable.ic_speaker else R.drawable.ic_speaker_off
        )
    }

    private fun requestScreenshotPermission() {
        val intent = mediaProjectionManager?.createScreenCaptureIntent()
        if (intent != null) {
            screenshotLauncher.launch(intent)
        }
    }

    private fun startMediaProjection(resultCode: Int, data: Intent) {
        mediaProjection = mediaProjectionManager?.getMediaProjection(resultCode, data)

        if (mediaProjection == null) {
            Toast.makeText(this, "无法创建 MediaProjection", Toast.LENGTH_SHORT).show()
            return
        }

        // 创建 ImageReader
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)

        // 创建 VirtualDisplay
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            Handler(Looper.getMainLooper())
        )

        // 设置 ImageReader 监听
        imageReader?.setOnImageAvailableListener({ reader ->
            val image: Image? = reader.acquireLatestImage()
            if (image != null) {
                // 转换为 Bitmap
                val bitmap = imageToBitmap(image)
                image.close()

                if (bitmap != null) {
                    // 保存截图
                    saveScreenshotAndShowPreview(bitmap)

                    // 停止截屏
                    stopMediaProjection()
                }
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        return try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            // 创建 Bitmap
            val bitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)

            // 裁剪到正确的尺寸
            val finalBitmap = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
            bitmap.recycle()
            finalBitmap
        } catch (e: Exception) {
            android.util.Log.e(TAG, "转换图片失败", e)
            null
        }
    }

    private fun saveScreenshotAndShowPreview(bitmap: Bitmap) {
        lifecycleScope.launch {
            val file = saveBitmapToFile(bitmap)
            if (file != null) {
                withContext(Dispatchers.Main) {
                    pendingScreenshotPath = file.absolutePath
                    showScreenshotPreview(file.absolutePath)
                }
            }
        }
    }

    private fun saveBitmapToFile(bitmap: Bitmap): File? {
        return try {
            val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
            val fileName = "screenshot_${dateFormat.format(Date())}.png"
            val cacheDir = File(cacheDir, "screenshots")
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val file = File(cacheDir, fileName)

            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            bitmap.recycle()
            file
        } catch (e: Exception) {
            android.util.Log.e(TAG, "保存截图失败", e)
            null
        }
    }

    private fun showScreenshotPreview(path: String) {
        findViewById<FrameLayout>(R.id.screenshotPreviewContainer)?.visibility = View.VISIBLE
        val previewImage = findViewById<ImageView>(R.id.imageScreenshotPreview)
        previewImage?.load(File(path)) {
            placeholder(R.drawable.default_avatar)
            error(R.drawable.default_avatar)
        }
    }

    private fun cancelScreenshot() {
        pendingScreenshotPath = null
        findViewById<FrameLayout>(R.id.screenshotPreviewContainer)?.visibility = View.GONE
    }

    private fun stopMediaProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
    }

    private fun sendMessage(text: String? = null) {
        val inputText = text ?: findViewById<EditText>(R.id.editTextInput)?.text?.toString()?.trim() ?: ""
        if (inputText.isEmpty() && pendingScreenshotPath == null) return

        // 清空输入框
        findViewById<EditText>(R.id.editTextInput)?.text?.clear()

        // 显示用户消息
        val displayText = if (pendingScreenshotPath != null) {
            "[图片] $inputText"
        } else {
            inputText
        }
        addUserMessage(displayText)

        // 显示加载状态
        findViewById<View>(R.id.progressLoading)?.visibility = View.VISIBLE
        findViewById<TextView>(R.id.textStatus)?.text = "思考中..."

        // 隐藏截图预览
        findViewById<FrameLayout>(R.id.screenshotPreviewContainer)?.visibility = View.GONE

        // 获取待发送的截图并转换为 base64
        val screenshotPath = pendingScreenshotPath
        pendingScreenshotPath = null

        val imageBase64: String? = if (screenshotPath != null) {
            convertImageToBase64(screenshotPath)
        } else null

        lifecycleScope.launch {
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String) {
                    runOnUiThread {
                        findViewById<TextView>(R.id.textStatus)?.text = "正在调用 $toolName..."
                    }
                }

                override fun onToolResult(toolName: String, result: String, isError: Boolean) {}
            }

            val result = chatCoordinator.processUserMessage(
                text = inputText,
                imageUri = imageBase64,
                sessionId = sessionId,
                toolExecutionCallback = toolCallback,
                skipExtraProcessing = true,
                saveLog = false
            )

            result.onSuccess { response ->
                handleResponse(response)
            }.onFailure { error ->
                runOnUiThread {
                    findViewById<View>(R.id.progressLoading)?.visibility = View.GONE
                    findViewById<TextView>(R.id.textStatus)?.text = "错误: ${error.message}"
                }
            }
        }
    }

    private fun convertImageToBase64(imagePath: String): String? {
        return try {
            val file = File(imagePath)
            if (!file.exists()) return null
            val bytes = file.readBytes()
            Base64.getEncoder().encodeToString(bytes)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "图片转换 base64 失败", e)
            null
        }
    }

    private fun addUserMessage(text: String) {
        val textResponse = findViewById<TextView>(R.id.textResponse)
        val currentText = textResponse?.text?.toString() ?: ""
        val newText = if (currentText.isEmpty()) {
            "我: $text"
        } else {
            "$currentText\n\n我: $text"
        }
        textResponse?.text = newText
    }

    private suspend fun handleResponse(response: Response) {
        withContext(Dispatchers.Main) {
            findViewById<View>(R.id.progressLoading)?.visibility = View.GONE

            when (response) {
                is Response.TextResponse -> {
                    val textResponse = findViewById<TextView>(R.id.textResponse)
                    val currentText = textResponse?.text?.toString() ?: ""
                    val newText = if (currentText.isEmpty()) {
                        "${currentRole?.name}: ${response.text}"
                    } else {
                        "$currentText\n\n${currentRole?.name}: ${response.text}"
                    }
                    textResponse?.text = newText
                    findViewById<TextView>(R.id.textStatus)?.text = "准备就绪"

                    // TTS 播放
                    if (preferencesStorage.ttsEnabled && response.text.isNotBlank()) {
                        mediaManager.speak(response.text)
                    }
                }
                is Response.ErrorResponse -> {
                    findViewById<TextView>(R.id.textStatus)?.text = "错误: ${response.message}"
                }
                else -> {
                    findViewById<TextView>(R.id.textStatus)?.text = "准备就绪"
                }
            }
        }
    }

    private fun updateSendButtonState() {
        val text = findViewById<EditText>(R.id.editTextInput)?.text?.toString() ?: ""
        val hasContent = text.isNotBlank() || pendingScreenshotPath != null
        val btnSend = findViewById<FrameLayout>(R.id.btnSend)
        btnSend?.isEnabled = hasContent
        btnSend?.alpha = if (hasContent) 1f else 0.5f
    }

    private fun observeMediaStates() {
        lifecycleScope.launch {
            mediaManager.isRecording.collect { recording ->
                // 更新录音状态 UI
            }
        }

        lifecycleScope.launch {
            mediaManager.transcription.collect { text ->
                if (isRecording && text.isNotBlank()) {
                    runOnUiThread {
                        findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.VISIBLE
                        findViewById<TextView>(R.id.textLiveTranscription)?.text = text
                    }
                }
            }
        }

        lifecycleScope.launch {
            mediaManager.isSpeaking.collect { speaking ->
                runOnUiThread {
                    findViewById<FrameLayout>(R.id.btnInterrupt)?.visibility = if (speaking) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun finishWithAnimation() {
        finish()
        overridePendingTransition(0, R.anim.slide_down)
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaManager.stopSpeaking()
        stopMediaProjection()

        if (sessionId.isNotEmpty()) {
            slidingWindowMemory.forget(sessionId)
        }
    }
}
