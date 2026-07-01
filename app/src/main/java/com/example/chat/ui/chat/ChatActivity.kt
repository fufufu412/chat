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
import com.example.chat.core.agent.infra.AgentStopSignal
import com.example.chat.core.error.UiErrorAction
import com.example.chat.core.error.UiErrorActionKind
import com.example.chat.core.error.SettingsRoute
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.ActivityChatBinding
import com.example.chat.ui.chat.system.PermissionAndNotificationDelegate
import com.example.chat.ui.chat.voice.VoiceRecordingController
import com.example.chat.ui.chat.tools.ToolPanelController
import com.example.chat.ui.common.ToastTop
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.components.SplitViewEngine
import com.example.chat.ui.chat.widget.TerminalFloatingManager
import com.example.chat.ui.components.CameraManager
import com.example.chat.ui.chat.adapter.ChatMessageAdapter
import com.example.chat.ui.chat.adapter.MessageInteractionListener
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
import com.example.chat.ui.chat.skill.SkillManagerActivity
import com.example.chat.ui.chat.emoji.EmojiStickerLoader
import com.example.chat.ui.chat.widget.FloatingLiveIslandManager
import com.example.chat.ui.chat.widget.TaskStateManager
import com.example.chat.ui.settings.SettingsActivity
import javax.inject.Inject

@AndroidEntryPoint
class ChatActivity : AppCompatActivity(), MessageInteractionListener {

    companion object {
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_SCROLL_TO_LATEST = "scroll_to_latest"
        const val EXTRA_FORWARD_FILE_PATH = "forward_file_path"
        const val EXTRA_FORWARD_FILE_NAME = "forward_file_name"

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
    }

    private lateinit var binding: ActivityChatBinding
    private val viewModel: ChatViewModel by viewModels()

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var floatingLiveIslandManager: FloatingLiveIslandManager

    /**
     * 终端日志缓存（进程级 Hilt 单例），跨 Activity 重建保留 streamLog，
     * 避免"退出再进入 / 授权弹窗阻塞 + 工具执行间隙"时终端内容跳变。
     * 透传给 [ChatMessageAdapter] → [com.example.chat.ui.chat.adapter.TypingMessageViewHolder]。
     */
    @Inject
    lateinit var typingStreamStore: com.example.chat.ui.chat.widget.TypingStreamStore

    /**
     * onStart 注册 listener 后，setEmbeddedMode(true) 会同步触发一次 notifyListeners，
     * 在 Activity 重建后这第一次回调的 tasks 可能为空。
     *
     * **仅当 Agent 确实还在运行时**才跳过此次空回调，防止普通流式生成期间
     * （无工具任务 → tasks 为空）误把刚恢复的 isTyping 清掉。
     * 若 Agent 已不在运行（isAgentRunning=false），说明 isTyping 是残留状态，
     * 必须立即修正，不能跳过。
     */
    private var skipNextEmptyTaskClear = false

    /** 灵动岛状态监听器：前台时将状态同步到 typing ViewHolder 中的内嵌卡片 */
    private val islandStateListener = object : FloatingLiveIslandManager.OnIslandStateListener {
        override fun onIslandStateChanged(tasks: List<TaskStateManager.TaskState>) {
            // 后台任务完成后 hideAll() 会导致 tasks 为空，
            // 此时如果 isTyping 仍为 true（ViewModel 重建后恢复的状态），
            // 且 AgentStopSignal 已标记 Agent 不再运行，才需要通知 ViewModel
            // 结束 typing 状态，让 Room Flow 重新加载消息。
            // 注意：普通流式生成（无工具调用）期间 tasks 也可能为空，
            // 必须结合 AgentStopSignal 判断，避免误把正在运行的 typing 清掉。
            if (tasks.isEmpty() && viewModel.uiState.value.isTyping && !AgentStopSignal.isAgentRunning) {
                if (skipNextEmptyTaskClear && AgentStopSignal.isAgentRunning) {
                    // Agent 还在运行 + onStart 入场快照 → 跳过，防止误清
                    skipNextEmptyTaskClear = false
                    Log.d("ChatActivity", "islandStateListener: 跳过 onStart 入场首次空回调（Agent 仍在运行）")
                    return
                }
                // Agent 已不在运行但 isTyping 仍为 true → 残留状态，立即修正
                skipNextEmptyTaskClear = false
                viewModel.onAgentBackgroundComplete()
            } else if (tasks.isNotEmpty()) {
                // 一旦出现真实任务，宽限期标记自然失效（之后的空回调是真正的"任务清空"）
                skipNextEmptyTaskClear = false
            }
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

    @Inject
    lateinit var thinkingStreamBus: com.example.chat.core.llm.ThinkingStreamBus

    /** 思考流订阅 Job：onStart 创建、onStop 取消，避免后台仍占用 SharedFlow */
    private var thinkingStreamJob: kotlinx.coroutines.Job? = null

    private lateinit var adapter: ChatMessageAdapter

    // 消息列表控制器：负责滚动行为、typing 过渡、列表提交、头像更新
    private lateinit var messageListController: MessageListController

    // Pending image URIs (not sent yet) - max 5 images
    private val pendingImageUris = mutableListOf<Uri>()
    private lateinit var imagePreviewAdapter: ImagePreviewAdapter

    // 文件上传
    private val filePreviewManager by lazy { FilePreviewManager(applicationContext) }
    private lateinit var filePreviewAdapter: FilePreviewAdapter

    // 语音录制 Overlay 委托：维护 overlay 可见性 + 时长 + 实时转录文字
    private lateinit var voiceRecordingController: VoiceRecordingController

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

    // WebView 文件选择回调实现
    private val webViewFileChooserCallback = object : com.example.chat.core.protocol.mcpapps.callback.OnShowFileChooserCallback {
        override fun onShowFileChooser(
            filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
            acceptTypes: Array<out String>,
            captureMode: String?
        ): Boolean {
            Log.d("ChatActivity", "onShowFileChooser callback invoked: acceptTypes=${acceptTypes.toList()}, captureMode=$captureMode")
            webViewFilePathCallback = filePathCallback

            val mimeTypes = acceptTypes.map { type ->
                when {
                    type.contains("/") -> type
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

            val finalMimeTypes = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes
            Log.d("ChatActivity", "Launching file picker with mimeTypes=${finalMimeTypes.toList()}")

            if (captureMode == "open_multiple") {
                webViewMultiFilePickerLauncher.launch(finalMimeTypes)
            } else {
                webViewFilePickerLauncher.launch(finalMimeTypes)
            }
            return true
        }
    }

    // Camera manager
    private lateinit var cameraManager: CameraManager

    /**
     * 将 URI 内容复制到应用内部存储，返回本地 file:/// URI
     * 解决 Photo Picker URI 临时权限问题（content://media/picker/ 离开回调后无法访问）
     * 也用于相机拍照图片，统一存储到 cacheDir/images/ 目录
     */
    private fun copyUriToLocal(uri: Uri): Uri? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            // 使用时间戳+随机数作为文件名，避免 lastPathSegment 包含特殊字符（冒号、空格等）导致路径解析问题
            val file = java.io.File(cacheDir, "images/${System.currentTimeMillis()}_${(0..9999).random()}.jpg")
            file.parentFile?.mkdirs()
            inputStream.use { input ->
                file.outputStream().use { out -> input.copyTo(out) }
            }
            Uri.fromFile(file)
        } catch (e: Exception) {
            Log.e("ChatActivity", "Failed to copy URI to local: $uri", e)
            null
        }
    }

    @SuppressLint("InternalInsetResource")
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("ChatActivity", "onCreate started")
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 启动骨架框加载动画
        startSkeletonAnimation()

        // 初始化分屏引擎
        SplitViewEngine.getInstance().attachToRoot(this)
        TerminalFloatingManager.getInstance().attachToRoot(this)

        // 设置 MCP Apps WebView 文件选择回调
        // 注意：必须在 Adapter 创建之前设置，因为 Adapter 会访问 mcpAppsRenderer
        // renderer 为全应用共享单例，前台时把回调指向本界面的 picker
        viewModel.mcpAppsRenderer.fileChooserCallback = webViewFileChooserCallback

        // Initialize camera manager
        cameraManager = CameraManager(
            activity = this,
            onImageCaptured = { uri ->
                if (pendingImageUris.size >= 5) {
                    ToastTop.show(binding.root, "最多只能选择5张图片")
                } else {
                    // 相机拍照结果也复制到内部存储，与 Photo Picker 统一处理
                    val localUri = copyUriToLocal(uri)
                    if (localUri != null) {
                        pendingImageUris.add(localUri)
                        updateImagePreview()
                    } else {
                        ToastTop.show(binding.root, "图片读取失败")
                    }
                }
            },
            onError = { error ->
                ToastTop.show(binding.root, error)
            }
        )

        // Initialize adapter (must be after setContentView to access ViewModel)
        adapter = ChatMessageAdapter(
            listener = this,
            audioPlayerController = viewModel.getAudioPlayerController(),
            mcpAppsRenderer = viewModel.mcpAppsRenderer,
            mcpManager = viewModel.mcpManager,
            typingStreamStore = typingStreamStore,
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
            onDeleteMessage = { messageId ->
                viewModel.onEvent(ChatUiEvent.DeleteMessage(messageId))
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
            // 面板展开/收起时滚动消息列表到最新消息
            it.onPanelToggle = { scrollToBottom() }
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

        // 初始化上下文窗口信息条委托
        contextWindowIndicatorController = ContextWindowIndicatorController(
            infoBar = binding.contextWindowInfoBar,
            textInfo = binding.textContextWindowInfo,
            textModelInfo = binding.textModelInfo
        )

        // 初始化工具面板委托：工具 chip 列表渲染 + 底部工具调用面板 + JSON 格式化
        toolPanelController = ToolPanelController(
            toolsContainer = binding.toolsContainer,
            chipGroupTools = binding.chipGroupTools,
            toolCallsContainer = binding.toolCallsContainer,
            toolCallsProgress = binding.toolCallsProgress,
            toolCallsList = binding.toolCallsList,
            inflater = layoutInflater,
            onToggleTool = { toolName -> viewModel.onEvent(ChatUiEvent.ToggleTool(toolName)) }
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
        // 注：setEmbeddedMode(true) 内部会同步触发一次 listener 回调（入场快照）；
        // 如果 ViewModel 刚从 AgentStopSignal 恢复 isTyping=true 但还没拿到 Room Flow 首帧，
        // 此时 tasks=空 会误清空 typing，置位宽限期跳过这一次。
        if (viewModel.uiState.value.isTyping) {
            skipNextEmptyTaskClear = true
        }
        floatingLiveIslandManager.addListener(islandStateListener)
        floatingLiveIslandManager.setEmbeddedMode(true)
        // 订阅思考流事件 → 路由到当前 TypingMessageViewHolder
        thinkingStreamJob = lifecycleScope.launch {
            thinkingStreamBus.events.collect { event -> dispatchThinkingEvent(event) }
        }
        // 延迟一帧后主动同步灵动岛状态到嵌入式卡片，
        // 解决 Activity 重建后 RecyclerView 尚未完成布局导致 findViewHolderForAdapterPosition 返回 null 的问题
        // 同时恢复 TypingMessageViewHolder 的视频/终端状态（后台可能触发重绘或 Surface 销毁）
        binding.recyclerMessages.post {
            if (viewModel.uiState.value.isTyping) {
                val count = adapter.itemCount
                if (count > 0) {
                    val lastPos = count - 1
                    val holder = binding.recyclerMessages.findViewHolderForAdapterPosition(lastPos)
                    if (holder is TypingMessageViewHolder) {
                        holder.restoreState(floatingLiveIslandManager.getCurrentTasks())
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // 灵动岛切换回悬浮窗模式：真正进入后台时才恢复顶部悬浮窗显示
        floatingLiveIslandManager.removeListener(islandStateListener)
        floatingLiveIslandManager.setEmbeddedMode(false)
        thinkingStreamJob?.cancel()
        thinkingStreamJob = null
    }

    /**
     * 把 ThinkingStreamBus 事件路由到当前 TypingMessageViewHolder
     *
     * 同一时刻只有一个 typing 气泡（在列表末尾），按位置查找 ViewHolder。
     * 找不到（列表未布局完成 / 已退场）时直接丢弃事件——下一帧 chunk 会补上。
     */
    private fun dispatchThinkingEvent(event: com.example.chat.core.llm.ThinkingStreamBus.Event) {
        if (!viewModel.uiState.value.isTyping) return
        val count = adapter.itemCount
        if (count == 0) return
        val holder = binding.recyclerMessages.findViewHolderForAdapterPosition(count - 1)
                as? TypingMessageViewHolder ?: return
        when (event) {
            is com.example.chat.core.llm.ThinkingStreamBus.Event.ReasoningChunk ->
                holder.appendReasoning(event.text)
            is com.example.chat.core.llm.ThinkingStreamBus.Event.ContentChunk ->
                holder.appendContent(event.text)
            is com.example.chat.core.llm.ThinkingStreamBus.Event.ToolCallProgress -> {
                // 工具调用流式片段：首帧带 name 时打印一行；参数片段不显示
                // （参数 JSON 未结束前不合法，且 ReAct 拿到完整 args 后会有独立的 Loading task 进入终端）
                if (!event.name.isNullOrBlank()) {
                    holder.appendToolLine("准备 ${event.name}")
                }
            }
            is com.example.chat.core.llm.ThinkingStreamBus.Event.Done -> {
                // 一轮 LLM 调用结束：不清空终端（后续可能还有工具回合）
            }
            is com.example.chat.core.llm.ThinkingStreamBus.Event.Error ->
                holder.appendError(event.message)
            is com.example.chat.core.llm.ThinkingStreamBus.Event.ToolEvent ->
                holder.appendToolLine(event.text, event.isError)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 更新 Activity 持有的 Intent，使 onResume 中能读取到新数据
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Refresh role in case it was edited in RoleConfigActivity
        viewModel.onEvent(ChatUiEvent.RefreshRole)
        // Refresh model context window in case the model was changed in SettingsActivity
        viewModel.onEvent(ChatUiEvent.RefreshModelInfo)
        // Update foreground state
        viewModel.setInForeground(true)

        // 处理转发文件 Intent（从 ForwardBottomSheet 跳转过来）
        handleForwardFileIntent()

        // 共享单例 renderer：前台时把文件选择回调重新指向本界面的 picker
        // 防止从角色 Tab 的 MCP App 返回后回调仍指向 launcher
        viewModel.mcpAppsRenderer.fileChooserCallback = webViewFileChooserCallback

        // 隐藏前台通知 + 清除该角色的任务通知（无论是通过通知点击还是手动进入）
        val roleId = viewModel.uiState.value.currentRole?.id
            ?: intent.getStringExtra(EXTRA_ROLE_ID)
        permissionAndNotificationDelegate.resumeAsForeground(roleId)

        // 从后台切回前台：强制重新绑定 typing indicator，
        // 避免 ListAdapter 因列表内容未变而不刷新，导致 Surface 失效后视频黑屏。
        binding.recyclerMessages.post {
            if (viewModel.uiState.value.isTyping && adapter.itemCount > 0) {
                adapter.notifyItemChanged(adapter.itemCount - 1)
            }
        }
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
        // 解绑 WindowInsets 监听器，避免控制器持有 Activity 引用导致泄漏
        keyboardInsetsController.detach()
        // 确保清理灵动岛监听器
        floatingLiveIslandManager.removeListener(islandStateListener)
        floatingLiveIslandManager.setEmbeddedMode(false)
        // 悬浮窗（灵动岛）是全局单例，不应在 Activity 销毁时关闭
        // 它需要在后台继续显示工具执行状态
        // 还原所有分屏
        SplitViewEngine.getInstance().onActivityDestroy()
        TerminalFloatingManager.getInstance().onActivityDestroy()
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
            // 代码显式设置：覆盖 Material3 运行时默认的蓝色选中效果
            highlightColor = android.graphics.Color.TRANSPARENT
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
        voiceRecordingController = VoiceRecordingController(binding.voiceRecordingComposeView).also { it.setup() }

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
                        voiceRecordingController.showOverlay(true)
                    } else {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    binding.voiceInputContainer.performClick()
                    viewModel.onEvent(ChatUiEvent.StopRecording)
                    voiceRecordingController.showOverlay(false)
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
        // 预览面板显示时，滚动消息列表到底部，确保最新消息可见
        if (newList.isNotEmpty()) {
            scrollToBottom()
        }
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
        // 预览面板显示时，滚动消息列表到底部，确保最新消息可见
        if (list.isNotEmpty()) {
            scrollToBottom()
        }
    }

    /**
     * 滚动消息列表到底部，显示最新消息。
     * 用于预览面板显示、键盘弹起等场景。
     * 使用 post 延迟执行，确保布局变化完成后再滚动。
     */
    private fun scrollToBottom() {
        if (adapter.itemCount > 0) {
            // 延迟一帧执行，确保预览面板显示后的布局重测量完成
            binding.recyclerMessages.post {
                binding.recyclerMessages.scrollToPosition(adapter.itemCount - 1)
            }
        }
    }

    // 附件选择面板状态机委托：负责展开菜单（图片/相机/表情/语音通话/文件）和表情包选择器
    private lateinit var attachmentPanelController: com.example.chat.ui.chat.attachment.AttachmentPanelController

    // 通知与前后台切换委托：onResume 隐藏通知 + 清除任务通知；onPause 显示后台通知
    private val permissionAndNotificationDelegate by lazy {
        PermissionAndNotificationDelegate(applicationContext)
    }

    // 工具面板委托：工具 chip 列表渲染 + 底部工具调用面板 + JSON 格式化
    private lateinit var toolPanelController: ToolPanelController

    /**
     * 表情包点击发送逻辑（viewModel 注入 + 发送失败 Toast）。
     * 由 AttachmentPanelController.onEmojiStickerSelected 回调驱动。
     */
    private fun onEmojiStickerSelectedInternal(sticker: EmojiSticker) {
        lifecycleScope.launch {
            val cacheUri = EmojiStickerLoader.copyToCache(this@ChatActivity, sticker)
            if (cacheUri != null) {
                // 发送表情包：走独立通道，携带完整语义信息（name、description、emotionTags）
                viewModel.onEvent(ChatUiEvent.SendEmoji(
                    stickerName = sticker.name,
                    stickerDescription = sticker.description,
                    emotionTags = sticker.emotionTags,
                    imageUri = cacheUri.toString()
                ))
                attachmentPanelController.hideEmojiPicker(restoreExpandMenu = false)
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

    /**
     * 处理转发文件 Intent。
     * 从转发面板跳转过来时携带 EXTRA_FORWARD_FILE_PATH，
     * 将文件添加到预览区，等待用户确认后发送。
     */
    private fun handleForwardFileIntent() {
        val filePath = intent.getStringExtra(EXTRA_FORWARD_FILE_PATH) ?: return
        val fileName = intent.getStringExtra(EXTRA_FORWARD_FILE_NAME) ?: return

        // 清除 Intent 数据，避免 onResume 重复处理
        intent.removeExtra(EXTRA_FORWARD_FILE_PATH)
        intent.removeExtra(EXTRA_FORWARD_FILE_NAME)

        val file = java.io.File(filePath)
        if (!file.exists()) {
            ToastTop.show(binding.root, "转发文件不存在")
            return
        }

        lifecycleScope.launch {
            // 如果携带了角色 ID 且与当前角色不同，先切换角色再添加文件
            val targetRoleId = intent.getStringExtra(EXTRA_ROLE_ID)
            if (targetRoleId != null) {
                val currentRoleId = viewModel.uiState.value.currentRole?.id
                if (currentRoleId != targetRoleId) {
                    viewModel.onEvent(ChatUiEvent.SelectRole(targetRoleId))
                    // 等待角色切换完成（selectRole 内部是异步的，通过状态流观察）
                    withTimeoutOrNull(3000L) {
                        viewModel.uiState
                            .first { state -> state.currentRole?.id == targetRoleId }
                    }
                    // 角色切换后清空预览区（不同角色的文件不应混合）
                    filePreviewManager.clear()
                    updateFilePreview()
                }
            }

            // 将文件添加到预览区（与手动选择文件的流程一致）
            val uri = Uri.fromFile(file)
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
                    filePreviewManager.parse(result.file)
                    updateFilePreview()
                }
            }
        }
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
        // 路径使用 localFilePath（工作目录真实路径），LLM 通过此路径读取文件
        val attachedFiles = if (hasFiles) {
            filePreviewManager.files
                .filter { it.parseState == com.example.chat.ui.chat.model.ParseState.SUCCESS }
                .map {
                    val realPath = it.localFilePath ?: it.uri.path
                    AttachedFile(realPath ?: "", it.fileName, it.fileType, it.fileSize)
                }
        } else emptyList()
        val stillHasFileIntent = hasFiles && attachedFiles.isNotEmpty()

        // 保存待同步文件信息：发送成功后异步同步到共享存储（供 Termux/Shizuku 访问）
        val filesToSync = if (stillHasFileIntent) {
            filePreviewManager.files
                .filter { it.parseState == com.example.chat.ui.chat.model.ParseState.SUCCESS }
                .mapNotNull { f -> f.localFilePath?.let { it to f.fileName } }
        } else emptyList()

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

        // 异步同步文件到共享存储（失败不影响聊天功能）
        if (filesToSync.isNotEmpty()) {
            lifecycleScope.launch {
                for ((localPath, fileName) in filesToSync) {
                    filePreviewManager.syncToSharedStorage(localPath, fileName)
                }
            }
        }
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
                    toolPanelController.updateToolCallsPanel(state)
                }
            }
        }
    }

    private fun updateUI(state: ChatUiState) {

        // 处理加载遮罩层 - 首次加载完成后原地淡出，消息列表随后原地淡入
        // 注意：RecyclerView 首次提交（DiffUtil + 首屏 ViewHolder 绑定）在主线程同步执行，
        // 若与消息 fade in 在同帧竞争会丢帧。骨架 fade out 期间 alpha=0 用户看不见，
        // 利用这段时间让首屏绑定完成，再 post 到下一帧启动消息淡入，避开与骨架淡出争抢主线程。
        if (!state.isInitialLoading && binding.loadingOverlay.isVisible) {
            // 停止骨架框动画
            stopSkeletonAnimation()
            // 消息列表先保持透明，等骨架淡出完成后再原地淡入
            binding.recyclerMessages.alpha = 0f

            // 加载遮罩层原地淡出（略短于消息淡入，保证骨架先消失）
            binding.loadingOverlay.animate()
                .alpha(0f)
                .setDuration(180)
                .withEndAction {
                    binding.loadingOverlay.visibility = View.GONE
                }
                .start()

            // 把消息淡入推迟到下一帧，避免与骨架淡出 + RecyclerView 首屏布局同帧竞争主线程
            binding.recyclerMessages.post {
                binding.recyclerMessages.animate()
                    .alpha(1f)
                    .setDuration(220)
                    .start()
            }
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
            voiceRecordingController.updateFromState(state.recordingDuration, state.liveTranscription)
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
        toolPanelController.update(state)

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

    // region: MessageInteractionListener 实现
    // 所有回调委托给 messageActionHandler 处理

    override fun onImageClick(imageUri: String) {
        messageActionHandler.showImagePreview(imageUri)
    }

    override fun onImageResourcesClick(imageUris: List<String>, initialIndex: Int) {
        messageActionHandler.showImagePreview(imageUris, initialIndex)
    }

    override fun onBotImageClick(imageUrl: String) {
        messageActionHandler.downloadImage(imageUrl)
    }

    override fun onBotMessageDoubleClick(messageId: String) {
        messageActionHandler.showLog(messageId)
    }

    override fun onMessageLongClick(message: ChatUiMessage, bubbleView: View) {
        messageActionHandler.showContextMenu(message, bubbleView)
    }

    override fun onQuoteClick(quotedMessage: QuotedMessage) {
        messageActionHandler.showQuotedDialog(quotedMessage)
    }

    override fun onMCPAppReload(serverId: String, uiUri: String, messageId: String) {
        viewModel.reloadMCPAppUI(serverId, uiUri, messageId)
    }

    override fun onMCPAppTtlRenew(messageId: String) {
        viewModel.renewMCPAppTtl(messageId)
    }

    override fun onFileClick(filePath: String, fileName: String, fileType: String) {
        messageActionHandler.showFilePreview(filePath, fileName, fileType)
    }

    override fun onFileLongPress(filePath: String, fileName: String, fileType: String) {
        messageActionHandler.shareFile(filePath, fileName, fileType)
    }

    override fun onSkillFileLongPress(skillId: String, filePath: String, fileName: String, fileType: String) {
        // 来自 SkillGeneratorTool 的文件卡片，长按跳转到技能详情页
        val intent = Intent(this, SkillManagerActivity::class.java).apply {
            putExtra(SkillManagerActivity.EXTRA_SKILL_ID, skillId)
        }
        startActivity(intent)
    }

    override fun onFileMessageLongClick(message: ChatUiMessage, bubbleView: View) {
        messageActionHandler.showFileContextMenu(message, bubbleView)
    }

    override fun onVoiceMessageLongClick(message: ChatUiMessage, bubbleView: View) {
        messageActionHandler.showVoiceContextMenu(message, bubbleView)
    }

    // endregion

    // region 骨架框动画

    /**
     * 启动骨架框加载动画
     */
    private fun startSkeletonAnimation() {
        val shimmerAnim = android.view.animation.AnimationUtils.loadAnimation(
            this,
            R.anim.skeleton_shimmer
        )
        // 为骨架框中的每个子 View 启动动画
        for (i in 0 until binding.loadingOverlay.childCount) {
            val child = binding.loadingOverlay.getChildAt(i)
            // 遍历子 View 的所有子元素（嵌套 LinearLayout）
            if (child is android.view.ViewGroup) {
                for (j in 0 until child.childCount) {
                    val subChild = child.getChildAt(j)
                    subChild?.clearAnimation()
                    subChild?.startAnimation(shimmerAnim)
                    // 如果还有嵌套（消息骨架的内部 LinearLayout）
                    if (subChild is android.view.ViewGroup) {
                        for (k in 0 until subChild.childCount) {
                            subChild.getChildAt(k)?.clearAnimation()
                            subChild.getChildAt(k)?.startAnimation(shimmerAnim)
                        }
                    }
                }
            } else {
                child?.clearAnimation()
                child?.startAnimation(shimmerAnim)
            }
        }
    }

    /**
     * 停止骨架框加载动画
     */
    private fun stopSkeletonAnimation() {
        for (i in 0 until binding.loadingOverlay.childCount) {
            val child = binding.loadingOverlay.getChildAt(i)
            if (child is android.view.ViewGroup) {
                for (j in 0 until child.childCount) {
                    val subChild = child.getChildAt(j)
                    subChild?.clearAnimation()
                    if (subChild is android.view.ViewGroup) {
                        for (k in 0 until subChild.childCount) {
                            subChild.getChildAt(k)?.clearAnimation()
                        }
                    }
                }
            } else {
                child?.clearAnimation()
            }
        }
    }

    // endregion
}
