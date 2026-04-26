package com.example.chat.ui.calendar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.databinding.ActivityItineraryBinding
import com.example.chat.infra.scheduler.EventEngine
import com.example.chat.infra.scheduler.IcsParser
import com.example.chat.infra.scheduler.ItineraryDao
import com.example.chat.infra.scheduler.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.SyncResult
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * 行程管理独立界面
 * 支持三种模式：
 * 1. 文本输入 - 自然语言描述行程
 * 2. 文件导入 - 导入ICS日历文件
 * 3. 历史行程 - 查看和管理历史行程
 */
@AndroidEntryPoint
class ItineraryActivity : AppCompatActivity() {

    @Inject
    lateinit var eventEngine: EventEngine

    @Inject
    lateinit var icsParser: IcsParser

    @Inject
    lateinit var itineraryDao: ItineraryDao

    @Inject
    lateinit var roleManager: com.example.chat.core.role.RoleManager

    private lateinit var binding: ActivityItineraryBinding

    private val viewModel: ItineraryViewModel by viewModels()

    // File picker result - 支持多种文本格式
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { handleFileSelected(it) }
    }

    // Current selected date
    private var selectedDate: LocalDate = LocalDate.now()

    // Current selected role
    private var selectedRole: BotRole? = null

    // For fragments to update UI
    var pendingParsedItems: List<ScheduleItem> = emptyList()
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityItineraryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 初始化当前选中的角色（排除公众号）
        val activeRole = roleManager.getActiveRole()
        selectedRole = if (activeRole != null && !activeRole.isOfficialAccount) {
            activeRole
        } else {
            roleManager.listRoles().firstOrNull { !it.isOfficialAccount }
        }

        initViews()
        setupViewPager()
        observeState()
        updateDateDisplay()
        updateRoleDisplay()
    }

    private fun initViews() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnSelectDate.setOnClickListener {
            showDatePicker()
        }

        binding.cardDate.setOnClickListener {
            showDatePicker()
        }

        binding.btnSelectRole.setOnClickListener {
            showRoleSelector()
        }

        binding.cardRole.setOnClickListener {
            showRoleSelector()
        }
    }

    private fun setupViewPager() {
        binding.viewPagerContent.adapter = ItineraryPagerAdapter(this)

        TabLayoutMediator(binding.tabLayout, binding.viewPagerContent) { tab, position ->
            tab.text = when (position) {
                0 -> "文本输入"
                1 -> "导入文件"
                2 -> "历史行程"
                else -> ""
            }
        }.attach()
    }

    private fun observeState() {
        viewModel.uploadState.observe(this) { state ->
            when (state) {
                is UploadState.Loading -> {
                    Snackbar.make(binding.root, "正在解析行程...", Snackbar.LENGTH_SHORT).show()
                }
                is UploadState.Success -> {
                    showSuccessAndFinish(state.result)
                }
                is UploadState.Error -> {
                    Snackbar.make(binding.root, "解析失败：${state.message}", Snackbar.LENGTH_LONG).show()
                    viewModel.resetState()
                }
                is UploadState.Idle -> {}
            }
        }
    }

    private fun showSuccessAndFinish(result: SyncResult) {
        Snackbar.make(
            binding.root,
            "行程已创建：${result.added}个任务",
            Snackbar.LENGTH_LONG
        ).setAction("确定") {
            finish()
        }.show()
        viewModel.resetState()
    }

    private fun updateDateDisplay() {
        val textView = binding.textSelectedDate
        textView.text = if (selectedDate == LocalDate.now()) {
            "今天"
        } else {
            selectedDate.format(DateTimeFormatter.ofPattern("yyyy年 MM月 dd日"))
        }
    }

    /**
     * 更新角色显示
     */
    private fun updateRoleDisplay() {
        val roleName = selectedRole?.name ?: "未选择"
        binding.textSelectedRole.text = roleName
    }

    /**
     * 显示角色选择对话框
     */
    private fun showRoleSelector() {
        val roles = roleManager.listRoles().filter { !it.isOfficialAccount }
        if (roles.isEmpty()) {
            Snackbar.make(binding.root, "没有可用的AI角色", Snackbar.LENGTH_SHORT).show()
            return
        }

        RoleSelectorDialog(
            context = this,
            roles = roles,
            selectedRoleId = selectedRole?.id
        ) { role ->
            selectedRole = role
            viewModel.setSelectedRole(role.id)
            updateRoleDisplay()
        }.show()
    }

    /**
     * Handle file selection from file picker
     */
    private fun handleFileSelected(uri: Uri) {
        try {
            val fileName = getFileName(uri)
            val extension = fileName.substringAfterLast('.', "").lowercase()

            val content = when (extension) {
                "txt", "csv", "ics" -> {
                    // 纯文本格式，直接读取
                    contentResolver.openInputStream(uri)?.use { inputStream ->
                        BufferedReader(InputStreamReader(inputStream)).readText()
                    } ?: ""
                }
                "docx" -> {
                    // DOCX格式 - 提取纯文本
                    extractTextFromDocx(uri)
                }
                else -> {
                    Snackbar.make(binding.root, "不支持的文件格式：.$extension，请使用 txt、csv 或 docx 格式", Snackbar.LENGTH_SHORT).show()
                    return
                }
            }

            if (content.isBlank()) {
                Snackbar.make(binding.root, "文件内容为空", Snackbar.LENGTH_SHORT).show()
                return
            }

            // 根据文件内容检测格式并解析
            val items = if (icsParser.isIcsFormat(content)) {
                // ICS格式
                icsParser.parse(content, selectedDate)
            } else {
                // 其他格式，当作纯文本行程描述处理
                // 直接使用原始文本作为行程描述，让AI解析
                // 这里暂时用空列表，用户需要用文本输入模式
                emptyList()
            }

            if (items.isEmpty()) {
                // 无法直接解析，提示用户使用文本输入
                Snackbar.make(binding.root, "文件内容已读取，请切换到「文本输入」使用AI解析", Snackbar.LENGTH_LONG).show()
                // 将内容保存到剪贴板或临时存储
                pendingParsedItems = emptyList()
            } else {
                pendingParsedItems = items
                showPreviewDialog(fileName, items.size) {
                    val jsonContent = ScheduleItemJsonConverter.fromScheduleItems(items)
                    viewModel.setSelectedDate(selectedDate)
                    viewModel.uploadItinerary(jsonContent)
                }
            }
        } catch (e: Exception) {
            Snackbar.make(binding.root, "读取文件失败：${e.message}", Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * 从DOCX文件中提取纯文本
     */
    private fun extractTextFromDocx(uri: Uri): String {
        return try {
            contentResolver.openInputStream(uri)?.use { inputStream ->
                val tempFile = java.io.File.createTempFile("docx", ".zip")
                tempFile.outputStream().use { output ->
                    inputStream.copyTo(output)
                }

                // DOCX是ZIP格式，解压后读取word/document.xml
                val zipFile = java.util.zip.ZipFile(tempFile)
                val documentXml = zipFile.getEntry("word/document.xml")?.let { entry ->
                    zipFile.getInputStream(entry).bufferedReader().readText()
                }
                zipFile.close()
                tempFile.delete()

                // 从XML中提取文本（简单处理）
                documentXml?.let { xml ->
                    // 移除XML标签，提取纯文本
                    xml.replace(Regex("<[^>]+>"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                } ?: ""
            } ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    private fun getFileName(uri: Uri): String {
        var name = "file"
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                name = cursor.getString(nameIndex)
            }
        }
        return name
    }

    /**
     * Show preview dialog before importing
     */
    private fun showPreviewDialog(fileName: String, itemCount: Int, onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle("即将导入 $fileName")
            .setMessage("共找到 $itemCount 个日程，是否确认导入？")
            .setPositiveButton("确认导入") { _, _ -> onConfirm() }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * Open file picker - 支持多种文本格式
     */
    fun openFilePicker() {
        try {
            // 使用 "*/*" 支持所有文件类型，包括 docx
            filePickerLauncher.launch("*/*")
        } catch (e: Exception) {
            Snackbar.make(binding.root, "无法打开文件选择器", Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * Show date picker
     */
    private fun showDatePicker() {
        val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText("选择行程日期")
            .setSelection(
                if (selectedDate == LocalDate.now()) {
                    MaterialDatePicker.todayInUtcMilliseconds()
                } else {
                    selectedDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
            )
            .build()

        datePicker.addOnPositiveButtonClickListener { selection ->
            selectedDate = Instant.ofEpochMilli(selection)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
            updateDateDisplay()
        }

        datePicker.show(supportFragmentManager, "DATE_PICKER")
    }

    /**
     * Trigger itinerary parsing
     */
    fun parseItinerary(text: String) {
        if (text.isBlank()) {
            Snackbar.make(binding.root, "请输入行程描述", Snackbar.LENGTH_SHORT).show()
            return
        }
        viewModel.setSelectedDate(selectedDate)
        viewModel.setSelectedRole(selectedRole?.id ?: "")
        viewModel.uploadItinerary(text, selectedRole?.id)
    }

    /**
     * Get current selected date
     */
    fun getSelectedDate(): LocalDate = selectedDate

    /**
     * Get current selected role
     */
    fun getSelectedRole(): BotRole? = selectedRole

    /**
     * Clear pending parsed items (called from fragments)
     */
    fun clearPendingParsedItems() {
        pendingParsedItems = emptyList()
    }

    /**
     * ViewPager Adapter
     */
    private inner class ItineraryPagerAdapter(activity: AppCompatActivity) :
        FragmentStateAdapter(activity) {

        override fun getItemCount(): Int = 3

        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> TextInputFragment()
                1 -> FileImportFragment()
                2 -> HistoryFragment()
                else -> throw IllegalArgumentException("Invalid position: $position")
            }
        }
    }
}

/**
 * Text Input Fragment - 支持长按语音输入（类似微信）
 */
@AndroidEntryPoint
class TextInputFragment : Fragment(R.layout.fragment_itinerary_text_input) {

    @Inject
    lateinit var asrService: com.example.chat.infra.asr.ASRService

    private var isRecording = false
    private var recordingStartTime = 0L

    // 触摸起始位置，用于检测上滑取消
    private var touchStartY = 0f
    private val cancelThreshold = 100f // 上滑取消的阈值（像素）

    // UI 组件
    private lateinit var btnVoiceInput: View
    private lateinit var iconMic: ImageView
    private lateinit var iconRecording: ImageView
    private lateinit var voiceRecordingOverlay: View
    private lateinit var voiceMaskBackground: View
    private lateinit var pulseOuter: View
    private lateinit var pulseInner: View
    private lateinit var pulseCenter: View
    private lateinit var editItinerary: com.google.android.material.textfield.TextInputEditText

    // 动画
    private var pulseAnimatorSet: android.animation.AnimatorSet? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startRecording()
        } else {
            Snackbar.make(requireView(), "需要麦克风权限才能使用语音输入", Snackbar.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as ItineraryActivity

        // 初始化 UI 组件
        editItinerary = view.findViewById(R.id.editItinerary)
        btnVoiceInput = view.findViewById(R.id.btnVoiceInput)
        iconMic = view.findViewById(R.id.iconMic)
        iconRecording = view.findViewById(R.id.iconRecording)
        voiceRecordingOverlay = view.findViewById(R.id.voiceRecordingOverlay)
        voiceMaskBackground = view.findViewById(R.id.voiceMaskBackground)
        pulseOuter = view.findViewById(R.id.pulseOuter)
        pulseInner = view.findViewById(R.id.pulseInner)
        pulseCenter = view.findViewById(R.id.pulseCenter)

        // 解析按钮点击
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnParse)
            .setOnClickListener {
                val text = editItinerary.text?.toString() ?: ""
                activity.parseItinerary(text)
            }

        // 麦克风按钮 - 长按录音，类似微信
        btnVoiceInput.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    touchStartY = event.y
                    checkPermissionAndStartRecording()
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dy = touchStartY - event.y
                    if (dy > cancelThreshold) {
                        // 上滑取消
                        cancelRecording()
                    } else {
                        // 松手停止并识别
                        stopRecording()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    cancelRecording()
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    true
                }
                else -> false
            }
        }

        // 监听 ASR 结果
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.transcription.collect { text ->
                if (text.isNotEmpty() && !isRecording) {
                    // 录音结束后，将识别结果追加到输入框
                    val currentText = editItinerary.text?.toString() ?: ""
                    val newText = if (currentText.isEmpty()) text else "$currentText $text"
                    editItinerary.setText(newText)
                    editItinerary.setSelection(newText.length)
                }
            }
        }

        // 监听 ASR 错误
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.error.collect { error ->
                if (error != null) {
                    Snackbar.make(view, error, Snackbar.LENGTH_SHORT).show()
                    hideRecordingOverlay()
                }
            }
        }

        // 监听录音状态
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.isListening.collect { listening ->
                if (!listening && isRecording) {
                    // ASR 自动停止（例如识别完成）
                    hideRecordingOverlay()
                }
            }
        }
    }

    private fun checkPermissionAndStartRecording() {
        if (android.content.pm.PackageManager.PERMISSION_GRANTED ==
            androidx.core.content.ContextCompat.checkSelfPermission(
                requireContext(),
                android.Manifest.permission.RECORD_AUDIO
            )
        ) {
            startRecording()
        } else {
            permissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun startRecording() {
        isRecording = true
        recordingStartTime = System.currentTimeMillis()

        // 更新 UI
        showRecordingOverlay()

        // 开始录音
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.startListening()
        }
    }

    private fun stopRecording() {
        if (!isRecording) return

        val duration = System.currentTimeMillis() - recordingStartTime
        if (duration < 500) {
            // 录音时间太短，取消
            cancelRecording()
            return
        }

        isRecording = false
        hideRecordingOverlay()

        // 停止录音，等待识别结果
        asrService.stopListening()
    }

    private fun cancelRecording() {
        if (!isRecording) return

        isRecording = false
        hideRecordingOverlay()

        // 取消录音，不使用识别结果
        asrService.stopListening()

        view?.let {
            Snackbar.make(it, "已取消语音输入", Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun showRecordingOverlay() {
        // 更新麦克风按钮状态
        iconMic.visibility = View.GONE
        iconRecording.visibility = View.VISIBLE

        // 显示蒙版背景
        voiceMaskBackground.visibility = View.VISIBLE
        voiceMaskBackground.alpha = 0f
        voiceMaskBackground.animate()
            .alpha(1f)
            .setDuration(200)
            .start()

        // 显示录音覆盖层
        voiceRecordingOverlay.visibility = View.VISIBLE
        voiceRecordingOverlay.scaleX = 0.5f
        voiceRecordingOverlay.scaleY = 0.5f
        voiceRecordingOverlay.alpha = 0f
        voiceRecordingOverlay.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(200)
            .setInterpolator(android.view.animation.OvershootInterpolator())
            .start()

        // 开始脉冲动画
        startPulseAnimation()
    }

    private fun hideRecordingOverlay() {
        // 更新麦克风按钮状态
        iconMic.visibility = View.VISIBLE
        iconRecording.visibility = View.GONE

        // 停止脉冲动画
        stopPulseAnimation()

        // 隐藏蒙版背景
        voiceMaskBackground.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                voiceMaskBackground.visibility = View.GONE
            }
            .start()

        // 隐藏录音覆盖层
        voiceRecordingOverlay.animate()
            .scaleX(0.5f)
            .scaleY(0.5f)
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                voiceRecordingOverlay.visibility = View.GONE
            }
            .start()
    }

    private fun startPulseAnimation() {
        // 重置动画状态
        pulseOuter.alpha = 0f
        pulseInner.alpha = 0f
        pulseOuter.scaleX = 1f
        pulseOuter.scaleY = 1f
        pulseInner.scaleX = 1f
        pulseInner.scaleY = 1f

        // 外圈动画 - 扩散并淡出
        val outerAnimator = android.animation.AnimatorSet().apply {
            playTogether(
                android.animation.ObjectAnimator.ofFloat(pulseOuter, "scaleX", 1f, 1.8f),
                android.animation.ObjectAnimator.ofFloat(pulseOuter, "scaleY", 1f, 1.8f),
                android.animation.ObjectAnimator.ofFloat(pulseOuter, "alpha", 0.6f, 0f)
            )
            duration = 1200
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        }

        // 内圈动画 - 延迟启动，扩散并淡出
        val innerAnimator = android.animation.AnimatorSet().apply {
            playTogether(
                android.animation.ObjectAnimator.ofFloat(pulseInner, "scaleX", 1f, 1.5f),
                android.animation.ObjectAnimator.ofFloat(pulseInner, "scaleY", 1f, 1.5f),
                android.animation.ObjectAnimator.ofFloat(pulseInner, "alpha", 0.4f, 0f)
            )
            duration = 1200
            startDelay = 400
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        }

        // 中心圆 - 呼吸效果
        val centerAnimator = android.animation.AnimatorSet().apply {
            playTogether(
                android.animation.ObjectAnimator.ofFloat(pulseCenter, "scaleX", 1f, 1.15f, 1f),
                android.animation.ObjectAnimator.ofFloat(pulseCenter, "scaleY", 1f, 1.15f, 1f),
                android.animation.ObjectAnimator.ofFloat(pulseCenter, "alpha", 1f, 0.7f, 1f)
            )
            duration = 1200
            interpolator = android.view.animation.LinearInterpolator()
        }

        // 组合动画并循环播放
        pulseAnimatorSet = android.animation.AnimatorSet().apply {
            playTogether(outerAnimator, innerAnimator, centerAnimator)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (isRecording) {
                        // 重置并重新开始
                        pulseOuter.alpha = 0f
                        pulseOuter.scaleX = 1f
                        pulseOuter.scaleY = 1f
                        pulseInner.alpha = 0f
                        pulseInner.scaleX = 1f
                        pulseInner.scaleY = 1f
                        start()
                    }
                }
            })
            start()
        }
    }

    private fun stopPulseAnimation() {
        pulseAnimatorSet?.cancel()
        pulseAnimatorSet = null

        // 重置动画状态
        pulseOuter.alpha = 0f
        pulseInner.alpha = 0f
        pulseCenter.scaleX = 1f
        pulseCenter.scaleY = 1f
        pulseCenter.alpha = 1f
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (isRecording) {
            asrService.stopListening()
        }
        stopPulseAnimation()
    }
}

/**
 * File Import Fragment
 */
class FileImportFragment : Fragment(R.layout.fragment_itinerary_file_import) {

    private var selectedFileName: String = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as ItineraryActivity

        view.findViewById<View>(R.id.cardFileImport).setOnClickListener {
            activity.openFilePicker()
        }

        view.findViewById<android.widget.ImageButton>(R.id.btnClearFile).setOnClickListener {
            clearFileSelection(view)
        }

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnImport)
            .setOnClickListener {
                val items = activity.pendingParsedItems
                if (items.isNotEmpty()) {
                    val jsonContent = ScheduleItemJsonConverter.fromScheduleItems(items)
                    activity.parseItinerary(jsonContent)
                }
            }
    }

    private fun clearFileSelection(view: View) {
        activity?.let { act ->
            (act as ItineraryActivity).clearPendingParsedItems()
        }
        view.findViewById<View>(R.id.cardFileImport).visibility = View.VISIBLE
        view.findViewById<View>(R.id.cardSelectedFile).visibility = View.GONE
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnImport).isEnabled = false
    }

    fun updateFileSelection(view: View, fileName: String, itemCount: Int) {
        selectedFileName = fileName
        view.findViewById<View>(R.id.cardFileImport).visibility = View.GONE
        view.findViewById<View>(R.id.cardSelectedFile).visibility = View.VISIBLE
        view.findViewById<TextView>(R.id.textFileName).text = fileName
        view.findViewById<TextView>(R.id.textFileInfo).text = "找到 $itemCount 个日程"
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnImport).isEnabled = true
    }
}

/**
 * History Fragment - 通过父Activity访问注入的依赖
 */
class HistoryFragment : Fragment(R.layout.fragment_itinerary_history) {

    private lateinit var adapter: ItineraryHistoryAdapter

    // 通过父Activity访问注入的依赖
    private val itineraryDao: ItineraryDao
        get() = (requireActivity() as ItineraryActivity).itineraryDao

    private val eventEngine: EventEngine
        get() = (requireActivity() as ItineraryActivity).eventEngine

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val recyclerView = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerHistory)
        adapter = ItineraryHistoryAdapter(
            onViewClick = { itinerary -> showItineraryDetail(itinerary) },
            onDeleteClick = { itinerary -> confirmDelete(itinerary) },
            onEditItemClick = { itinerary, item -> showEditItemDialog(itinerary, item) },
            onDeleteItemClick = { itinerary, item -> confirmDeleteItem(itinerary, item) }
        )
        recyclerView.adapter = adapter
        recyclerView.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(requireContext())

        loadHistory()
    }

    private fun loadHistory() {
        lifecycleScope.launch {
            itineraryDao.getAllItineraries().collect { itineraries ->
                // 过滤掉AI行程（roleId以"AI_AGENT:"开头），只显示用户行程
                val userItineraries = itineraries.filter { !it.roleId.startsWith("AI_AGENT:") }

                if (userItineraries.isEmpty()) {
                    view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.VISIBLE
                    view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerHistory)?.visibility = View.GONE
                } else {
                    view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.GONE
                    view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerHistory)?.visibility = View.VISIBLE
                    adapter.submitList(userItineraries)
                }
            }
        }
    }

    private fun showItineraryDetail(itinerary: com.example.chat.infra.scheduler.ItineraryEntity) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
        val dateFormatter = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")

        val itemStrings = items.mapNotNull { item ->
            item.datetime?.let { dt ->
                "${dt.format(dateFormatter)} - ${item.activity}"
            }
        }

        if (itemStrings.isEmpty()) {
            Snackbar.make(requireView(), "行程数据格式错误", Snackbar.LENGTH_SHORT).show()
            return
        }

        MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("${itinerary.date} 行程")
            .setMessage("共 ${items.size} 项：\n\n${itemStrings.joinToString("\n")}")
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun confirmDelete(itinerary: com.example.chat.infra.scheduler.ItineraryEntity) {
        MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("删除行程")
            .setMessage("确定要删除 ${itinerary.date} 的行程吗？")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    eventEngine.deleteItinerary(
                        LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
                    )
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDeleteItem(itinerary: com.example.chat.infra.scheduler.ItineraryEntity, item: com.example.chat.infra.scheduler.model.ScheduleItem) {
        MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("删除行程项")
            .setMessage("确定要删除「${item.activity}」吗？")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    deleteScheduleItem(itinerary, item)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditItemDialog(itinerary: com.example.chat.infra.scheduler.ItineraryEntity, item: com.example.chat.infra.scheduler.model.ScheduleItem) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_schedule_item, null)
        val editActivity = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editActivity)
        val editTime = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editTime)
        val editLocation = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editLocation)

        editActivity.setText(item.activity)
        editTime.setText(item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "")
        editLocation.setText(item.location ?: "")

        MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("编辑行程项")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val newActivity = editActivity.text.toString().trim()
                val newTime = editTime.text.toString().trim()
                val newLocation = editLocation.text.toString().trim()

                if (newActivity.isNotEmpty()) {
                    lifecycleScope.launch {
                        updateScheduleItem(itinerary, item, newActivity, newTime, newLocation)
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private suspend fun deleteScheduleItem(itinerary: com.example.chat.infra.scheduler.ItineraryEntity, item: com.example.chat.infra.scheduler.model.ScheduleItem) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson).toMutableList()
        items.removeAll { it.id == item.id }

        if (items.isEmpty()) {
            // 如果没有剩余项，删除整个行程
            eventEngine.deleteItinerary(LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE))
        } else {
            // 否则更新行程，移除该项
            val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(items)
            val updatedEntity = itinerary.copy(scheduleItemsJson = updatedJson)
            itineraryDao.insert(updatedEntity)
            // 重新同步触发器
            eventEngine.syncItinerary(
                itinerary.rawText,
                LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE),
                itinerary.roleId
            )
        }
    }

    private suspend fun updateScheduleItem(
        itinerary: com.example.chat.infra.scheduler.ItineraryEntity,
        item: com.example.chat.infra.scheduler.model.ScheduleItem,
        newActivity: String,
        newTime: String,
        newLocation: String
    ) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson).toMutableList()
        val index = items.indexOfFirst { it.id == item.id }

        if (index >= 0 && item.datetime != null) {
            // 解析新时间
            val newDateTime = try {
                val timeParts = newTime.split(":")
                if (timeParts.size == 2) {
                    item.datetime?.withHour(timeParts[0].toInt())?.withMinute(timeParts[1].toInt())
                } else item.datetime
            } catch (e: Exception) {
                item.datetime
            }

            val updatedItem = item.copy(
                activity = newActivity,
                datetime = newDateTime ?: item.datetime!!,
                location = newLocation.ifBlank { null }
            )
            items[index] = updatedItem

            val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(items)
            val updatedEntity = itinerary.copy(scheduleItemsJson = updatedJson)
            itineraryDao.insert(updatedEntity)
            // 重新同步触发器
            eventEngine.syncItinerary(
                itinerary.rawText,
                LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE),
                itinerary.roleId
            )
        }
    }
}

/**
 * Itinerary History Adapter
 */
class ItineraryHistoryAdapter(
    private val onViewClick: (com.example.chat.infra.scheduler.ItineraryEntity) -> Unit,
    private val onDeleteClick: (com.example.chat.infra.scheduler.ItineraryEntity) -> Unit,
    private val onEditItemClick: (com.example.chat.infra.scheduler.ItineraryEntity, com.example.chat.infra.scheduler.model.ScheduleItem) -> Unit,
    private val onDeleteItemClick: (com.example.chat.infra.scheduler.ItineraryEntity, com.example.chat.infra.scheduler.model.ScheduleItem) -> Unit
) : androidx.recyclerview.widget.ListAdapter<com.example.chat.infra.scheduler.ItineraryEntity,
    ItineraryHistoryAdapter.ViewHolder>(
    object : androidx.recyclerview.widget.DiffUtil.ItemCallback<com.example.chat.infra.scheduler.ItineraryEntity>() {
        override fun areItemsTheSame(
            oldItem: com.example.chat.infra.scheduler.ItineraryEntity,
            newItem: com.example.chat.infra.scheduler.ItineraryEntity
        ) = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: com.example.chat.infra.scheduler.ItineraryEntity,
            newItem: com.example.chat.infra.scheduler.ItineraryEntity
        ) = oldItem == newItem
    }
) {

    class ViewHolder(view: View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
        val textDate: TextView = view.findViewById(R.id.textDate)
        val textItemCount: TextView = view.findViewById(R.id.textItemCount)
        val layoutPreview: android.view.ViewGroup = view.findViewById(R.id.layoutPreview)
        val textMoreItems: TextView = view.findViewById(R.id.textMoreItems)
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_itinerary_history, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val itinerary = getItem(position)
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)

        val date = try {
            LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (e: Exception) {
            null
        }

        holder.textDate.text = when (date) {
            LocalDate.now() -> "今天"
            LocalDate.now().plusDays(1) -> "明天"
            LocalDate.now().minusDays(1) -> "昨天"
            else -> date?.format(DateTimeFormatter.ofPattern("yyyy年 MM月 dd日")) ?: itinerary.date
        }

        holder.textItemCount.text = "${items.size}项"

        // Populate timeline preview (show first 3 items)
        holder.layoutPreview.removeAllViews()
        val displayItems = items.sortedBy { it.datetime }.take(3)
        val inflater = LayoutInflater.from(holder.itemView.context)

        displayItems.forEachIndexed { index, item ->
            val itemView = inflater.inflate(R.layout.item_itinerary_timeline, holder.layoutPreview, false)
            val textTime = itemView.findViewById<TextView>(R.id.textTime)
            val textActivity = itemView.findViewById<TextView>(R.id.textActivity)
            val iconStatus = itemView.findViewById<android.widget.ImageView>(R.id.iconStatus)
            val viewLine = itemView.findViewById<View>(R.id.viewLine)
            val btnEdit = itemView.findViewById<ImageButton>(R.id.btnEdit)
            val btnDelete = itemView.findViewById<ImageButton>(R.id.btnDeleteItem)

            // Determine status: completed (past) vs pending (future)
            val isCompleted = item.datetime?.isBefore(java.time.LocalDateTime.now()) == true

            // Hide line for last item
            if (index == displayItems.lastIndex) {
                viewLine.visibility = View.INVISIBLE
            }

            // Set status icon and color
            if (isCompleted) {
                iconStatus.setImageResource(R.drawable.ic_check)
                iconStatus.setColorFilter(holder.itemView.context.getColor(R.color.success))
                textTime.setTextColor(holder.itemView.context.getColor(R.color.text_hint))
                textActivity.setTextColor(holder.itemView.context.getColor(R.color.text_hint))
            } else {
                iconStatus.setImageResource(R.drawable.ic_timer)
                iconStatus.setColorFilter(holder.itemView.context.getColor(R.color.primary))
                textTime.setTextColor(holder.itemView.context.getColor(R.color.primary))
                textActivity.setTextColor(holder.itemView.context.getColor(R.color.text_primary))
            }

            textTime.text = item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "--:--"
            textActivity.text = item.activity

            // Set edit and delete button click listeners
            btnEdit.setOnClickListener { onEditItemClick(itinerary, item) }
            btnDelete.setOnClickListener { onDeleteItemClick(itinerary, item) }

            holder.layoutPreview.addView(itemView)
        }

        // Show "more items" indicator if there are more than 3 items
        if (items.size > 3) {
            holder.textMoreItems.visibility = View.VISIBLE
            holder.textMoreItems.text = "还有 ${items.size - 3} 项"
        } else {
            holder.textMoreItems.visibility = View.GONE
        }

        holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnView)
            ?.setOnClickListener { onViewClick(itinerary) }

        holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDelete)
            ?.setOnClickListener { onDeleteClick(itinerary) }
    }
}
