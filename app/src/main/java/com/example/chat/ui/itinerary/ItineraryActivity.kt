package com.example.chat.ui.itinerary

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.databinding.ActivityItineraryBinding
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.engine.EventEngine
import com.example.chat.infra.scheduler.engine.SyncResult
import com.example.chat.infra.scheduler.parser.IcsParser
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.ui.components.RoleSelectorDialog
import com.example.chat.ui.itinerary.fragment.HistoryFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.LocalDate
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
        loadFragment()
        observeState()
    }

    private fun initViews() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnAddSchedule.setOnClickListener {
            showCreateMethodDialog()
        }
    }

    private fun loadFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, HistoryFragment())
            .commit()
    }

    private fun observeState() {
        viewModel.uploadState.observe(this) { state ->
            when (state) {
                is UploadState.Loading -> {
                    val roleName = selectedRole?.name ?: "AI"
                    binding.generatingCapsule.show("正在为 $roleName 解析行程...")
                }
                is UploadState.Success -> {
                    binding.generatingCapsule.showSuccess("已创建 ${state.result.added} 个任务")
                    // 刷新Fragment中的列表
                    val historyFragment = supportFragmentManager.findFragmentById(R.id.fragmentContainer) as? HistoryFragment
                    historyFragment?.refreshData()
                    viewModel.resetState()
                }
                is UploadState.Error -> {
                    binding.generatingCapsule.showError("解析失败")
                    viewModel.resetState()
                }
                is UploadState.Idle -> {}
            }
        }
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
                emptyList()
            }

            if (items.isEmpty()) {
                Snackbar.make(binding.root, "文件内容已读取，请使用AI解析", Snackbar.LENGTH_LONG).show()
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

                // 从XML中提取文本
                documentXml?.let { xml ->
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
     * Open file picker
     */
    fun openFilePicker() {
        try {
            filePickerLauncher.launch("*/*")
        } catch (e: Exception) {
            Snackbar.make(binding.root, "无法打开文件选择器", Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * 显示创建方式选择对话框 - 先选择日期
     */
    private fun showCreateMethodDialog() {
        com.example.chat.ui.components.ModernDatePicker.show(
            fragmentManager = supportFragmentManager,
            initialDate = selectedDate
        ) { date ->
            selectedDate = date
            showCreateMethodDialogInternal(date)
        }
    }

    /**
     * 显示创建方式选择对话框内部实现
     */
    private fun showCreateMethodDialogInternal(date: LocalDate) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_create_method, null)
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogView)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        dialogView.findViewById<com.google.android.material.card.MaterialCardView>(R.id.cardManual)?.setOnClickListener {
            dialog.dismiss()
            val historyFragment = supportFragmentManager.findFragmentById(R.id.fragmentContainer) as? HistoryFragment
            historyFragment?.showAddItemDialogForDateExternal(date)
        }

        dialogView.findViewById<com.google.android.material.card.MaterialCardView>(R.id.cardAiGenerate)?.setOnClickListener {
            dialog.dismiss()
            showAiGenerateDialog(date)
        }

        dialogView.findViewById<com.google.android.material.card.MaterialCardView>(R.id.cardFileImport)?.setOnClickListener {
            dialog.dismiss()
            openFilePicker()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    /**
     * 显示AI生成行程对话框 - 用户输入自然语言描述
     */
    private fun showAiGenerateDialog(date: LocalDate) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_ai_generate, null)
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogView)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val textDate = dialogView.findViewById<TextView>(R.id.textDate)
        textDate.text = date.format(DateTimeFormatter.ofPattern("yyyy年 MM月 dd日"))

        val editDescription = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editDescription)

        dialogView.findViewById<View>(R.id.btnClose).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }

        dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnGenerate).setOnClickListener {
            val description = editDescription.text?.toString()?.trim()
            if (description.isNullOrBlank()) {
                Snackbar.make(binding.root, "请输入行程描述", Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            dialog.dismiss()
            parseItinerary(description)
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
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
}