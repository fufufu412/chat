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
import com.bumptech.glide.Glide
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import android.app.AlertDialog
import android.app.Dialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.error.UiErrorAction
import com.example.chat.core.error.UiErrorActionKind
import com.example.chat.core.error.SettingsRoute
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.ActivityChatBinding
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.service.ChatBackgroundService
import com.google.android.material.chip.Chip
import com.example.chat.ui.common.ToastTop
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.net.toUri
import androidx.transition.TransitionManager
import androidx.transition.AutoTransition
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
import com.example.chat.ui.chat.adapter.EmojiStickerAdapter
import com.example.chat.ui.chat.adapter.ImagePreviewAdapter
import com.example.chat.ui.chat.adapter.FilePreviewAdapter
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

    // 滚动状态管理
    private lateinit var scrollStateManager: ScrollStateManager
    private lateinit var autoScrollController: AutoScrollController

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

    // 键盘可见状态：由 setupWindowInsets() 同步，供 RecyclerView 触摸监听使用
    private var isKeyboardVisible = false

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

        // 动态设置顶部栏 paddingTop 为状态栏高度，避免与系统状态栏重叠
        val statusBarResId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (statusBarResId > 0) {
            val statusBarHeight = resources.getDimensionPixelSize(statusBarResId)
            val contentHeight = (48 * resources.displayMetrics.density).toInt()
            binding.topBar.setPadding(
                binding.topBar.paddingLeft,
                statusBarHeight,
                binding.topBar.paddingRight,
                binding.topBar.paddingBottom
            )
            binding.topBar.minimumHeight = statusBarHeight + contentHeight
        }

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
            onImageClick = { imageUri -> showImagePreviewDialog(imageUri) },
            onBotImageClick = { imageUrl -> downloadImageToGallery(imageUrl) },
            onBotMessageDoubleClick = { messageId -> showLogForMessage(messageId) },
            onMessageLongClick = { message, bubbleView ->
                showMessageContextMenu(message, bubbleView)
            },
            onQuoteClick = { quotedMessage -> showQuotedMessageDialog(quotedMessage) },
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
                showFilePreviewDialog(filePath, fileName, fileType)
            },
            onFileLongPress = { filePath, fileName, fileType ->
                shareFile(filePath, fileName, fileType)
            }
        )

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

        setupWindowInsets()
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
                    hideExpandMenu()
                    hideEmojiPicker()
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
                    hideKeyboard()
                }
            }

            // 点击任意位置关闭语音消息的文本覆盖层
            VoiceMessageViewHolder.hideCurrentTextOverlay()
        }
        return super.dispatchTouchEvent(ev)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun setupWindowInsets() {
        // 监听 IME 高度变化（用 WindowInsetsCompat API，adjustResize + edge-to-edge 模式下也能准确获取）
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val imeHeight = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            val isImeVisible = imeHeight > 0
            this.isKeyboardVisible = isImeVisible

            // 输入框上移到键盘上方（顶栏保持原位）
            binding.inputAreaContainer.translationY = if (isImeVisible) -imeHeight.toFloat() else 0f
            // 消息区域底部加 padding，让 RecyclerView 高度收缩，最新消息自然停留在键盘上方
            binding.messagesContainer.setPadding(0, 0, 0, if (isImeVisible) imeHeight else 0)
            // 主动滚动到最新消息
            if (isImeVisible && adapter.itemCount > 0) {
                binding.recyclerMessages.scrollToPosition(adapter.itemCount - 1)
            }

            android.util.Log.d("ChatActivity", "ime=$imeHeight visible=$isImeVisible")
            // 不消费 insets，让其他 View 继续处理
            insets
        }
        // 确保首次进入时 insets 被 dispatch
        androidx.core.view.ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    /**
     * 主动关闭软键盘。
     * 给 RecyclerView 空白处触摸监听复用。
     */
    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(binding.editTextInput.windowToken, 0)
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
        // Update foreground state and hide foreground notification
        viewModel.setInForeground(true)
        ChatBackgroundService.hideNotification(this)

        // 共享单例 renderer：前台时把文件选择回调重新指向本界面的 picker
        // 防止从角色 Tab 的 MCP App 返回后回调仍指向 launcher
        viewModel.mcpAppsRenderer.fileChooserCallback = webViewFileChooserCallback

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
        // Update foreground state and show foreground notification with role info
        viewModel.setInForeground(false)
        val role = viewModel.uiState.value.currentRole
        ChatBackgroundService.showNotification(
            context = this,
            roleName = role?.name ?: "AI助手",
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
                    hideExpandMenu()
                    hideEmojiPicker()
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

        // Back button - return to role config activity
        binding.btnBack.setOnClickListener {
            startActivity(android.content.Intent(this, com.example.chat.ui.role.RoleConfigActivity::class.java))
            finish()
        }

        // Role settings button - open per-session settings (realtime voice + clear data)
        binding.btnRoleSettings.setOnClickListener {
            val currentSessionId = viewModel.uiState.value.sessionId
            val role = viewModel.uiState.value.currentRole
            if (currentSessionId.isBlank() || role == null) {
                ToastTop.show(binding.root, "当前会话尚未就绪")
                return@setOnClickListener
            }
            val intent = Intent(this, ChatSessionSettingsActivity::class.java).apply {
                putExtra(ChatSessionSettingsActivity.EXTRA_SESSION_ID, currentSessionId)
                putExtra(ChatSessionSettingsActivity.EXTRA_ROLE_ID, role.id)
                putExtra(ChatSessionSettingsActivity.EXTRA_ROLE_NAME, role.name)
            }
            sessionSettingsLauncher.launch(intent)
        }

        // Menu button - removed, back key handles navigation

        // + button - toggle expand menu
        binding.btnAttachImage.setOnClickListener {
            toggleExpandMenu()
        }

        // Expand menu - select image
        binding.btnSelectImage.setOnClickListener {
            hideExpandMenu()
            imagePickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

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

        // Expand menu - select file
        binding.btnSelectFile.setOnClickListener {
            hideExpandMenu()
            // OpenMultipleDocuments 接受 MIME 数组；用 */* 放开，由解析阶段判定是否支持
            filePickerLauncher.launch(arrayOf("*/*"))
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

        // 初始化滚动控制器（替代旧的 post + postDelayed 模式）
        scrollStateManager = ScrollStateManager(binding.recyclerMessages)
        autoScrollController = AutoScrollController(
            recyclerView = binding.recyclerMessages,
            scrollStateManager = scrollStateManager,
            onNewMessageWhileAway = { count ->
                // 显示新消息提示 Badge
                binding.badgeNewMessage.isVisible = true
                binding.textNewMessageCount.text = "$count 条新消息"
            }
        )

        // 注册 AdapterDataObserver：检测新消息插入，驱动自动滚动
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                autoScrollController.onItemsInserted(positionStart, itemCount)
            }
        })

        // 新消息 Badge 点击 → 滚动到底部
        binding.badgeNewMessage.setOnClickListener {
            autoScrollController.onScrollToBottomRequested()
            binding.badgeNewMessage.isVisible = false
        }

        // 用户滚回底部时自动隐藏 Badge
        scrollStateManager.onUserReturnBottom = {
            binding.badgeNewMessage.isVisible = false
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

    // Expand menu state
    private var isExpandMenuVisible = false

    // 布局过渡动画
    private val layoutTransition = AutoTransition().apply {
        duration = 150
    }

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
        TransitionManager.beginDelayedTransition(binding.rootContainer, layoutTransition)
        binding.expandMenuContainer.isVisible = true
    }

    private fun hideExpandMenu() {
        if (!isExpandMenuVisible) return
        isExpandMenuVisible = false
        TransitionManager.beginDelayedTransition(binding.rootContainer, layoutTransition)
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

        // 使用 TransitionManager 处理布局过渡，自动添加淡入淡出效果
        TransitionManager.beginDelayedTransition(binding.rootContainer, layoutTransition)
        binding.expandMenuContainer.isVisible = false
        binding.emojiPickerContainer.isVisible = true
    }

    private fun hideEmojiPicker() {
        if (!isEmojiPickerVisible) return
        isEmojiPickerVisible = false

        // 使用 TransitionManager 处理布局过渡，自动添加淡入淡出效果
        TransitionManager.beginDelayedTransition(binding.rootContainer, layoutTransition)
        binding.emojiPickerContainer.isVisible = false
        binding.expandMenuContainer.isVisible = true
        binding.btnSelectEmoji.isVisible = true
        binding.btnSelectImage.isVisible = true
        isExpandMenuVisible = true
    }

    private fun onEmojiStickerSelected(sticker: EmojiSticker) {
        // Copy emoji sticker to cache and send directly
        lifecycleScope.launch {
            val cacheUri = EmojiStickerLoader.copyToCache(this@ChatActivity, sticker)
            if (cacheUri != null) {
                // 发送表情包：text 是 sticker.name（发送给大模型），hideTextInBubble=true（气泡中不显示文字）
                viewModel.onEvent(ChatUiEvent.SendMessage(sticker.name, listOf(cacheUri.toString()), hideTextInBubble = true))
                hideEmojiPicker()
            } else {
                ToastTop.show(binding.root, "表情包发送失败")
            }
        }
    }

    /**
     * 提交显示消息到 Adapter
     *
     * 滚动逻辑已由 AutoScrollController + AdapterDataObserver 驱动，
     * 此方法只负责提交列表数据，不再处理滚动决策。
     */
    private fun submitDisplayMessages(
        displayMessages: List<ChatUiMessage>,
        state: ChatUiState
    ) {
        // 首次加载：提交后通知 AutoScrollController 滚到底部
        if (isFirstMessagesLoad && displayMessages.isNotEmpty()) {
            adapter.submitList(displayMessages) {
                autoScrollController.onInitialLoad()
                isFirstMessagesLoad = false
            }
            return
        }

        adapter.submitList(displayMessages)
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
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(binding.editTextInput.windowToken, 0)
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
                    val banner = binding.errorBanner
                    if (state.uiError != null) {
                        banner.show(state.uiError) { action -> handleErrorAction(action) }
                    } else {
                        banner.dismiss()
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

    private var isFirstMessagesLoad = true
    private var wasTyping = false

    /**
     * 只启用移动动画的 ItemAnimator
     *
     * typing 不可见时使用：禁用 add/remove 动画，保留 move 动画，
     * 让 item 位置变化平滑过渡而非瞬间跳位
     */
    private val moveOnlyItemAnimator = object : androidx.recyclerview.widget.DefaultItemAnimator() {
        override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
            dispatchAddFinished(holder)
            return false
        }
        override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
            dispatchRemoveFinished(holder)
            return false
        }
        override fun animateMove(
            holder: RecyclerView.ViewHolder,
            fromX: Int, fromY: Int, toX: Int, toY: Int
        ): Boolean {
            // 不做 move 动画：typing 结束瞬间若内存与数据库顺序不一致，
            // RecyclerView 会触发 move 动画让 item 在屏幕上滑动到新位置。
            // 直接 dispatchMoveFinished 让其立即跳到目标位置，避免任何视觉上的"乱跳"。
            dispatchMoveFinished(holder)
            return false
        }
        override fun getMoveDuration(): Long = 200L
    }

    /**
     * 禁用所有动画的 ItemAnimator
     *
     * typing 可见时使用：配合自定义缩放淡出动画，
     * 避免 RecyclerView 的 move 动画与缩放淡出叠加产生位移感
     */
    private val noItemAnimator = object : androidx.recyclerview.widget.DefaultItemAnimator() {
        override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
            dispatchAddFinished(holder)
            return false
        }
        override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
            dispatchRemoveFinished(holder)
            return false
        }
        override fun getMoveDuration(): Long = 0L
        override fun getChangeDuration(): Long = 0L
        init {
            setSupportsChangeAnimations(false)
        }
    }

    private fun updateUI(state: ChatUiState) {
        // typing 在屏期间冻结 RecyclerView 的 add 动画：
        // Room Flow 会比 handleMessagesReady 抢先把"最终 bot 回复"灌进 messages，
        // 此时若不禁用 add 动画，RecyclerView 会触发 typing 项的 move 动画，
        // 导致 typing 视觉上被向下挤一格后再淡出（"下滑一下"）。
        // 这里只禁用 add/remove，保留 move：历史消息的位置过渡依然平滑。
        if (state.isTyping && binding.recyclerMessages.itemAnimator !== moveOnlyItemAnimator) {
            binding.recyclerMessages.itemAnimator = moveOnlyItemAnimator
        }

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

        // typing 结束时先淡出再提交列表
        val typingJustEnded = wasTyping && !state.isTyping
        val typingJustStarted = !wasTyping && state.isTyping
        wasTyping = state.isTyping

        if (typingJustEnded) {
            val count = adapter.itemCount
            val lastPos = if (count > 0) count - 1 else -1
            val holder = if (lastPos >= 0) binding.recyclerMessages.findViewHolderForAdapterPosition(lastPos) else null

            if (holder is TypingMessageViewHolder) {
                // typing 可见：弹出消失效果 + 禁用 RecyclerView 动画
                val itemAnimator = binding.recyclerMessages.itemAnimator
                binding.recyclerMessages.itemAnimator = noItemAnimator
                adapter.fadeOutTyping(binding.recyclerMessages) {
                    submitDisplayMessages(displayMessages, state)
                    binding.recyclerMessages.itemAnimator = itemAnimator
                }
            } else {
                // typing 不可见：保留 move 动画让位置平滑过渡，避免瞬间跳位卡顿
                val itemAnimator = binding.recyclerMessages.itemAnimator
                binding.recyclerMessages.itemAnimator = moveOnlyItemAnimator
                submitDisplayMessages(displayMessages, state)
                binding.recyclerMessages.postDelayed({
                    binding.recyclerMessages.itemAnimator = itemAnimator
                }, 260L)
            }
        } else {
            submitDisplayMessages(displayMessages, state)
        }

        // typing 刚开始时，同步当前灵动岛状态到内嵌卡片
        // （ViewHolder 可能在 submitList 之后才能被找到，延迟一帧执行）
        if (typingJustStarted && floatingLiveIslandManager.isEmbeddedMode()) {
            binding.recyclerMessages.post {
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

        // 流式更新时通知 AutoScrollController（节流滚动）
        if (state.isTyping) {
            autoScrollController.onStreamingUpdate()
        }

        // Top bar typing status (类似微信) - 防抖：只在值变化时更新
        if (binding.textTypingStatus.isVisible != state.isTyping) {
            binding.textTypingStatus.isVisible = state.isTyping
        }
        if (state.isTyping) {
            val newTypingText = when {
                state.isGeneratingImage -> "正在火急火燎的绘制中..."
                state.typingMessage.isNotBlank() -> state.typingMessage
                else -> "思考中..."
            }
            if (binding.textTypingStatus.text?.toString() != newTypingText) {
                binding.textTypingStatus.text = newTypingText
            }
        }

        // 思考时隐藏昵称，不思考时显示昵称 - 防抖
        val shouldShowRoleName = !state.isTyping
        if (binding.textRoleName.isVisible != shouldShowRoleName) {
            binding.textRoleName.isVisible = shouldShowRoleName
        }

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

        // Role name in title and avatar
        state.currentRole?.let { role ->
            binding.textRoleName.text = role.name
            // 上下文窗口信息条（输入区域上方）
            if (state.contextWindow > 0) {
                binding.contextWindowInfoBar.visibility = android.view.View.VISIBLE
                binding.textContextWindowInfo.text = formatModelInfo(
                    modelId = state.modelId,
                    contextWindow = state.contextWindow,
                    tokensUsed = state.orchestratorTokensUsed
                )
                updateContextWindowProgressBar(state.orchestratorTokensUsed, state.contextWindow)
            } else {
                binding.contextWindowInfoBar.visibility = android.view.View.GONE
            }
            // Set bot avatar for chat messages
            val avatarPath = role.avatar
            if (avatarPath != null) {
                val avatarFile = java.io.File(avatarPath)
                if (avatarFile.exists()) {
                    adapter.setBotAvatarPath(avatarPath)
                }
            }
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
     * 格式化模型上下文窗口显示文本
     *
     * 示例：
     * - gpt-4o + 128000 + 0 → "gpt-4o · 128K"
     * - gpt-4o + 128000 + 23000 → "gpt-4o · 23K/128K (18%)"
     * - deepseek-chat + 1000000 + 800000 → "deepseek-chat · 800K/1M (80%)"
     */
    private fun formatModelInfo(
        modelId: String?,
        contextWindow: Int,
        tokensUsed: Int = 0
    ): String {
        if (modelId.isNullOrBlank() || contextWindow <= 0) return ""
        val totalSize = formatTokenCount(contextWindow)
        if (tokensUsed <= 0) {
            return "$modelId · $totalSize"
        }
        val usedSize = formatTokenCount(tokensUsed)
        // 用浮点计算，避免大上下文窗口下整数除法直接截断为 0
        // 占比 < 1% 时保留一位小数（如 0.3%），否则显示整数
        val percentF = (tokensUsed * 100f / contextWindow).coerceIn(0f, 100f)
        val percentStr = if (percentF > 0f && percentF < 1f) {
            String.format("%.1f", percentF)
        } else {
            percentF.toInt().toString()
        }
        return "$modelId · $usedSize/$totalSize ($percentStr%)"
    }

    /**
     * 格式化 token 数为可读字符串
     */
    private fun formatTokenCount(tokens: Int): String = when {
        tokens >= 1_000_000 -> "%.1fM".format(tokens / 1_000_000.0)
            .removeSuffix(".0M") + "M"
        tokens >= 1_000 -> "${tokens / 1000}K"
        else -> "$tokens"
    }

    /**
     * 更新上下文窗口环形占比指示器
     *
     * 根据 token 使用百分比驱动环形进度：
     * - 0%-50%：灰绿（安全）
     * - 50%-80%：暖橙（警告）
     * - 80%-100%：柔红（危险）
     */
    private fun updateContextWindowProgressBar(tokensUsed: Int, contextWindow: Int) {
        if (contextWindow <= 0) {
            binding.contextWindowRing.visibility = android.view.View.GONE
            return
        }
        binding.contextWindowRing.visibility = android.view.View.VISIBLE
        binding.contextWindowRing.percent = if (tokensUsed > 0) {
            tokensUsed.toFloat() / contextWindow.toFloat()
        } else {
            0f
        }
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

    /**
     * 显示消息长按上下文菜单（微信风格：气泡下方操作条）
     */
    private var bubbleActionPopup: android.widget.PopupWindow? = null

    private fun showMessageContextMenu(message: ChatUiMessage, bubbleView: View) {
        // 先关闭之前的弹出
        bubbleActionPopup?.dismiss()
        bubbleActionPopup = null

        val popupView = layoutInflater.inflate(R.layout.popup_bubble_action, null)
        val actionCopy = popupView.findViewById<TextView>(R.id.actionCopy)
        val actionQuote = popupView.findViewById<TextView>(R.id.actionQuote)
        val actionRevoke = popupView.findViewById<TextView>(R.id.actionRevoke)

        // 撤回：仅用户消息可撤回
        actionRevoke.visibility = if (message.sender == Sender.USER && !message.isRevoked) View.VISIBLE else View.GONE

        actionCopy.setOnClickListener {
            bubbleActionPopup?.dismiss()
            copyMessageContent(message)
        }
        actionQuote.setOnClickListener {
            bubbleActionPopup?.dismiss()
            viewModel.onEvent(ChatUiEvent.QuoteMessage(
                messageId = message.id,
                sender = message.sender.name,
                content = message.content,
                isImage = message.localImageUri != null || message.imageUrl != null,
                imageUrl = message.localImageUri ?: message.imageUrl,
                imageBase64 = null
            ))
        }
        actionRevoke.setOnClickListener {
            bubbleActionPopup?.dismiss()
            viewModel.onEvent(ChatUiEvent.RevokeMessage(message.id))
        }

        val popup = android.widget.PopupWindow(
            popupView,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        // 点击外部关闭
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = 4f

        bubbleActionPopup = popup

        // 定位到气泡下方
        val location = IntArray(2)
        bubbleView.getLocationOnScreen(location)
        val anchorX = location[0]
        val anchorY = location[1] + bubbleView.height + 2

        // 计算PopupWindow水平偏移：让操作条中心对齐气泡中心
        popupView.measure(
            android.view.View.MeasureSpec.UNSPECIFIED,
            android.view.View.MeasureSpec.UNSPECIFIED
        )
        val popupWidth = popupView.measuredWidth
        val bubbleWidth = bubbleView.width
        val offsetX = (bubbleWidth - popupWidth) / 2

        // 确保不超出屏幕左边界
        val adjustedOffsetX = if (anchorX + offsetX < 0) -anchorX else offsetX
        // 确保不超出屏幕右边界
        val screenWidth = resources.displayMetrics.widthPixels
        val maxOffsetX = screenWidth - anchorX - popupWidth
        val finalOffsetX = if (adjustedOffsetX > maxOffsetX) maxOffsetX else adjustedOffsetX

        popup.showAtLocation(bubbleView, android.view.Gravity.NO_GRAVITY, anchorX + finalOffsetX, anchorY)
    }

    /**
     * 复制消息内容到剪贴板
     */
    private fun copyMessageContent(message: ChatUiMessage) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("message", message.content))
        ToastTop.show(binding.root, "已复制")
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

    @SuppressLint("ClickableViewAccessibility")
    private fun showImagePreviewDialog(imageUri: String) {
        val dialog = Dialog(this, R.style.ImagePreviewDialog)
        dialog.setContentView(R.layout.dialog_image_preview)
        dialog.setCancelable(true)

        val imageView = dialog.findViewById<ImageView>(R.id.imagePreviewFull)
        val rootView = dialog.findViewById<View>(R.id.imagePreviewRoot)

        // 使用 Glide 加载图片（正确处理 picker URI 权限问题）
        Glide.with(this)
            .load(imageUri.toUri())
            .transition(com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade(300))
            .into(imageView)

        // 蒙版模糊背景
        dialog.window?.setDimAmount(0.85f)

        // 点击任意位置关闭
        rootView?.setOnClickListener { dialog.dismiss() }
        imageView.setOnClickListener { dialog.dismiss() }

        dialog.show()

        // 全屏布局
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun showFilePreviewDialog(filePath: String, fileName: String, fileType: String) {
        val file = java.io.File(filePath)
        if (!file.exists()) {
            ToastTop.show(binding.root, "文件不存在")
            return
        }

        val dialog = Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<android.widget.TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<android.widget.ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<android.widget.ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<android.webkit.WebView>(R.id.webViewPreview)

        textFileName.text = fileName
        btnClose.setOnClickListener { dialog.dismiss() }

        // 横屏/竖屏切换
        val originalOrientation = requestedOrientation
        btnRotate.setOnClickListener {
            requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
        dialog.setOnDismissListener {
            requestedOrientation = originalOrientation
        }

        // 给顶部栏添加状态栏高度的 paddingTop，避免与系统状态栏重叠
        val topBar = dialog.findViewById<android.widget.LinearLayout>(R.id.filePreviewTopBar)
        val statusBarResId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (statusBarResId > 0) {
            val statusBarHeight = resources.getDimensionPixelSize(statusBarResId)
            topBar.setPadding(topBar.paddingLeft, statusBarHeight, topBar.paddingRight, topBar.paddingBottom)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            defaultTextEncodingName = "UTF-8"
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        // 用两个标记协调：页面加载完成 + 内容解析完成，两者都就绪后注入内容
        var pageReady = false
        var parsedContent: String? = null

        fun injectIfReady() {
            val text = parsedContent ?: return
            if (!pageReady) return
            val escaped = text
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            webView.evaluateJavascript("renderContent(\"$escaped\", \"$fileType\")", null)
        }

        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                pageReady = true
                injectIfReady()
            }
        }

        webView.loadUrl("file:///android_asset/file_preview/preview.html")

        // 异步加载内容：二进制类型（PDF/Office）用 FileParser 解析，文本类型直接读取
        lifecycleScope.launch {
            parsedContent = try {
                val uri = android.net.Uri.fromFile(file)
                when (fileType.lowercase()) {
                    "pdf", "docx", "xlsx", "pptx" -> {
                        val parsed = com.example.chat.infra.file.FileParser.parse(applicationContext, uri, fileType)
                        parsed.content
                    }
                    else -> file.readText(Charsets.UTF_8)
                }
            } catch (e: Exception) {
                "文件解析失败：${e.message}"
            }
            injectIfReady()
        }

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun shareFile(filePath: String, fileName: String, fileType: String) {
        val file = java.io.File(filePath)
        if (!file.exists()) {
            ToastTop.show(binding.root, "文件不存在")
            return
        }

        val uri = androidx.core.content.FileProvider.getUriForFile(
            this, "${packageName}.fileprovider", file
        )
        val mimeType = when (fileType.lowercase()) {
            "json" -> "application/json"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "csv" -> "text/csv"
            "md", "markdown" -> "text/markdown"
            else -> "text/plain"
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(android.content.Intent.createChooser(intent, "分享文件"))
    }

    private fun downloadImageToGallery(imageUrl: String?) {
        if (imageUrl.isNullOrBlank()) {
            ToastTop.show(binding.root, "图片地址无效")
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
                    // 网络 URL：下载图片（复用共享 OkHttpClient）
                    val request = okhttp3.Request.Builder().url(imageUrl).build()
                    imageBytes = withContext(Dispatchers.IO) {
                        val response = sharedOkHttpClient.newCall(request).execute()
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
                    ToastTop.show(binding.root, "保存失败: 无法创建文件")
                    return@launch
                }

                resolver.openOutputStream(imageUri)?.use { outputStream ->
                    outputStream.write(imageBytes)
                } ?: run {
                    ToastTop.show(binding.root, "保存失败: 无法写入")
                    return@launch
                }

                android.util.Log.d("ChatActivity", "Image saved to: $imageUri")
                ToastTop.show(
                    binding.root,
                    "图片已保存到相册",
                    actionLabel = "查看",
                    onAction = {
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                            setDataAndType(imageUri, mimeType)
                            flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        }
                        startActivity(intent)
                    }
                )
            } catch (e: Exception) {
                android.util.Log.e("ChatActivity", "Download failed", e)
                val errorMsg = e.message ?: e::class.java.simpleName ?: "未知错误"
                ToastTop.show(binding.root, "下载失败: $errorMsg")
            }
        }
    }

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
