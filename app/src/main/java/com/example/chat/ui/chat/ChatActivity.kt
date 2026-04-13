package com.example.chat.ui.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ActivityChatBinding
import com.example.chat.infra.service.ChatBackgroundService
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.net.toUri
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject

@AndroidEntryPoint
class ChatActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_SCROLL_TO_LATEST = "scroll_to_latest"
    }

    private lateinit var binding: ActivityChatBinding
    private val viewModel: ChatViewModel by viewModels()

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    private val adapter = ChatMessageAdapter(
        onImageClick = { imageUri ->
            // Preview user image when clicking attachment indicator
            showImagePreviewDialog(imageUri)
        },
        onBotImageClick = { imageUrl ->
            // Download bot image to gallery
            downloadImageToGallery(imageUrl)
        },
        onViewLog = { messageId ->
            // Open message log activity
            val intent = Intent(this, com.example.chat.ui.log.MessageLogActivity::class.java)
            intent.putExtra(com.example.chat.ui.log.MessageLogActivity.EXTRA_MESSAGE_ID, messageId)
            startActivity(intent)
        }
    )

    // Pending image URI (not sent yet)
    private var pendingImageUri: Uri? = null

    // Voice recording touch tracking
    private var voiceTouchStartY = 0f
    private val cancelThreshold = 100f  // pixels to slide up to cancel

    // Permission request launcher
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.onEvent(ChatUiEvent.StartRecording)
        } else {
            Snackbar.make(binding.root, "需要麦克风权限才能使用语音输入", Snackbar.LENGTH_SHORT).show()
        }
    }

    // Image picker launcher
    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            // Take persistable permission
            try {
                contentResolver.takePersistableUriPermission(
                    it,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                // Permission may not be persistable
            }
            pendingImageUri = it
            showImagePreviewForSending(it)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Pre-load thinking animation frames
        ThinkingAnimationHelper.loadFrames(this)

        // Set up AndroidToolCenter authorization callback
        setupAndroidToolCenter()

        setupWindowInsets()
        setupUI()
        observeState()

        // 处理返回键，返回到信息界面而不是退出应用
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                startActivity(Intent(this@ChatActivity, com.example.chat.ui.role.RoleConfigActivity::class.java))
                finish()
            }
        })
    }

    /**
     * Set up AndroidToolCenter authorization callback
     */
    private fun setupAndroidToolCenter() {
        val androidToolCenter = com.example.chat.infra.androidtool.AndroidToolCenter.getInstance(this)
        androidToolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            runOnUiThread {
                // Check if device control is enabled in settings
                if (!preferencesStorage.deviceControlEnabled) {
                    // Device control is disabled, deny authorization
                    android.widget.Toast.makeText(
                        this@ChatActivity,
                        "设备控制功能未开启，请在设置中开启",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onResult(false)
                    return@runOnUiThread
                }

                // Device control is enabled, auto-authorize
                onResult(true)
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // 点击空白区域收起展开的菜单和表情包选择器
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val expandMenu = binding.expandMenuContainer
            val emojiPicker = binding.emojiPickerContainer

            // 如果展开菜单或表情包选择器可见，检查点击位置
            if (expandMenu.isVisible || emojiPicker.isVisible) {
                val touchY = ev.y
                val inputArea = binding.inputAreaContainer
                val inputTop = inputArea.top

                android.util.Log.d("ChatActivity", "dispatchTouchEvent: touchY=$touchY, inputTop=$inputTop")

                // 如果点击在输入区域之上（空白区域），收起菜单
                if (touchY < inputTop) {
                    hideExpandMenu()
                    hideEmojiPicker()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun setupWindowInsets() {
        // 监听键盘：在 decor view 上监听 global layout 变化
        val decorView = window.decorView
        decorView.viewTreeObserver.addOnGlobalLayoutListener {
            val decorRect = android.graphics.Rect()
            decorView.getWindowVisibleDisplayFrame(decorRect)

            val screenHeight = decorView.rootView.height
            val keyboardHeight = screenHeight - decorRect.bottom

            val isKeyboardVisible = keyboardHeight > screenHeight * 0.15

            val translationY = if (isKeyboardVisible) -keyboardHeight.toFloat() else 0f
            binding.inputAreaContainer.translationY = translationY

            android.util.Log.d("ChatActivity", "kbH=$keyboardHeight screenH=$screenHeight decorBtm=${decorRect.bottom} visible=$isKeyboardVisible")
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh role in case it was edited in RoleConfigActivity
        viewModel.onEvent(ChatUiEvent.RefreshRole)
        // Update foreground state and hide foreground notification
        viewModel.setInForeground(true)
        ChatBackgroundService.hideNotification(this)
    }

    override fun onPause() {
        super.onPause()
        // Update foreground state and show foreground notification
        viewModel.setInForeground(false)
        ChatBackgroundService.showNotification(this)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUI() {
        // RecyclerView - oldest at top, newest at bottom
        binding.recyclerMessages.apply {
            layoutManager = LinearLayoutManager(this@ChatActivity, LinearLayoutManager.VERTICAL, false)
            adapter = this@ChatActivity.adapter
        }

        // Input field
        binding.editTextInput.apply {
            doAfterTextChanged { text ->
                updateSendButtonState()
            }

            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendMessage()
                    true
                } else false
            }

            // 点击输入框时收起展开的菜单和表情包选择器
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    hideExpandMenu()
                    hideEmojiPicker()
                }
            }
        }

        // Send button
        binding.btnSend.setOnClickListener { sendMessage() }

        // Voice button - press and hold to record
        binding.btnVoice.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    voiceTouchStartY = event.y
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED) {
                        viewModel.onEvent(ChatUiEvent.StartRecording)
                        binding.voiceRecordingOverlay.isVisible = true
                    } else {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = voiceTouchStartY - event.y
                    binding.btnVoice.performClick()
                    if (dy > cancelThreshold) {
                        // Slid up - cancel recording
                        viewModel.onEvent(ChatUiEvent.CancelRecording)
                    } else {
                        // Released - stop and send
                        viewModel.onEvent(ChatUiEvent.StopRecording)
                    }
                    binding.voiceRecordingOverlay.isVisible = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = voiceTouchStartY - event.y
                    if (dy > cancelThreshold) {
                        binding.textRecordingHint.text = "松开发送"
                    } else {
                        binding.textRecordingHint.text = "手指上滑取消"
                    }
                    true
                }
                else -> false
            }
        }

        // Speaker button - toggle TTS playback
        binding.btnSpeaker.setOnClickListener {
            viewModel.onEvent(ChatUiEvent.ToggleSpeaker)
        }

        // Menu button - removed, back key handles navigation

        // + button - toggle expand menu
        binding.btnAttachImage.setOnClickListener {
            toggleExpandMenu()
        }

        // Expand menu - select image
        binding.btnSelectImage.setOnClickListener {
            hideExpandMenu()
            imagePickerLauncher.launch("image/*")
        }

        // Expand menu - select emoji sticker
        binding.btnSelectEmoji.setOnClickListener {
            hideExpandMenu()
            showEmojiPicker()
        }

        // Remove image button
        binding.btnRemoveImage.setOnClickListener {
            clearPendingImage()
        }

        // Tools toggle (long press on attach button)
        binding.btnAttachImage.setOnLongClickListener {
            viewModel.onEvent(ChatUiEvent.ToggleToolsPanel)
            true
        }

        // Remove the old long click listener on attach button (tools panel is now separate)
        // Tools toggle is now handled differently

        // Refresh tools button
        binding.btnRefreshTools.setOnClickListener {
            viewModel.onEvent(ChatUiEvent.RefreshTools)
        }

        // Load user avatar for chat messages
        val avatarPath = preferencesStorage.userAvatarPath
        if (avatarPath != null) {
            val avatarFile = java.io.File(avatarPath)
            if (avatarFile.exists()) {
                adapter.setUserAvatarPath(avatarPath)
            }
        }
    }

    private fun showImagePreviewForSending(uri: Uri) {
        binding.imagePreviewContainer.isVisible = true
        binding.imagePreview.load(uri) {
            crossfade(true)
            placeholder(R.drawable.pixel_placeholder)
        }
        updateSendButtonState()
    }

    private fun clearPendingImage() {
        pendingImageUri = null
        binding.imagePreviewContainer.isVisible = false
        binding.imagePreview.setImageDrawable(null)
        updateSendButtonState()
    }

    // Expand menu state
    private var isExpandMenuVisible = false

    private fun toggleExpandMenu() {
        if (isExpandMenuVisible) {
            hideExpandMenu()
        } else {
            showExpandMenu()
        }
    }

    private fun showExpandMenu() {
        isExpandMenuVisible = true
        binding.expandMenuContainer.isVisible = true
        hideEmojiPicker()
    }

    private fun hideExpandMenu() {
        isExpandMenuVisible = false
        binding.expandMenuContainer.isVisible = false
    }

    // Emoji picker state
    private var isEmojiPickerVisible = false
    private var emojiStickerAdapter: EmojiStickerAdapter? = null

    private fun showEmojiPicker() {
        if (isEmojiPickerVisible) {
            hideEmojiPicker()
            return
        }

        isEmojiPickerVisible = true
        binding.emojiPickerContainer.isVisible = true

        // Load emoji stickers if not already loaded
        if (emojiStickerAdapter == null) {
            val stickers = EmojiStickerLoader.loadStickersFromAssets(this)
            emojiStickerAdapter = EmojiStickerAdapter(stickers) { sticker ->
                onEmojiStickerSelected(sticker)
            }
            binding.recyclerEmojiStickers.apply {
                layoutManager = GridLayoutManager(this@ChatActivity, 6)
                adapter = emojiStickerAdapter
            }
        }
    }

    private fun hideEmojiPicker() {
        isEmojiPickerVisible = false
        binding.emojiPickerContainer.isVisible = false
    }

    private fun onEmojiStickerSelected(sticker: EmojiSticker) {
        // Copy emoji sticker to cache and send directly
        lifecycleScope.launch {
            val cacheUri = EmojiStickerLoader.copyToCache(this@ChatActivity, sticker)
            if (cacheUri != null) {
                // 发送表情包：text 是 sticker.name（发送给大模型），hideTextInBubble=true（气泡中不显示文字）
                viewModel.onEvent(ChatUiEvent.SendMessage(sticker.name, cacheUri.toString(), hideTextInBubble = true))
                hideEmojiPicker()
            } else {
                Snackbar.make(binding.root, "表情包发送失败", Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateSendButtonState() {
        val hasText = !binding.editTextInput.text.isNullOrBlank()
        val hasImage = pendingImageUri != null
        binding.btnSend.isEnabled = hasText || hasImage
        binding.btnSend.alpha = if (hasText || hasImage) 1f else 0.5f
    }

    private fun sendMessage() {
        val text = binding.editTextInput.text?.toString() ?: ""
        val imageUri = pendingImageUri?.toString()

        if (text.isNotBlank() || imageUri != null) {
            viewModel.onEvent(ChatUiEvent.SendMessage(text, imageUri))
            binding.editTextInput.text?.clear()
            clearPendingImage()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    updateUI(state)
                }
            }
        }
    }

    private fun scrollToBottom() {
        val itemCount = adapter.itemCount
        if (itemCount > 0) {
            binding.recyclerMessages.post {
                binding.recyclerMessages.smoothScrollToPosition(itemCount - 1)
            }
        }
    }

    private fun updateUI(state: ChatUiState) {
        // Messages - include typing indicator if needed
        val displayMessages = if (state.isTyping) {
            val typingContent = if (state.isGeneratingImage) {
                "IMAGE_GEN_LOADING"
            } else {
                "TEXT"
            }
            val baseMessages = state.messages.toList()
            val typingMsg = ChatUiMessage(
                id = "typing_${System.currentTimeMillis()}",
                sender = com.example.chat.core.memory.Sender.TYPING,
                type = typingContent,
                content = if (state.isGeneratingImage) "正在火急火燎的绘制中..." else state.typingMessage,
                timestamp = System.currentTimeMillis()
            )
            baseMessages + typingMsg
        } else {
            state.messages.toList()
        }

        adapter.submitList(displayMessages) {
            scrollToBottom()
        }

        // Input
        binding.editTextInput.setText(state.inputText)

        // Recording state
        binding.btnVoice.setImageResource(
            if (state.isRecording) R.drawable.ic_mic_off else R.drawable.ic_mic
        )
        binding.voiceIndicator.isVisible = state.isRecording

        // Speaker icon - shows speaker_off when TTS is disabled or speaking, speaker when TTS enabled and idle
        binding.btnSpeaker.setImageResource(
            if (!state.ttsEnabled || state.isSpeaking) R.drawable.ic_speaker_off else R.drawable.ic_speaker
        )

        // Recording duration timer
        if (state.isRecording && state.recordingDuration > 0) {
            val minutes = state.recordingDuration / 60
            val seconds = state.recordingDuration % 60
            binding.textRecordingDuration.text = String.format("%d:%02d", minutes, seconds)
        } else {
            binding.textRecordingDuration.text = "0:00"
        }

        // Role name in title and avatar
        state.currentRole?.let { role ->
            binding.textRoleName.text = role.name
            // Set bot avatar for chat messages
            val avatarPath = role.avatar
            if (avatarPath != null) {
                val avatarFile = java.io.File(avatarPath)
                if (avatarFile.exists()) {
                    adapter.setBotAvatarPath(avatarPath)
                }
            }
        }

        // Speaking indicator
        binding.speakingIndicator.isVisible = state.isSpeaking

        // Tools panel
        binding.toolsContainer.isVisible = state.isToolsExpanded
        updateToolsChips(state)

        // Tool calls panel
        updateToolCallsPanel(state)

        // Error
        state.error?.let { error ->
            showPixelError(error)
            viewModel.onEvent(ChatUiEvent.DismissError)
        }
    }

    private fun showPixelError(message: String) {
        com.google.android.material.snackbar.Snackbar.make(
            binding.root,
            message,
            com.google.android.material.snackbar.Snackbar.LENGTH_SHORT
        ).apply {
            setBackgroundTint(getColor(R.color.morandi_error))
            setTextColor(getColor(R.color.morandi_light_text))
        }.show()
    }

    private fun updateToolsChips(state: ChatUiState) {
        binding.chipGroupTools.removeAllViews()

        if (state.availableTools.isEmpty()) {
            val emptyChip = Chip(this).apply {
                text = "无可用工具"
                isCheckable = false
                isClickable = false
            }
            binding.chipGroupTools.addView(emptyChip)
            return
        }

        state.availableTools.forEach { toolWithEnabled ->
            val tool = toolWithEnabled.tool
            val chip = Chip(this).apply {
                text = tool.name
                isCheckable = true
                isChecked = state.enabledToolIds.contains(tool.name)
                setOnCheckedChangeListener { _, _ ->
                    viewModel.onEvent(ChatUiEvent.ToggleTool(tool.name))
                }
                // Show description in tooltip
                setOnLongClickListener {
                    Snackbar.make(binding.root, tool.description, Snackbar.LENGTH_SHORT).show()
                    true
                }
            }
            binding.chipGroupTools.addView(chip)
        }
    }

    private fun updateToolCallsPanel(state: ChatUiState) {
        val hasToolCalls = state.currentToolCalls.isNotEmpty()
        binding.toolCallsContainer.isVisible = hasToolCalls

        if (!hasToolCalls) return

        // Update progress indicator - hidden when all complete
        val allComplete = state.currentToolCalls.all { !it.isLoading }
        binding.toolCallsProgress.isVisible = !allComplete

        // Reuse existing views where possible, update or remove as needed
        val existingIds = mutableSetOf<String>()
        val container = binding.toolCallsList

        state.currentToolCalls.forEach { toolCallInfo ->
            existingIds.add(toolCallInfo.id)

            // Find or create view for this tool call
            val view = container.findViewWithTag<View>("tool_call_${toolCallInfo.id}")
                ?: createToolCallView(toolCallInfo.id).also { container.addView(it) }

            updateToolCallView(view, toolCallInfo)
        }

        // Remove views for tool calls that no longer exist
        val toRemove = mutableListOf<android.view.View>()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val tag = child.tag as? String
            if (tag != null && tag.startsWith("tool_call_") && !existingIds.contains(tag.removePrefix("tool_call_"))) {
                toRemove.add(child)
            }
        }
        toRemove.forEach { container.removeView(it) }
    }

    private fun createToolCallView(toolCallId: String): android.view.View {
        val inflater = layoutInflater
        val view = inflater.inflate(R.layout.item_tool_call, binding.toolCallsList, false)
        view.tag = "tool_call_$toolCallId"
        return view
    }

    private fun updateToolCallView(view: android.view.View, info: ToolCallInfo) {
        val textToolName = view.findViewById<TextView>(R.id.textToolName)
        val textToolArguments = view.findViewById<TextView>(R.id.textToolArguments)
        val textToolResult = view.findViewById<TextView>(R.id.textToolResult)
        val progressTool = view.findViewById<ProgressBar>(R.id.progressTool)
        val iconSuccess = view.findViewById<ImageView>(R.id.iconToolSuccess)
        val iconError = view.findViewById<ImageView>(R.id.iconToolError)

        textToolName.text = info.name
        textToolArguments.text = formatJson(info.arguments)

        if (info.isLoading) {
            progressTool.isVisible = true
            iconSuccess.isVisible = false
            iconError.isVisible = false
            textToolResult.isVisible = false
        } else {
            progressTool.isVisible = false
            textToolResult.isVisible = true
            textToolResult.text = info.result ?: ""

            if (info.error != null) {
                iconError.isVisible = true
                iconSuccess.isVisible = false
                textToolResult.setTextColor(getColor(R.color.morandi_error))
            } else {
                iconSuccess.isVisible = true
                iconError.isVisible = false
                textToolResult.setTextColor(getColor(R.color.miku_text))
            }
        }
    }

    private fun formatJson(json: String): String {
        return try {
            val gson = com.google.gson.GsonBuilder().setPrettyPrinting().create()
            val parsed = gson.fromJson(json, Map::class.java)
            gson.toJson(parsed)
        } catch (e: Exception) {
            json
        }
    }

    private fun showImagePreviewDialog(imageUri: String) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_image_preview, null)
        val imageView = dialogView.findViewById<ImageView>(R.id.imagePreviewFull)
        imageView.setImageURI(imageUri.toUri())

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setView(dialogView)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun downloadImageToGallery(imageUrl: String?) {
        if (imageUrl.isNullOrBlank()) {
            Snackbar.make(binding.root, "图片地址无效", Snackbar.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            try {
                android.util.Log.d("ChatActivity", "Downloading image: $imageUrl")

                // Download image on IO thread
                val client = okhttp3.OkHttpClient()
                val request = okhttp3.Request.Builder().url(imageUrl).build()
                val imageBytes = withContext(Dispatchers.IO) {
                    val response = client.newCall(request).execute()
                    android.util.Log.d("ChatActivity", "Download response code: ${response.code}")

                    if (!response.isSuccessful) {
                        throw Exception("HTTP ${response.code}")
                    }

                    val body = response.body ?: throw Exception("响应为空")

                    val bytes = body.bytes()
                    if (bytes.isEmpty()) {
                        throw Exception("图片数据为空")
                    }
                    bytes
                }

                android.util.Log.d("ChatActivity", "Image size: ${imageBytes.size}")

                // Determine MIME type from URL
                val mimeType = when {
                    imageUrl.contains(".png") -> "image/png"
                    imageUrl.contains(".jpg") || imageUrl.contains(".jpeg") -> "image/jpeg"
                    imageUrl.contains(".gif") -> "image/gif"
                    imageUrl.contains(".webp") -> "image/webp"
                    else -> "image/png"
                }

                // Save to gallery using MediaStore
                val filename = "chat_image_${System.currentTimeMillis()}.jpg"
                val contentValues = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Chat")
                }

                val resolver = contentResolver
                val imageUri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)

                if (imageUri == null) {
                    Snackbar.make(binding.root, "保存失败: 无法创建文件", Snackbar.LENGTH_SHORT).show()
                    return@launch
                }

                resolver.openOutputStream(imageUri)?.use { outputStream ->
                    outputStream.write(imageBytes)
                } ?: run {
                    Snackbar.make(binding.root, "保存失败: 无法写入", Snackbar.LENGTH_SHORT).show()
                    return@launch
                }

                android.util.Log.d("ChatActivity", "Image saved to: $imageUri")
                Snackbar.make(binding.root, "图片已保存到相册", Snackbar.LENGTH_LONG)
                    .setAction("查看") {
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                            setDataAndType(imageUri, mimeType)
                            flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        }
                        startActivity(intent)
                    }
                    .show()
            } catch (e: Exception) {
                android.util.Log.e("ChatActivity", "Download failed", e)
                val errorMsg = e.message ?: e::class.java.simpleName ?: "未知错误"
                Snackbar.make(binding.root, "下载失败: $errorMsg", Snackbar.LENGTH_SHORT).show()
            }
        }
    }
}
