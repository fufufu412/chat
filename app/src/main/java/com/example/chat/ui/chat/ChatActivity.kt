package com.example.chat.ui.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.error.UiErrorAction
import com.example.chat.core.error.UiErrorActionKind
import com.example.chat.core.error.SettingsRoute
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.ActivityChatBinding
import com.example.chat.ui.chat.system.PermissionAndNotificationDelegate
import com.google.android.material.chip.Chip
import com.example.chat.ui.common.ToastTop
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.components.fadeIn
import com.example.chat.ui.components.fadeOut
import com.example.chat.ui.components.MCPAppFloatingManager
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.components.VoiceRecordingOverlay
import com.example.chat.ui.components.CameraManager
import com.example.chat.ui.chat.adapter.ChatMessageAdapter
import com.example.chat.ui.chat.adapter.TypingMessageViewHolder
import com.example.chat.ui.chat.adapter.VoiceMessageViewHolder
import com.example.chat.ui.chat.adapter.ImagePreviewAdapter
import com.example.chat.ui.chat.adapter.FilePreviewAdapter
import com.example.chat.ui.chat.banner.ErrorBannerController
import com.example.chat.ui.chat.keyboard.KeyboardInsetsController
import com.example.chat.ui.chat.message.MessageActionHandler
import com.example.chat.ui.chat.message.MessageListController
import com.example.chat.ui.chat.topbar.TopBarController
import com.example.chat.ui.chat.widget.ContextWindowIndicatorController
import com.example.chat.ui.chat.manager.FilePreviewManager
import com.example.chat.ui.chat.emoji.EmojiSticker
import com.example.chat.ui.chat.emoji.EmojiStickerLoader
import com.example.chat.ui.chat.widget.ToolDisplayInfo
import com.example.chat.ui.chat.widget.FloatingLiveIslandManager
import com.example.chat.ui.chat.widget.TaskStateManager
import com.example.chat.ui.settings.SettingsActivity
import javax.inject.Inject

@AndroidEntryPoint
class ChatActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_SCROLL_TO_LATEST = "scroll_to_latest"

        // 键盘弹起/收起时消息区域和输入框的动画时长（与系统键盘动画接近同步）
        private const val KEYBOARD_ANIM_DURATION = 200L

        // 共享 OkHttpClient，复用连接池
        private val sharedOkHttpClient by lazy { okhttp3.OkHttpClient() }

        // 缓存 typing indicator，避免每次 updateUI 重复分配对象
        private val TYPING_INDICATOR = ChatUiMessage(
            id = "typing_indicator",
            sender = Sender.TYPING,
            type = "TEXT",
            content = "",
            timestamp = 0L
        )

        // 复用 Gson 实例，避免 formatJsonConcise 每次创建新实例
        private val CONCISE_GSON = com.google.gson.GsonBuilder().create()
    }

    private lateinit var binding: ActivityChatBinding
    private val viewModel: ChatViewModel by viewModels()

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var floatingLiveIslandManager: FloatingLiveIslandManager

    /** 灵动岛状态监听器：前台时将状态同步到 typing ViewHolder 中的内嵌卡片 */
    private val islandStateListener = object : FloatingLiveIslandManager.OnIslandStateListener {
        override fun onIslandStateChanged(tasks: List<TaskStateManager.TaskState>) {
            // 在 RecyclerView 中查找 TypingMessageViewHolder
            val count = adapter.itemCount
            if (count == 0) return
            // typing indicator 始终在列表末尾
            val lastPos = count - 1
            val holder = binding.recyclerMessages.findViewHolderForAdapterPosition(lastPos)
            if (holder is TypingMessageViewHolder) {
                holder.updateIsland(tasks)
            }
        }
    }

    @Inject
    lateinit var secureStorage: com.example.chat.infra.storage.SecureStorage

    @Inject
    lateinit var agentSkillLoader: com.example.chat.core.agent.skill.AgentSkillLoader

    @Inject
    lateinit var llmProviderFactory: com.example.chat.infra.llm.LLMProviderFactory

    private lateinit var adapter: ChatMessageAdapter

    // 消息列表控制器：负责滚动行为、typing 过渡、列表提交、头像更新
    private lateinit var messageListController: MessageListController

    // Pending image URIs (not sent yet) - max 5 images
    private val pendingImageUris = mutableListOf<Uri>()
    private lateinit var imagePreviewAdapter: ImagePreviewAdapter

    // 文件上传
    private val filePreviewManager by lazy { FilePreviewManager(applicationContext) }
    private lateinit var filePreviewAdapter: FilePreviewAdapter

    // Voice recording overlay state
    private var isVoiceRecordingVisible = false
    private var voiceRecordingDuration = 0
    private var voiceTranscriptionText = ""  // 实时识别的文字

    // 键盘可见状态：由 KeyboardInsetsController 同步，供 dispatchTouchEvent 触摸监听使用
    private var isKeyboardVisible = false

    // 键盘/IME 联动控制器：负责监听 IME 高度、驱动输入区与消息区 UI 联动、隐藏键盘
    private lateinit var keyboardInsetsController: KeyboardInsetsController

    // 错误横幅状态/动作委托：把 uiError 渲染到 ErrorBannerView，action 点击透传给 handleErrorAction
    private lateinit var errorBannerController: ErrorBannerController

    // 顶栏状态渲染与点击入口委托：负责 topBar 状态栏 padding、角色名/typing status 渲染、返回/设置按钮点击
    private lateinit var topBarController: TopBarController

    // 上下文窗口信息条渲染委托：负责 infoBar 可见性、文案、环形百分比
    private lateinit var contextWindowIndicatorController: ContextWindowIndicatorController

    // 消息二级弹窗与动作处理委托：长按菜单、复制、引用、图片预览、文件预览、分享、下载图片、跳转日志
    private lateinit var messageActionHandler: MessageActionHandler

    // 消息区域 paddingBottom 动画：键盘弹起/收起时驱动消息区域平滑收缩/展开
    private var messagesPaddingAnimator: android.animation.ObjectAnimator? = null

    // Permission request launcher
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.onEvent(ChatUiEvent.StartRecording)
        } else {
            ToastTop.show(binding.root, "需要麦克风权限才能使用语音输入")
        }
    }

    // 会话设置页 launcher：清空聊天记录返回后同步 ViewModel 状态
    private val sessionSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            // 清空聊天记录完成后，让 ViewModel 重新清空 UI 状态
            viewModel.onEvent(ChatUiEvent.ClearChat)
        }
    }

    // Image picker launcher - Photo Picker (bottom sheet gallery style)
    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let {
            if (pendingImageUris.size >= 5) {
                ToastTop.show(binding.root, "最多只能选择5张图片")
                return@registerForActivityResult
            }
            // 立即复制到内部存储，避免 picker URI 临时权限失效
            val localUri = copyUriToLocal(it)
            if (localUri != null) {
                pendingImageUris.add(localUri)
                updateImagePreview()
            } else {
                ToastTop.show(binding.root, "图片读取失败")
            }
        }
    }

    // 文件选择 launcher（SAF，多选，任意 MIME）
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        uris.forEach { uri -> handleSelectedFile(uri) }
    }

    // WebView 文件选择回调（用于 MCP Apps 中的 <input type="file">）
    private var webViewFilePathCallback: android.webkit.ValueCallback<Array<Uri>>? = null

    // WebView 文件选择 launcher（单选）
    private val webViewFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val callback = webViewFilePathCallback
        if (callback != null) {
            if (uri != null) {
                callback.onReceiveValue(arrayOf(uri))
            } else {
                callback.onReceiveValue(null)
            }
            webViewFilePathCallback = null
        }
    }

    // WebView 多文件选择 launcher（多选）
    private val webViewMultiFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val callback = webViewFilePathCallback
        if (callback != null) {
            if (uris.isNotEmpty()) {
                callback.onReceiveValue(uris.toTypedArray())
            } else {
                callback.onReceiveValue(null)
            }
            webViewFilePathCallback = null
        }
    }

    // 文件选择回调（处理 WebView 中的 <input type="file">），在 onCreate / onResume 时绑定到共享 renderer
    private val webViewFileChooserCallback = object : com.example.chat.core.protocol.mcpapps.callback.OnShowFileChooserCallback {
        override fun onShowFileChooser(
            filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
            acceptTypes: Array<out String>,
            captureMode: String?
        ): Boolean {
            Log.d("ChatActivity", "onShowFileChooser callback invoked: acceptTypes=${acceptTypes.toList()}, captureMode=$captureMode")
            // 保存回调，供 launcher 使用
            webViewFilePathCallback = filePathCallback

            // 根据 acceptTypes 确定 MIME 类型
            // acceptTypes 可能是 MIME 类型（如 "image/*"）或扩展名（如 ".xlsx"）
            val mimeTypes = acceptTypes.map { type ->
                when {
                    // 标准 MIME 类型，直接使用
                    type.contains("/") -> type
                    // 扩展名格式，转换为 MIME 类型
                    type == ".xlsx" || type == "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    type == ".xls" || type == "xls" -> "application/vnd.ms-excel"
                    type == ".csv" || type == "csv" -> "text/csv"
                    type == ".pdf" || type == "pdf" -> "application/pdf"
                    type == ".doc" || type == "doc" -> "application/msword"
                    type == ".docx" || type == "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    type == ".txt" || type == "txt" -> "text/plain"
                    type == ".json" || type == "json" -> "application/json"
                    type == ".xml" || type == "xml" -> "application/xml"
                    type == ".zip" || type == "zip" -> "application/zip"
                    else -> "*/*"
                }
            }.filter { it != "*/*" }.toTypedArray()

            // 如果没有有效的 MIME 类型，使用 */*
            val finalMimeTypes = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes

            Log.d("ChatActivity", "Launching file picker with mimeTypes=${finalMimeTypes.toList()}")
            // 根据模式选择单选或多选
            if (captureMode == "open_multiple") {
                webViewMultiFilePickerLauncher.launch(finalMimeTypes)
            } else {
                webViewFilePickerLauncher.launch(finalMimeTypes)
            }
            return true
        }
    }

    /**
     * 将 URI 内容复制到应用内部存储，返回本地 file:/// URI
     * 解决 Photo Picker URI 临时权限问题（content://media/picker/ 离开回调后无法访问）
     */
    private fun copyUriToLocal(uri: Uri): Uri? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val file = java.io.File(cacheDir, "images/${System.currentTimeMillis()}_${uri.lastPathSegment}")
            file.parentFile?.mkdirs()
            inputStream.use { input ->  // 确保 inputStream 关闭
                file.outputStream().use { out -> input.copyTo(out) }
            }
            Uri.fromFile(file)
        } catch (e: Exception) {
            android.util.Log.e("ChatActivity", "Failed to copy URI to local: $uri", e)
            null
        }
    }

    // Camera manager
    private lateinit var cameraManager: CameraManager

    @SuppressLint("InternalInsetResource")
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("ChatActivity", "onCreate started")
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 注入 skillLoader 到 ToolDisplayInfo，使其能动态获取 skill 元数据
        ToolDisplayInfo.skillLoader = agentSkillLoader
        // 注入 MCPManager 到 ToolDisplayInfo，使 MCP 工具名能关联服务器名
        ToolDisplayInfo.mcpManager = viewModel.mcpManager

        // 初始化悬浮窗管理器
        MCPAppFloatingManager.getInstance().attachToRoot(this)

        // 设置 MCP Apps WebView 文件选择回调
        // 注意：必须在 Adapter 创建之前设置，因为 Adapter 会访问 mcpAppsRenderer
        // renderer 为全应用共享单例，前台时把回调指向本界面的 picker
        viewModel.mcpAppsRenderer.fileChooserCallback = webViewFileChooserCallback

        // Initialize camera manager
        cameraManager = CameraManager(
            activity = this,
            onImageCaptured = { uri ->
                if (pendingImageUris.size < 5) {
                    pendingImageUris.add(uri)
                    updateImagePreview()
                } else {
                    ToastTop.show(binding.root, "最多只能选择5张图片")
                }
            },
            onError = { error ->
                ToastTop.show(binding.root, error)
            }
        )

        // Initialize adapter (must be after setContentView to access ViewModel)
        adapter = ChatMessageAdapter(
            onImageClick = { imageUri -> messageActionHandler.showImagePreview(imageUri) },
            onBotImageClick = { imageUrl -> messageActionHandler.downloadImage(imageUrl) },
            onBotMessageDoubleClick = { messageId -> messageActionHandler.showLog(messageId) },
            onMessageLongClick = { message, bubbleView ->
                messageActionHandler.showContextMenu(message, bubbleView)
            },
            onQuoteClick = { quotedMessage -> messageActionHandler.showQuotedDialog(quotedMessage) },
            audioPlayerController = viewModel.getAudioPlayerController(),
            mcpAppsRenderer = viewModel.mcpAppsRenderer,
            mcpManager = viewModel.mcpManager,
            onMCPAppReload = { serverId, uiUri, messageId ->
                // 重新加载 MCP App UI（跳过缓存，指定实例）
                viewModel.reloadMCPAppUI(serverId, uiUri, messageId)
            },
            onMCPAppTtlRenew = { messageId ->
                // TTL 续期（更新消息的 mcpAppTtlExpiresAt 字段）
                viewModel.renewMCPAppTtl(messageId)
            },
            onFileClick = { filePath, fileName, fileType ->
                messageActionHandler.showFilePreview(filePath, fileName, fileType)
            },
            onFileLongPress = { filePath, fileName, fileType ->
                messageActionHandler.shareFile(filePath, fileName, fileType)
            }
        )

        // 初始化消息二级弹窗与动作处理委托
        messageActionHandler = MessageActionHandler(
            activity = this,
            rootView = binding.root,
            lifecycleScope = lifecycleScope,
            onQuoteMessage = { messageId, sender, content, isImage, imageUrl ->
                viewModel.onEvent(ChatUiEvent.QuoteMessage(
                    messageId = messageId,
                    sender = sender,
                    content = content,
                    isImage = isImage,
                    imageUrl = imageUrl,
                    imageBase64 = null
                ))
            },
            onRevokeMessage = { messageId ->
                viewModel.onEvent(ChatUiEvent.RevokeMessage(messageId))
            },
            sharedOkHttpClient = sharedOkHttpClient
        )

        // 初始化附件选择面板委托：接管"+"按钮、5 个 btnSelectXxx、btnRefreshTools 的状态机与回调路由
        attachmentPanelController = com.example.chat.ui.chat.attachment.AttachmentPanelController(
            activity = this,
            rootContainer = binding.rootContainer,
            expandMenuContainer = binding.expandMenuContainer,
            emojiPickerContainer = binding.emojiPickerContainer,
            btnAttachImage = binding.btnAttachImage,
            btnSelectImage = binding.btnSelectImage,
            btnSelectCamera = binding.btnSelectCamera,
            btnSelectEmoji = binding.btnSelectEmoji,
            btnSelectVoiceCall = binding.btnSelectVoiceCall,
            btnSelectFile = binding.btnSelectFile,
            btnRefreshTools = binding.btnRefreshTools,
            recyclerEmojiStickers = binding.recyclerEmojiStickers,
            lifecycleScope = lifecycleScope
        ).also {
            it.setup(
                onImageClick = { hideAttachmentMenuAnd { imagePickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } },
                onCameraClick = { hideAttachmentMenuAnd { cameraManager.launchCamera() } },
                onVoiceCallClick = { hideAttachmentMenuAnd {
                    val roleId = viewModel.uiState.value.currentRole?.id
                    val intent = android.content.Intent(this, com.example.chat.ui.voicecall.VoiceCallActivity::class.java)
                    intent.putExtra(com.example.chat.ui.voicecall.VoiceCallActivity.EXTRA_ROLE_ID, roleId)
                    startActivity(intent)
                    // 添加过渡动画
                    overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
                } },
                onFileClick = { hideAttachmentMenuAnd { filePickerLauncher.launch(arrayOf("*/*")) } },
                onAttachLongClick = { viewModel.onEvent(ChatUiEvent.ToggleToolsPanel) },
                onRefreshToolsClick = { viewModel.onEvent(ChatUiEvent.RefreshTools) },
                onEmojiStickerSelected = { sticker -> onEmojiStickerSelectedInternal(sticker) }
            )
        }

        // Set up LocalToolCenter authorization callback
        setupLocalToolCenter()

        // Initialize image preview adapter
        imagePreviewAdapter = ImagePreviewAdapter { uri ->
            pendingImageUris.remove(uri)
            updateImagePreview()
        }
        binding.recyclerImagePreview.apply {
            layoutManager = LinearLayoutManager(this@ChatActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = imagePreviewAdapter
        }

        // 文件预览适配器
        filePreviewAdapter = FilePreviewAdapter { uri ->
            filePreviewManager.removeAt(uri)
            updateFilePreview()
        }
        binding.recyclerFilePreview.apply {
            layoutManager = LinearLayoutManager(this@ChatActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = filePreviewAdapter
        }

        // 安装键盘/IME 联动控制器，监听 IME 高度变化驱动 UI 联动
        keyboardInsetsController = KeyboardInsetsController(
            rootView = binding.rootContainer,
            inputArea = binding.inputAreaContainer,
            messagesContainer = binding.messagesContainer,
            onImeVisibilityChanged = { isKeyboardVisible = it }
        ).also {
            // 键盘弹起瞬间强制滚动到末尾，让用户看到最新消息上下文
            it.onKeyboardShown = {
                if (adapter.itemCount > 0) {
                    binding.recyclerMessages.scrollToPosition(adapter.itemCount - 1)
                }
            }
            it.attach()
        }

        // 初始化错误横幅委托：把 view 的状态渲染与点击透传交给 Controller
        errorBannerController = ErrorBannerController(
            bannerView = binding.errorBanner,
            onAction = { handleErrorAction(it) }
        )

        // 初始化顶栏委托：状态栏 inset、角色名/typing status 渲染、返回/设置按钮点击
        topBarController = TopBarController(
            activity = this,
            topBar = binding.topBar,
            btnBack = binding.btnBack,
            textRoleName = binding.textRoleName,
            textTypingStatus = binding.textTypingStatus,
            btnRoleSettings = binding.btnRoleSettings,
            onBackClicked = {
                startActivity(Intent(this, com.example.chat.ui.role.RoleConfigActivity::class.java))
                finish()
            },
            onRoleSettingsClicked = { openRoleSettings() }
        ).also { it.applyStatusBarInset() }

        // 初始化上下文窗口信息条委托：infoBar 可见性、文案、环形百分比
        contextWindowIndicatorController = ContextWindowIndicatorController(
            infoBar = binding.contextWindowInfoBar,
            textInfo = binding.textContextWindowInfo,
            ringView = binding.contextWindowRing
        )

        setupUI()
        observeState()

        // 处理返回键，返回到信息界面而不是退出应用
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                startActivity(Intent(this@ChatActivity, com.example.chat.ui.role.RoleConfigActivity::class.java))
                finish()
                overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
                overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
            }
        })
    }

    /**
     * Set up LocalToolCenter authorization callback
     */
    private fun setupLocalToolCenter() {
        val androidToolCenter = com.example.chat.infra.cli.core.LocalToolCenter.getInstance(
            this, llmProviderFactory, preferencesStorage,
        )
        androidToolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            runOnUiThread {
                // localToolEnabled 总开关已在 LocalToolCenter 内部检查；
                // 这里只负责把弹窗弹起来，rememberToday 由 LocalToolCenter 统一落库。
                com.example.chat.infra.cli.security.DangerousOperationConfirmDialog.show(
                    context = this@ChatActivity,
                    operation = operation,
                    targetPackage = targetPackage,
                    onResult = onResult
                )
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // 点击空白区域收起展开的菜单和表情包选择器，以及关闭语音消息文本覆盖层
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val expandMenu = binding.expandMenuContainer
            val emojiPicker = binding.emojiPickerContainer

            // 如果展开菜单或表情包选择器可见，检查点击位置
            if (expandMenu.isVisible || emojiPicker.isVisible) {
                // 获取菜单容器的位置
                val menuLocation = intArrayOf(0, 0)
                if (expandMenu.isVisible) {
                    expandMenu.getLocationOnScreen(menuLocation)
                } else if (emojiPicker.isVisible) {
                    emojiPicker.getLocationOnScreen(menuLocation)
                }

                val menuTop = menuLocation[1]
                val touchY = ev.rawY

                android.util.Log.d("ChatActivity", "dispatchTouchEvent: touchY=$touchY, menuTop=$menuTop")

                // 如果点击在菜单容器之上（空白区域），收起菜单
                if (touchY < menuTop) {
                    attachmentPanelController.hideExpand()
                    attachmentPanelController.hideEmojiPicker()
                }
            }

            // 键盘弹起时，点击输入框外的区域关闭键盘
            if (isKeyboardVisible) {
                val inputLoc = IntArray(2)
                binding.inputAreaContainer.getLocationOnScreen(inputLoc)
                val inputTop = inputLoc[1]
                if (ev.rawY < inputTop) {
                    // 点击位置在 inputAreaContainer 之上（即消息区或顶栏），关闭键盘
                    android.util.Log.d("ChatActivity", "dispatchTouchEvent: hide keyboard, touchY=$ev.rawY, inputTop=$inputTop")
                    keyboardInsetsController.hideKeyboard()
                }
            }

            // 点击任意位置关闭语音消息的文本覆盖层
            VoiceMessageViewHolder.hideCurrentTextOverlay()
        }
        return super.dispatchTouchEvent(ev)
    }

    // 音量下键拦截：Agent 执行时按音量下键触发停止
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (com.example.chat.core.agent.infra.AgentStopSignal.requestStop()) {
                android.util.Log.i("ChatActivity", "音量下键触发 Agent 停止")
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        // 灵动岛切换到内嵌模式：隐藏悬浮窗，状态通过 listener 同步到 typing 视频右侧
        // 用 onStart/onStop 而非 onResume/onPause：透明授权弹窗（PermissionDialogActivity）
        // 覆盖时只触发 onPause 不触发 onStop，避免悬浮窗在弹窗时被错误唤起
        floatingLiveIslandManager.addListener(islandStateListener)
        floatingLiveIslandManager.setEmbeddedMode(true)
    }

    override fun onStop() {
        super.onStop()
        // 灵动岛切换回悬浮窗模式：真正进入后台时才恢复顶部悬浮窗显示
        floatingLiveIslandManager.removeListener(islandStateListener)
        floatingLiveIslandManager.setEmbeddedMode(false)
    }

    override fun onResume() {
        super.onResume()
        // Refresh role in case it was edited in RoleConfigActivity
        viewModel.onEvent(ChatUiEvent.RefreshRole)
        // Refresh model context window in case the model was changed in SettingsActivity
        viewModel.onEvent(ChatUiEvent.RefreshModelInfo)
        // Update foreground state
        viewModel.setInForeground(true)

        // 共享单例 renderer：前台时把文件选择回调重新指向本界面的 picker
        // 防止从角色 Tab 的 MCP App 返回后回调仍指向 launcher
        viewModel.mcpAppsRenderer.fileChooserCallback = webViewFileChooserCallback

        // 隐藏前台通知 + 清除该角色的任务通知（无论是通过通知点击还是手动进入）
        val roleId = viewModel.uiState.value.currentRole?.id
            ?: intent.getStringExtra(EXTRA_ROLE_ID)
        permissionAndNotificationDelegate.resumeAsForeground(roleId)
    }

    override fun onPause() {
        super.onPause()
        // 保存草稿
        val inputText = binding.editTextInput.text?.toString() ?: ""
        viewModel.onEvent(ChatUiEvent.UpdateInputText(inputText))
        viewModel.onEvent(ChatUiEvent.SaveDraft)
        // Update foreground state and show foreground notification with role info
        viewModel.setInForeground(false)
        val role = viewModel.uiState.value.currentRole
        permissionAndNotificationDelegate.pauseAsBackground(
            roleName = role?.name,
            roleAvatar = role?.avatar
        )

        // 只有在 Activity 正在销毁时才释放 WebView（如跳转到其他应用或退出）
        // 跳转到内部 Activity（如日志界面）时不释放，以便返回时能恢复
        if (isFinishing) {
            viewModel.mcpAppsRenderer.releaseInactiveWebViews(emptySet())
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 取消键盘动画，避免持有 Activity 引用导致泄漏
        messagesPaddingAnimator?.cancel()
        messagesPaddingAnimator = null
        binding.inputAreaContainer.animate().cancel()
        // 解绑 WindowInsets 监听器，避免控制器持有 Activity 引用导致泄漏
        keyboardInsetsController.detach()
        // 确保清理灵动岛监听器
        floatingLiveIslandManager.removeListener(islandStateListener)
        floatingLiveIslandManager.setEmbeddedMode(false)
        // 悬浮窗（灵动岛）是全局单例，不应在 Activity 销毁时关闭
        // 它需要在后台继续显示工具执行状态
        // 还原所有悬浮窗
        MCPAppFloatingManager.getInstance().onActivityDestroy()
        // 清理所有 WebView 资源
        viewModel.mcpAppsRenderer.cleanup()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 屏幕方向变化时无需特殊处理，WebView 会自动适应
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 在内存紧张时释放 WebView 资源
        if (level >= TRIM_MEMORY_MODERATE) {
            viewModel.mcpAppsRenderer.cleanup()
        }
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
            // 增大缓存，减少 MCP App WebView 被回收的频率
            setItemViewCacheSize(10)
            recycledViewPool.setMaxRecycledViews(8, 10)  // VIEW_TYPE_MCP_APP = 8
        }

        // 注意：点击消息区关闭键盘已统一在 dispatchTouchEvent 中处理（避免 RecyclerView 内部事件拦截）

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
                    attachmentPanelController.hideExpand()
                    attachmentPanelController.hideEmojiPicker()
                }
            }
        }

        // Send button
        binding.btnSend.setOnClickListener { sendMessage() }

        // Setup Compose voice recording overlay
        setupVoiceRecordingCompose()

        // 设置根布局触摸监听器已移除，使用 dispatchTouchEvent 统一处理

        // Voice button - click to toggle voice input mode
        binding.btnVoice.setOnClickListener {
            viewModel.onEvent(ChatUiEvent.ToggleVoiceInputMode)
        }

        // Voice input container touch listener - press and hold to record
        binding.voiceInputContainer.setOnTouchListener { _, event ->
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
                    binding.voiceInputContainer.performClick()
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

        // Back / Role settings buttons 由 TopBarController 接管

        // Menu button - removed, back key handles navigation

        // + 按钮、5 个 btnSelectXxx、长按 + 按钮、btnRefreshTools 已统一委托给 AttachmentPanelController
        // 详见 messageActionHandler 之后的 attachmentPanelController 初始化

        // Remove quote button
        binding.btnRemoveQuote.setOnClickListener {
            viewModel.onEvent(ChatUiEvent.RemoveQuote)
        }

        // 初始化消息列表控制器：接管滚动行为、typing 过渡、列表提交、头像更新
        messageListController = MessageListController(
            recyclerView = binding.recyclerMessages,
            adapter = adapter,
            badgeContainer = binding.badgeNewMessage,
            badgeText = binding.textNewMessageCount,
            lifecycleScope = lifecycleScope
        ).also { controller ->
            // typing 刚开始时通知 Activity 同步灵动岛状态
            controller.onTypingStarted = {
                if (floatingLiveIslandManager.isEmbeddedMode()) {
                    val count = adapter.itemCount
                    if (count > 0) {
                        val lastPos = count - 1
                        val holder = binding.recyclerMessages.findViewHolderForAdapterPosition(lastPos)
                        if (holder is TypingMessageViewHolder) {
                            holder.updateIsland(floatingLiveIslandManager.getCurrentTasks())
                        }
                    }
                }
            }
            controller.setupScrollBehavior()
        }

        // Load user avatar for chat messages
        messageListController.onResumeRefresh(preferencesStorage.userAvatarPath)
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

    /**
     * Update voice input mode UI
     */
    private fun updateVoiceInputModeUI(isVoiceMode: Boolean, isRecording: Boolean) {
        if (isVoiceMode) {
            // 语音模式：隐藏输入框，显示语音提示，按钮变为键盘
            binding.editTextInput.visibility = View.GONE
            binding.voiceInputContainer.visibility = View.VISIBLE
            binding.btnVoice.setImageResource(R.drawable.ic_keyboard)
            // 更新提示文字
            binding.textVoiceHint.text = if (isRecording) "松开发送" else "按住录音"
        } else {
            // 文本模式：显示输入框，隐藏语音提示，按钮变为麦克风
            binding.editTextInput.visibility = View.VISIBLE
            binding.voiceInputContainer.visibility = View.GONE
            binding.btnVoice.setImageResource(R.drawable.ic_mic)
        }
    }

    private fun updateImagePreview() {
        // 创建新列表确保 DiffUtil 正确更新
        val newList = pendingImageUris.toList()
        imagePreviewAdapter.submitList(newList)
        binding.imagePreviewContainer.isVisible = newList.isNotEmpty()
        updateSendButtonState()
    }

    private fun handleSelectedFile(uri: Uri) {
        lifecycleScope.launch {
            when (val result = filePreviewManager.addFile(uri)) {
                is FilePreviewManager.AddResult.Rejected -> {
                    val msg = when {
                        result.unsupported -> "不支持解析该文件类型"
                        result.reason is FilePreviewManager.ValidationResult.TooMany -> "最多只能选择3个文件"
                        result.reason is FilePreviewManager.ValidationResult.FileTooLarge -> "文件过大，最大支持5MB"
                        result.reason is FilePreviewManager.ValidationResult.TotalTooLarge -> "文件总大小超过15MB限制"
                        else -> "无法添加该文件"
                    }
                    ToastTop.show(binding.root, msg)
                }
                FilePreviewManager.AddResult.CopyFailed -> {
                    ToastTop.show(binding.root, "文件读取失败")
                }
                is FilePreviewManager.AddResult.Added -> {
                    updateFilePreview()
                    // 异步解析，完成后刷新该卡片
                    filePreviewManager.parse(result.file)
                    updateFilePreview()
                }
            }
        }
    }

    private fun updateFilePreview() {
        val list = filePreviewManager.files
        filePreviewAdapter.submitList(list)
        binding.filePreviewContainer.isVisible = list.isNotEmpty()
        updateSendButtonState()
    }

    // 附件选择面板状态机委托：负责展开菜单（图片/相机/表情/语音通话/文件）和表情包选择器
    private lateinit var attachmentPanelController: com.example.chat.ui.chat.attachment.AttachmentPanelController

    // 通知与前后台切换委托：onResume 隐藏通知 + 清除任务通知；onPause 显示后台通知
    private val permissionAndNotificationDelegate by lazy {
        PermissionAndNotificationDelegate(applicationContext)
    }

    /**
     * 表情包点击发送逻辑（viewModel 注入 + 发送失败 Toast）。
     * 由 AttachmentPanelController.onEmojiStickerSelected 回调驱动。
     */
    private fun onEmojiStickerSelectedInternal(sticker: EmojiSticker) {
        lifecycleScope.launch {
            val cacheUri = EmojiStickerLoader.copyToCache(this@ChatActivity, sticker)
            if (cacheUri != null) {
                // 发送表情包：text 是 sticker.name（发送给大模型），hideTextInBubble=true（气泡中不显示文字）
                viewModel.onEvent(ChatUiEvent.SendMessage(sticker.name, listOf(cacheUri.toString()), hideTextInBubble = true))
                attachmentPanelController.hideEmojiPicker()
            } else {
                ToastTop.show(binding.root, "表情包发送失败")
            }
        }
    }

    /**
     * 先收起展开菜单，再执行具体动作。
     * 用于 btnSelectXxx 的 4 个非表情包入口（图片/相机/语音通话/文件）。
     */
    private fun hideAttachmentMenuAnd(action: () -> Unit) {
        attachmentPanelController.hideExpand()
        action()
    }

    private fun updateSendButtonState() {
        val state = viewModel.uiState.value
        val isGenerating = state.isLoading || state.isTyping

        if (isGenerating) {
            // Agent 执行中：显示停止按钮
            binding.btnSend.visibility = View.VISIBLE
            binding.btnSend.isEnabled = true
            binding.btnSend.setImageResource(R.drawable.ic_stop)
            binding.btnSend.setOnClickListener {
                viewModel.onEvent(ChatUiEvent.StopGeneration)
            }
            binding.voiceSpeakerContainer.visibility = View.GONE
            return
        }

        // 正常状态：显示发送按钮
        binding.btnSend.setImageResource(R.drawable.ic_send)
        binding.btnSend.setOnClickListener { sendMessage() }
        val hasText = !binding.editTextInput.text.isNullOrBlank()
        val hasImages = pendingImageUris.isNotEmpty()
        val hasFiles = !filePreviewManager.isEmpty()
        val shouldShow = hasText || hasImages || hasFiles
        binding.btnSend.isEnabled = shouldShow
        binding.btnSend.visibility = if (shouldShow) View.VISIBLE else View.GONE
        // 发送按钮显示时隐藏语音和扬声器按钮容器
        binding.voiceSpeakerContainer.visibility = if (shouldShow) View.GONE else View.VISIBLE
    }

    private fun sendMessage() {
        val text = binding.editTextInput.text?.toString() ?: ""
        val imageUris = pendingImageUris.map { it.toString() }
        val hasFiles = !filePreviewManager.isEmpty()

        if (text.isBlank() && imageUris.isEmpty() && !hasFiles) return
        if (hasFiles && filePreviewManager.hasFailed()) {
            ToastTop.show(binding.root, "文件解析失败，请移除或重新选择")
            return
        }
        if (hasFiles && filePreviewManager.isParsing()) {
            ToastTop.show(binding.root, "文件仍在解析中，请稍候")
            return
        }
        // 仅把解析成功的文件注入到提示词，解析中 / 解析失败的文件一律排除
        val attachedFiles = if (hasFiles) {
            filePreviewManager.files
                .filter { it.parseState == com.example.chat.ui.chat.model.ParseState.SUCCESS }
                .map { AttachedFile(it.uri.path!!, it.fileName, it.fileType, it.fileSize) }
        } else emptyList()
        val stillHasFileIntent = hasFiles && attachedFiles.isNotEmpty()

        if (stillHasFileIntent) {
            viewModel.onEvent(
                ChatUiEvent.SendMessageWithFiles(
                    text = text,
                    files = attachedFiles,
                    imageUris = imageUris
                )
            )
        } else {
            viewModel.onEvent(ChatUiEvent.SendMessage(text, imageUris))
        }

        binding.editTextInput.text?.clear()
        // 发送后收起键盘
        keyboardInsetsController.hideKeyboard()
        pendingImageUris.clear()
        updateImagePreview()
        filePreviewManager.clear()
        updateFilePreview()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    updateUI(state)
                    // 驱动错误横幅：uiError 为 null 时隐藏，否则显示
                    if (state.uiError != null) {
                        errorBannerController.show(state.uiError)
                    } else {
                        errorBannerController.dismiss()
                    }
                }
            }
        }

        // 灵动岛悬浮窗使用 CREATED 生命周期收集，确保 Activity 在后台时也能更新
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                viewModel.uiState.collect { state ->
                    updateToolCallPill(state)
                }
            }
        }
    }

    private fun updateUI(state: ChatUiState) {

        // 处理加载遮罩层 - 首次加载完成后淡出，同时消息列表淡入
        if (!state.isInitialLoading && binding.loadingOverlay.isVisible) {
            // 消息列表初始透明度为0，加载完成后淡入
            binding.recyclerMessages.alpha = 0f
            binding.recyclerMessages.animate()
                .alpha(1f)
                .setDuration(300)
                .start()

            // 加载遮罩层淡出
            binding.loadingOverlay.animate()
                .alpha(0f)
                .setDuration(300)
                .withEndAction {
                    binding.loadingOverlay.visibility = View.GONE
                }
                .start()
        }

        // Messages - typing indicator as video in message list
        // 使用缓存的 TYPING_INDICATOR 对象，避免每次 updateUI 重复分配
        val displayMessages = if (state.isTyping) {
            state.messages + TYPING_INDICATOR
        } else {
            state.messages
        }

        // 提交消息 + typing 过渡（itemAnimator 切换、淡出）由 MessageListController 接管
        messageListController.submitMessages(displayMessages, state.isTyping)

        // 流式更新时通知 MessageListController（内部转发给 AutoScrollController 节流滚动）
        if (state.isTyping) {
            messageListController.onStreamingUpdate()
        }

        // 顶栏状态渲染：typing 状态/角色名 由 TopBarController 接管
        topBarController.update(state)

        // 更新发送/停止按钮状态
        updateSendButtonState()

        // Input - 只在输入框没有焦点时才从状态更新，避免覆盖用户正在输入的内容
        if (!binding.editTextInput.hasFocus()) {
            val currentInput = binding.editTextInput.text?.toString() ?: ""
            if (state.inputText != currentInput) {
                binding.editTextInput.setText(state.inputText)
            }
        }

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

        // Voice input mode state
        updateVoiceInputModeUI(state.isVoiceInputMode, state.isRecording)

        // Speaker icon - 防抖：只在状态变化时更新图标
        val speakerResId = if (!state.ttsEnabled || state.isSpeaking) R.drawable.ic_speaker_off else R.drawable.ic_speaker
        if (binding.btnSpeaker.tag != speakerResId) {
            binding.btnSpeaker.setImageResource(speakerResId)
            binding.btnSpeaker.tag = speakerResId
        }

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

        // Role avatar / context window info（角色名由 TopBarController 渲染）
        state.currentRole?.let { role ->
            // 上下文窗口信息条（输入区域上方）由 ContextWindowIndicatorController 渲染
            contextWindowIndicatorController.update(
                contextWindow = state.contextWindow,
                modelId = state.modelId,
                tokensUsed = state.orchestratorTokensUsed
            )
            // Set bot avatar for chat messages（用户头像保持不变；只刷新 bot 头像）
            messageListController.onAvatarPathChanged(userAvatar = null, botAvatar = role.avatar)
        }

        // Speaking indicator - 防抖
        if (binding.speakingIndicator.isVisible != state.isSpeaking) {
            binding.speakingIndicator.isVisible = state.isSpeaking
        }

        // Tools panel
        if (state.isToolsExpanded) {
            binding.toolsContainer.fadeIn(200)
        } else {
            binding.toolsContainer.fadeOut(150)
        }
        updateToolsChips(state)

        // Tool calls - 灵动岛悬浮窗由独立的 CREATED 生命周期收集驱动，不在此处更新

        // Error
        state.error?.let { error ->
            showPixelError(error)
            viewModel.onEvent(ChatUiEvent.DismissError)
        }
    }

    /**
     * 打开会话设置页：会话尚未就绪时给出提示。
     * 入口由 TopBarController.onRoleSettingsClicked 注入。
     */
    private fun openRoleSettings() {
        val currentSessionId = viewModel.uiState.value.sessionId
        val role = viewModel.uiState.value.currentRole
        if (currentSessionId.isBlank() || role == null) {
            ToastTop.show(binding.root, "当前会话尚未就绪")
            return
        }
        val intent = Intent(this, ChatSessionSettingsActivity::class.java).apply {
            putExtra(ChatSessionSettingsActivity.EXTRA_SESSION_ID, currentSessionId)
            putExtra(ChatSessionSettingsActivity.EXTRA_ROLE_ID, role.id)
            putExtra(ChatSessionSettingsActivity.EXTRA_ROLE_NAME, role.name)
        }
        sessionSettingsLauncher.launch(intent)
    }

    private fun showPixelError(message: String) {
        ToastTop.show(binding.root, message)
    }

    /**
     * 处理 ErrorBannerView 上的动作按钮点击。
     * 动作来自 UiError.actions，由 ErrorPresenter 根据错误类型注入。
     *
     * OPEN_SETTINGS 动作按 [action.route] 分发到不同入口：
     * - [SettingsRoute.APP_DETAILS]：系统应用详情页（用于授权运行时权限）
     * - [SettingsRoute.DOUBAO_TTS]：豆包 TTS 配置弹窗（直接在当前 Activity 上弹出）
     * - [SettingsRoute.DOUBAO_ASR]：豆包 ASR 配置（暂未提供专属 UI，fallback）
     *
     * 用户点击任何动作都视为已"看见"该错误，统一在分发后清除 uiError，
     * 避免横幅在动作执行后仍残留在 UI 上。
     */
    private fun handleErrorAction(action: UiErrorAction) {
        when (action.kind) {
            UiErrorActionKind.DISMISS -> {
                viewModel.onEvent(ChatUiEvent.DismissError)
                return
            }
            UiErrorActionKind.RETRY -> viewModel.onEvent(ChatUiEvent.Retry)
            UiErrorActionKind.OPEN_SETTINGS -> openSettingsByRoute(action.route)
            UiErrorActionKind.COPY_DETAILS -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = viewModel.uiState.value.uiError?.technicalDetail
                    ?: viewModel.uiState.value.uiError?.userMessage
                clipboard.setPrimaryClip(ClipData.newPlainText("ErrorDetail", text))
            }
            UiErrorActionKind.FEEDBACK -> {
                // 后续接入反馈系统
            }
            else -> {}
        }
        // 非 DISMISS 动作：用户已通过点击确认错误，先清空 uiError 让横幅退场
        viewModel.onEvent(ChatUiEvent.DismissError)
    }

    /**
     * 根据 [route] 分发到不同的设置入口。
     *
     * 默认（[SettingsRoute.APP_DETAILS] / null）跳转到 **in-app SettingsActivity**，
     * 而不是系统应用详情页——后者会让用户离开应用，体验割裂。
     *
     * - [SettingsRoute.DOUBAO_TTS]：直接在当前 Activity 弹出 TTS 配置弹窗（最优 UX）
     * - [SettingsRoute.DOUBAO_ASR]：跳 in-app 设置页（暂无专属 UI；将来添加 ASR 配置后改为 ASR 弹窗）
     * - 其它 / 未知：保守 fallback 到 in-app 设置页
     */
    private fun openSettingsByRoute(route: String?) {
        when (route) {
            SettingsRoute.DOUBAO_TTS -> {
                com.example.chat.ui.settings.helpers.TtsConfigLauncher.show(
                    activity = this,
                    secureStorage = secureStorage,
                    preferencesStorage = preferencesStorage
                )
            }
            SettingsRoute.DOUBAO_ASR,
            SettingsRoute.APP_DETAILS,
            null -> startInAppSettings()
            else -> startInAppSettings()
        }
    }

    /**
     * 跳转到 in-app 设置页。
     * 通过 Intent extra 携带目标 section，让 SettingsActivity 自动滚动/聚焦到对应区域。
     */
    private fun startInAppSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    /**
     * 保留为 fallback：当 OPEN_SETTINGS 的 route 明确要求跳到系统应用详情页时使用。
     * 当前没有任何 error route 使用它，保留以备未来扩展。
     */
    @Suppress("unused")
    private fun startAppDetailsSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }

    /**
     * 显示指定消息的日志（双击Bot头像触发）
     *
     * 委托给 MessageActionHandler.showLog 处理
     */


    private var lastToolsHash = 0

    private fun updateToolsChips(state: ChatUiState) {
        // 变化检测：tools 列表未变时跳过重建，减少流式输出期间的不必要分配
        val currentHash = state.availableTools.map { it.tool.name to it.enabled }.hashCode()
        if (currentHash == lastToolsHash) return
        lastToolsHash = currentHash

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
                    ToastTop.show(binding.root, tool.description)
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
     * 多轮工具调用支持：
     * 1. 优先显示正在执行的工具（isLoading=true）
     * 2. 如果没有正在执行的，显示最后一个完成的工具
     * 3. 成功/错误状态不自动消失，等待新工具信息或最终回复完成
     * 4. 最终回复完成时（isLoading=false, isTyping=false, 无工具调用）才隐藏
     */
    /**
     * 更新底部工具调用面板。
     *
     * 灵动岛显示已统一由多任务堆叠系统（ChatViewModel → FloatingLiveIslandManager.setStateMulti）驱动，
     * 此方法仅负责隐藏底部旧面板，不再直接操作灵动岛。
     */
    private fun updateToolCallPill(state: ChatUiState) {
        // Always hide the bottom panel - we only show in the Live Island now
        binding.toolCallsContainer.fadeOut(150)
    }

    private fun formatJsonConcise(json: String): String {
        return try {
            val parsed = CONCISE_GSON.fromJson(json, Map::class.java)
            parsed.entries.joinToString(", ") { "${it.key}: ${it.value}" }
        } catch (e: Exception) {
            json
        }
    }

    // 注：消息的二级弹窗与动作处理（长按菜单 / 复制 / 引用 / 图片预览 /
    //     文件预览 / 分享文件 / 下载图片 / 跳转日志）已统一委托给
    //     MessageActionHandler，本类不再保留这些方法实现。

    /**
     * 显示角色实时语音音色配置对话框
     */
    private fun showRoleRealtimeVoiceDialog() {
        val role = viewModel.uiState.value.currentRole
        if (role == null) {
            ToastTop.show(binding.root, "请先选择一个角色")
            return
        }

        // O版本实时语音音色列表（注意：不是TTS的Moon版本）
        val voices = arrayOf(
            com.example.chat.infra.storage.SecureStorage.VOICE_VV to "活泼灵动女声",
            com.example.chat.infra.storage.SecureStorage.VOICE_XIAOHE to "甜美活泼台湾口音女声",
        )

        val currentVoice = secureStorage.getRoleRealtimeVoice(role.id)
        val currentIndex = voices.indexOfFirst { it.first == currentVoice }.coerceAtLeast(0)

        com.example.chat.ui.components.ModernDialogHelper.showListDialog(
            context = this,
            title = "「${role.name}」的语音音色",
            items = voices.map { it.second }.toTypedArray(),
            selectedIndex = currentIndex
        ) { which ->
            val selectedVoice = voices[which].first
            secureStorage.storeRoleRealtimeVoice(role.id, selectedVoice)
            ToastTop.show(binding.root, "已设置「${role.name}」的语音音色为 ${voices[which].second}")
        }
    }
}
