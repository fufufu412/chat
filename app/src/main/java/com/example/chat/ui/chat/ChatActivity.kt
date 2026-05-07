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
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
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
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.ActivityChatBinding
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.service.ChatBackgroundService
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.net.toUri
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.components.scaleIn
import com.example.chat.ui.components.scaleOut
import com.example.chat.ui.components.slideUp
import com.example.chat.ui.components.slideDown
import com.example.chat.ui.components.fadeIn
import com.example.chat.ui.components.fadeOut
import com.example.chat.ui.components.VoiceRecordingOverlay
import com.example.chat.ui.components.CameraManager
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

    @Inject
    lateinit var secureStorage: com.example.chat.infra.storage.SecureStorage

    private val adapter = ChatMessageAdapter(
        onImageClick = { imageUri ->
            // Preview user image when clicking attachment indicator
            showImagePreviewDialog(imageUri)
        },
        onBotImageClick = { imageUrl ->
            // Download bot image to gallery
            downloadImageToGallery(imageUrl)
        },
        onBotMessageDoubleClick = { messageId ->
            // 双击 Bot 头像显示对应日志
            showLogForMessage(messageId)
        },
        onQuoteMessage = { message ->
            // 长按消息引用
            val isImage = message.localImageUri != null || message.imageUrl != null
            val content = if (isImage) "[图片]" else message.content
            val sender = if (message.sender == Sender.USER) "我" else viewModel.uiState.value.currentRole?.name ?: "AI"

            // 如果是图片消息，需要获取图片的 Base64 数据
            val imageUrl = message.localImageUri ?: message.imageUrl
            android.util.Log.d("ChatActivity", "onQuoteMessage: isImage=$isImage, imageUrl=$imageUrl")

            val imageBase64 = if (isImage && imageUrl != null) {
                // 尝试读取图片并转换为 Base64
                try {
                    val path = when {
                        imageUrl.startsWith("file://") -> imageUrl.substring(7)
                        imageUrl.startsWith("/") -> imageUrl
                        else -> null
                    }

                    android.util.Log.d("ChatActivity", "onQuoteMessage: path=$path")

                    if (path != null) {
                        val file = java.io.File(path)
                        android.util.Log.d("ChatActivity", "onQuoteMessage: file.exists=${file.exists()}, path=$path")
                        if (file.exists()) {
                            val bytes = file.readBytes()
                            val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                            android.util.Log.d("ChatActivity", "onQuoteMessage: base64 size=${base64.length}")
                            base64
                        } else null
                    } else null
                } catch (e: Exception) {
                    android.util.Log.w("ChatActivity", "Failed to read image for quote: ${e.message}")
                    null
                }
            } else null

            android.util.Log.d("ChatActivity", "onQuoteMessage: final imageBase64=${imageBase64?.length ?: "null"}")
            viewModel.onEvent(ChatUiEvent.QuoteMessage(message.id, sender, content, isImage, imageUrl, imageBase64))
        },
        onQuoteClick = { quotedMessage ->
            // 点击引用预览，显示完整引用内容
            showQuotedMessageDialog(quotedMessage)
        }
    ).also { chatAdapter ->
        // 不使用 AdapterDataObserver，改用 submitList 的 commitCallback 控制滚动
    }

    // Pending image URI (not sent yet)
    private var pendingImageUri: Uri? = null

    // Voice recording overlay state
    private var isVoiceRecordingVisible = false
    private var voiceRecordingDuration = 0
    private var voiceTranscriptionText = ""  // 实时识别的文字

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

    // Camera manager
    private lateinit var cameraManager: CameraManager

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Pre-load thinking animation frames
        ThinkingAnimationHelper.loadFrames(this)

        // Initialize camera manager
        cameraManager = CameraManager(
            activity = this,
            onImageCaptured = { uri ->
                pendingImageUri = uri
                showImagePreviewForSending(uri)
            },
            onError = { error ->
                Snackbar.make(binding.root, error, Snackbar.LENGTH_SHORT).show()
            }
        )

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

                // 显示危险操作确认对话框
                com.example.chat.infra.androidtool.DangerousOperationConfirmDialog.show(
                    activity = this@ChatActivity,
                    operation = operation,
                    targetPackage = targetPackage,
                    onResult = onResult
                )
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

        // 清除该角色的任务通知（无论是通过通知点击还是手动进入）
        val roleId = viewModel.uiState.value.currentRole?.id
            ?: intent.getStringExtra(EXTRA_ROLE_ID)
        roleId?.let {
            NotificationHelper.cancelRecentTaskNotifications(this, it)
        }
    }

    override fun onPause() {
        super.onPause()
        // 保存草稿
        val inputText = binding.editTextInput.text?.toString() ?: ""
        viewModel.onEvent(ChatUiEvent.UpdateInputText(inputText))
        viewModel.onEvent(ChatUiEvent.SaveDraft)
        // Update foreground state and show foreground notification
        viewModel.setInForeground(false)
        ChatBackgroundService.showNotification(this)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUI() {
        // RecyclerView - oldest at top, newest at bottom（标准聊天布局）
        val lm = LinearLayoutManager(this).apply {
            reverseLayout = false  // 正常顺序：顶部最旧，底部最新
            stackFromEnd = false     // 从顶部开始堆叠，新消息向下扩展
        }
        binding.recyclerMessages.apply {
            layoutManager = lm
            // 禁用 item 加载动画，避免首次加载时从顶部滑动
            itemAnimator = null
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

        // Setup Compose voice recording overlay
        setupVoiceRecordingCompose()

        // 设置根布局触摸监听器，点击外部区域关闭菜单栏
        setupRootTouchListener()

        // Voice button - press and hold to record
        binding.btnVoice.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED) {
                        viewModel.onEvent(ChatUiEvent.StartRecording)
                        showVoiceRecordingOverlay(true)
                    } else {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    binding.btnVoice.performClick()
                    // Released - stop and send
                    viewModel.onEvent(ChatUiEvent.StopRecording)
                    showVoiceRecordingOverlay(false)
                    true
                }
                else -> false
            }
        }

        // Speaker button - toggle TTS playback
        binding.btnSpeaker.setOnClickListener {
            viewModel.onEvent(ChatUiEvent.ToggleSpeaker)
        }

        // Back button - return to role config activity
        binding.btnBack.setOnClickListener {
            startActivity(android.content.Intent(this, com.example.chat.ui.role.RoleConfigActivity::class.java))
            finish()
        }

        // Role settings button - configure realtime voice for current role
        binding.btnRoleSettings.setOnClickListener {
            showRoleRealtimeVoiceDialog()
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

        // Expand menu - take photo
        binding.btnSelectCamera.setOnClickListener {
            hideExpandMenu()
            cameraManager.launchCamera()
        }

        // Expand menu - select emoji sticker
        binding.btnSelectEmoji.setOnClickListener {
            hideExpandMenu()
            showEmojiPicker()
        }

        // Expand menu - voice call
        binding.btnSelectVoiceCall.setOnClickListener {
            hideExpandMenu()
            val roleId = viewModel.uiState.value.currentRole?.id
            val intent = android.content.Intent(this, com.example.chat.ui.voicecall.VoiceCallActivity::class.java)
            intent.putExtra(com.example.chat.ui.voicecall.VoiceCallActivity.EXTRA_ROLE_ID, roleId)
            startActivity(intent)
            // 添加过渡动画
            overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
        }

        // Remove image button
        binding.btnRemoveImage.setOnClickListener {
            clearPendingImage()
        }

        // Remove quote button
        binding.btnRemoveQuote.setOnClickListener {
            viewModel.onEvent(ChatUiEvent.RemoveQuote)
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

    /**
     * Setup Compose voice recording overlay
     */
    private fun setupVoiceRecordingCompose() {
        binding.voiceRecordingComposeView.setContent {
            VoiceRecordingOverlay(
                isVisible = isVoiceRecordingVisible,
                duration = voiceRecordingDuration,
                transcriptionText = voiceTranscriptionText
            )
        }
    }

    /**
     * Show/hide voice recording overlay
     */
    private fun showVoiceRecordingOverlay(show: Boolean) {
        isVoiceRecordingVisible = show
        if (!show) {
            voiceRecordingDuration = 0
            voiceTranscriptionText = ""
        }
        binding.voiceRecordingComposeView.isVisible = show
        binding.voiceRecordingComposeView.setContent {
            VoiceRecordingOverlay(
                isVisible = isVoiceRecordingVisible,
                duration = voiceRecordingDuration,
                transcriptionText = voiceTranscriptionText
            )
        }
    }

    private fun showImagePreviewForSending(uri: Uri) {
        binding.imagePreviewContainer.scaleIn(300)
        binding.imagePreview.load(uri) {
            crossfade(true)
            placeholder(R.drawable.pixel_placeholder)
        }
        updateSendButtonState()
    }

    private fun clearPendingImage() {
        pendingImageUri = null
        binding.imagePreviewContainer.scaleOut(200) {
            binding.imagePreview.setImageDrawable(null)
        }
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
        if (isExpandMenuVisible) return
        isExpandMenuVisible = true
        hideEmojiPicker()
        binding.expandMenuContainer.slideUp(150)
    }

    private fun hideExpandMenu() {
        if (!isExpandMenuVisible) return
        isExpandMenuVisible = false
        binding.expandMenuContainer.slideDown(120)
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
        isExpandMenuVisible = false

        // 隐藏表情包和图片按钮
        binding.btnSelectEmoji.isVisible = false
        binding.btnSelectImage.isVisible = false

        // Load emoji stickers if not already loaded (预加载)
        if (emojiStickerAdapter == null) {
            lifecycleScope.launch {
                val stickers = EmojiStickerLoader.loadStickersFromAssets(this@ChatActivity)
                emojiStickerAdapter = EmojiStickerAdapter(stickers) { sticker ->
                    onEmojiStickerSelected(sticker)
                }
                binding.recyclerEmojiStickers.apply {
                    layoutManager = GridLayoutManager(this@ChatActivity, 6)
                    adapter = emojiStickerAdapter
                }
            }
        }

        // 平滑交叉过渡：展开菜单淡出，表情包选择器淡入，同时进行
        binding.emojiPickerContainer.alpha = 0f
        binding.emojiPickerContainer.visibility = View.VISIBLE

        // 同时执行两个动画
        binding.expandMenuContainer.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                binding.expandMenuContainer.visibility = View.GONE
                binding.expandMenuContainer.alpha = 1f
            }
            .start()

        binding.emojiPickerContainer.animate()
            .alpha(1f)
            .setDuration(150)
            .start()
    }

    private fun hideEmojiPicker() {
        if (!isEmojiPickerVisible) return
        isEmojiPickerVisible = false

        // 平滑交叉过渡：表情包选择器淡出，展开菜单淡入
        binding.expandMenuContainer.alpha = 0f
        binding.expandMenuContainer.visibility = View.VISIBLE

        binding.emojiPickerContainer.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                binding.emojiPickerContainer.visibility = View.GONE
                binding.emojiPickerContainer.alpha = 1f
                // 动画结束后显示表情包和图片按钮
                binding.btnSelectEmoji.isVisible = true
                binding.btnSelectImage.isVisible = true
            }
            .start()

        binding.expandMenuContainer.animate()
            .alpha(1f)
            .setDuration(150)
            .start()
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

    /**
     * 设置根布局触摸监听器，点击外部区域关闭菜单栏
     */
    private fun setupRootTouchListener() {
        binding.rootContainer.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                // 如果菜单栏展开，点击任意位置关闭
                if (isExpandMenuVisible) {
                    hideExpandMenu()
                    true
                } else if (isEmojiPickerVisible) {
                    hideEmojiPicker()
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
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

    private fun scrollToBottom(animate: Boolean = false) {
        val itemCount = adapter.itemCount
        if (itemCount > 0) {
            val position = itemCount - 1 // 最新消息在最后
            // 使用 post 确保在列表更新完成后再滚动
            binding.recyclerMessages.post {
                if (animate) {
                    binding.recyclerMessages.smoothScrollToPosition(position)
                } else {
                    binding.recyclerMessages.scrollToPosition(position)
                }
            }
        }
    }

    /**
     * 滚动到底部，支持图片/表情包消息
     * 由于图片是异步加载的，需要延迟重新滚动以确保图片加载完成后高度变化能正确处理
     */
    private fun scrollToBottomWithImageSupport() {
        val layoutManager = binding.recyclerMessages.layoutManager as? LinearLayoutManager ?: return
        val itemCount = adapter.itemCount
        if (itemCount == 0) return

        val lastPosition = itemCount - 1

        // 第一次滚动：立即滚动到最新消息
        layoutManager.scrollToPositionWithOffset(lastPosition, 0)

        // 延迟重新滚动：等待图片加载完成后重新调整滚动位置
        // 图片加载通常需要 100-300ms，这里使用 200ms 延迟
        binding.recyclerMessages.postDelayed({
            layoutManager.scrollToPositionWithOffset(lastPosition, 0)
        }, 200)

        // 再次延迟滚动：确保 GIF 动画表情包也能正确处理
        binding.recyclerMessages.postDelayed({
            layoutManager.scrollToPositionWithOffset(lastPosition, 0)
        }, 500)
    }

    private var isFirstMessagesLoad = true

    private fun updateUI(state: ChatUiState) {
        // 处理加载遮罩层 - 首次加载完成后淡出
        if (!state.isInitialLoading && binding.loadingOverlay.visibility == View.VISIBLE) {
            binding.loadingOverlay.animate()
                .alpha(0f)
                .setDuration(300)
                .withEndAction {
                    binding.loadingOverlay.visibility = View.GONE
                }
                .start()
        }

        // Messages - NO typing indicator in message list anymore (显示在顶部栏)
        val displayMessages = state.messages.toList()

        // 在 submitList 前记录旧的 itemCount 和用户是否在底部
        // 注意：adapter.submitList 会调用 splitUserMessages 拆分消息，所以需要比较拆分后的数量
        val oldItemCount = adapter.itemCount
        val lm = binding.recyclerMessages.layoutManager as? LinearLayoutManager
        val wasAtBottom = lm?.let {
            val lastVisible = it.findLastVisibleItemPosition()
            oldItemCount == 0 || lastVisible >= oldItemCount - 3
        } ?: true

        // 计算拆分后的消息数量，用于准确判断是否有新消息
        val newDisplayCount = displayMessages.sumOf { msg ->
            if (msg.sender == Sender.USER && msg.localImageUri != null && msg.content.isNotBlank() && !msg.hideTextInBubble) 2L else 1L
        }
        val hasNewMessages = newDisplayCount > oldItemCount

        adapter.submitList(displayMessages) {
            // commitCallback: diff 已应用到 adapter
            // 使用嵌套 post 确保在布局完成后再滚动
            val shouldScroll = when {
                // 首次加载：滚动到底部（最新的消息）
                isFirstMessagesLoad && displayMessages.isNotEmpty() -> {
                    true
                }
                // 新消息到达且用户在底部：自动滚动到底部（最新的消息）
                wasAtBottom && hasNewMessages -> true
                // 流式输出时：如果用户在底部，持续滚动到底部
                state.isTyping && wasAtBottom -> true
                else -> false
            }
            if (shouldScroll) {
                binding.recyclerMessages.post {
                    binding.recyclerMessages.post {
                        scrollToBottomWithImageSupport()
                    }
                }
            }
            // 在滚动处理后再标记首次加载完成
            if (isFirstMessagesLoad && displayMessages.isNotEmpty()) {
                isFirstMessagesLoad = false
            }
        }

        // Top bar typing status (类似微信)
        binding.textTypingStatus.apply {
            isVisible = state.isTyping
            text = when {
                state.isGeneratingImage -> "正在火急火燎的绘制中..."
                state.typingMessage.isNotBlank() -> state.typingMessage
                else -> "思考中..."
            }
        }

        // 思考时隐藏昵称，不思考时显示昵称
        binding.textRoleName.isVisible = !state.isTyping

        // Input
        binding.editTextInput.setText(state.inputText)

        // Quote preview
        val quotedMessage = state.quotedMessage
        if (quotedMessage != null) {
            binding.quotePreviewContainer.visibility = View.VISIBLE
            binding.textQuoteSender.text = quotedMessage.sender
            binding.textQuoteContent.text = quotedMessage.content
        } else {
            binding.quotePreviewContainer.visibility = View.GONE
        }

        // Recording state
        binding.btnVoice.setImageResource(
            if (state.isRecording) R.drawable.ic_mic_off else R.drawable.ic_mic
        )
        binding.voiceIndicator.isVisible = state.isRecording

        // Speaker icon - shows speaker_off when TTS is disabled or speaking, speaker when TTS enabled and idle
        binding.btnSpeaker.setImageResource(
            if (!state.ttsEnabled || state.isSpeaking) R.drawable.ic_speaker_off else R.drawable.ic_speaker
        )

        // Recording duration timer - update Compose overlay
        if (state.isRecording) {
            voiceRecordingDuration = state.recordingDuration
            voiceTranscriptionText = state.liveTranscription  // 实时识别文字
            binding.voiceRecordingComposeView.setContent {
                VoiceRecordingOverlay(
                    isVisible = isVoiceRecordingVisible,
                    duration = voiceRecordingDuration,
                    transcriptionText = voiceTranscriptionText
                )
            }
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
        if (state.isToolsExpanded) {
            binding.toolsContainer.fadeIn(200)
        } else {
            binding.toolsContainer.fadeOut(150)
        }
        updateToolsChips(state)

        // Tool calls - only show in pill (top), bottom panel is hidden
        updateToolCallPill(state)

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
            setBackgroundTint(getColor(R.color.error))
            setTextColor(getColor(R.color.button_text))
        }.show()
    }

    /**
     * 显示指定消息的日志（双击Bot头像触发）
     */
    private fun showLogForMessage(messageId: String) {
        android.util.Log.d("ChatActivity", "showLogForMessage called: $messageId")
        val intent = android.content.Intent(this, com.example.chat.ui.log.MessageLogActivity::class.java)
        intent.putExtra(com.example.chat.ui.log.MessageLogActivity.EXTRA_MESSAGE_ID, messageId)
        startActivity(intent)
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

        textToolName.text = info.name
        textToolArguments.text = formatJsonConcise(info.arguments)
    }

    /**
     * Update the Live Island (灵动岛) for tool calls
     * 现代简约设计，显示完整工具名
     *
     * 逻辑：
     * 1. 有工具调用时显示对应状态（加载中/成功/错误）
     * 2. 成功/错误状态不自动消失，等待新工具信息或最终回复完成
     * 3. 最终回复完成时（isLoading=false, isTyping=false, 无工具调用）才隐藏
     */
    private fun updateToolCallPill(state: ChatUiState) {
        val hasToolCalls = state.currentToolCalls.isNotEmpty()
        val firstTool = state.currentToolCalls.firstOrNull()

        android.util.Log.d("ChatActivity", "updateToolCallPill: hasToolCalls=$hasToolCalls, isWaiting=${state.isWaitingForToolResults}, isLoading=${state.isLoading}, isTyping=${state.isTyping}, currentToolCalls.size=${state.currentToolCalls.size}")

        // Always hide the bottom panel - we only show in the Live Island now
        binding.toolCallsContainer.fadeOut(150)

        when {
            // 有工具调用 - 显示工具状态
            hasToolCalls && firstTool != null -> {
                val isLoading = firstTool.isLoading
                val hasError = firstTool.error != null
                val hasResult = firstTool.result != null

                android.util.Log.d("ChatActivity", "Tool state: toolName=${firstTool.name}, isLoading=$isLoading, hasError=$hasError, hasResult=$hasResult")

                when {
                    hasError -> {
                        binding.liveIsland.setState(
                            LiveIslandView.State.Error(firstTool.name)
                        )
                    }
                    hasResult && !isLoading -> {
                        // 工具执行完成，显示成功状态，但不自动隐藏
                        binding.liveIsland.setState(
                            LiveIslandView.State.Success(firstTool.name)
                        )
                    }
                    else -> {
                        // 工具正在执行
                        binding.liveIsland.setState(
                            LiveIslandView.State.Loading(firstTool.name)
                        )
                    }
                }
            }
            // 等待工具结果但没有工具调用 - 显示处理中
            state.isWaitingForToolResults -> {
                binding.liveIsland.setState(
                    LiveIslandView.State.Loading("处理中")
                )
            }
            // 最终回复完成（不在加载、不在打字、无工具调用）- 隐藏灵动岛
            !state.isLoading && !state.isTyping -> {
                binding.liveIsland.setState(LiveIslandView.State.Hidden)
            }
            // 其他情况保持当前状态，不主动隐藏
            else -> {
                // 保持当前状态
            }
        }
    }

    private fun formatJsonConcise(json: String): String {
        return try {
            val gson = com.google.gson.GsonBuilder().create()
            val parsed = gson.fromJson(json, Map::class.java)
            parsed.entries.joinToString(", ") { "${it.key}: ${it.value}" }
        } catch (e: Exception) {
            json
        }
    }

    /**
     * 显示完整引用消息对话框
     */
    private fun showQuotedMessageDialog(quotedMessage: QuotedMessage) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_quoted_message, null)
        val textSender = dialogView.findViewById<TextView>(R.id.textQuoteSender)
        val textContent = dialogView.findViewById<TextView>(R.id.textQuoteContent)
        val imageContent = dialogView.findViewById<ImageView>(R.id.imageQuoteContent)

        textSender.text = quotedMessage.sender

        if (quotedMessage.isImage) {
            // 图片消息：显示图片
            textContent.visibility = View.GONE
            imageContent.visibility = View.VISIBLE

            val imageUrl = quotedMessage.imageUrl
            if (!imageUrl.isNullOrEmpty()) {
                // 加载图片
                if (imageUrl.startsWith("/") || imageUrl.startsWith("file://")) {
                    val path = if (imageUrl.startsWith("file://")) imageUrl.substring(7) else imageUrl
                    val file = java.io.File(path)
                    if (file.exists()) {
                        imageContent.load(file) {
                            crossfade(true)
                        }
                    }
                } else {
                    imageContent.load(imageUrl) {
                        crossfade(true)
                    }
                }
            }
        } else {
            // 文字消息：显示文字
            textContent.visibility = View.VISIBLE
            imageContent.visibility = View.GONE
            textContent.text = quotedMessage.content
        }

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setView(dialogView)
            .setPositiveButton("关闭", null)
            .show()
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

                val imageBytes: ByteArray

                // 判断是否为本地文件路径
                if (imageUrl.startsWith("/data/") || imageUrl.startsWith("file://")) {
                    // 本地文件：直接读取文件
                    withContext(Dispatchers.IO) {
                        val file = if (imageUrl.startsWith("file://")) {
                            java.io.File(imageUrl.removePrefix("file://"))
                        } else {
                            java.io.File(imageUrl)
                        }
                        if (!file.exists()) {
                            throw Exception("文件不存在")
                        }
                        imageBytes = file.readBytes()
                    }
                } else {
                    // 网络 URL：下载图片
                    val client = okhttp3.OkHttpClient()
                    val request = okhttp3.Request.Builder().url(imageUrl).build()
                    imageBytes = withContext(Dispatchers.IO) {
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

    /**
     * 显示角色实时语音音色配置对话框
     */
    private fun showRoleRealtimeVoiceDialog() {
        val role = viewModel.uiState.value.currentRole
        if (role == null) {
            Snackbar.make(binding.root, "请先选择一个角色", Snackbar.LENGTH_SHORT).show()
            return
        }

        // O版本实时语音音色列表（注意：不是TTS的Moon版本）
        val voices = arrayOf(
            com.example.chat.infra.storage.SecureStorage.VOICE_VV to "VV - 活泼灵动女声",
            com.example.chat.infra.storage.SecureStorage.VOICE_XIAOHE to "小荷 - 甜美活泼台湾口音女声",
            com.example.chat.infra.storage.SecureStorage.VOICE_YUNZHOU to "云舟 - 清爽沉稳男声",
            com.example.chat.infra.storage.SecureStorage.VOICE_XIAOTIAN to "小天 - 清爽磁性男声"
        )

        val currentVoice = secureStorage.getRoleRealtimeVoice(role.id)
        val currentIndex = voices.indexOfFirst { it.first == currentVoice }.coerceAtLeast(0)

        com.example.chat.ui.settings.ModernDialogHelper.showListDialog(
            context = this,
            title = "「${role.name}」的语音音色",
            items = voices.map { it.second }.toTypedArray(),
            selectedIndex = currentIndex
        ) { which ->
            val selectedVoice = voices[which].first
            secureStorage.storeRoleRealtimeVoice(role.id, selectedVoice)
            Snackbar.make(binding.root, "已设置「${role.name}」的语音音色为 ${voices[which].second}", Snackbar.LENGTH_SHORT).show()
        }
    }
}
