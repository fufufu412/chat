package com.example.chat.ui.aiitinerary

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.ActivityAiDailyItineraryBinding
import com.example.chat.databinding.DialogEditScheduleItemBottomBinding
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ItineraryEntity
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.engine.EventEngine
import com.example.chat.infra.scheduler.executor.AIAgentItineraryGenerator
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.scheduler.model.TriggerConfig
import com.example.chat.infra.scheduler.parser.IcsParser
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.aiitinerary.adapter.AIDailyItineraryAdapter
import com.example.chat.ui.common.UiNotifier
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.components.RoleSelectorDialog
import com.example.chat.ui.location.LocationPickerActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import androidx.core.net.toUri
import kotlin.math.abs
import androidx.core.graphics.drawable.toDrawable

/**
 * AI每日行程管理界面
 * 支持查看、创建、编辑、删除AI每日的行程安排
 */
@AndroidEntryPoint
class AIDailyItineraryActivity : AppCompatActivity() {

    companion object {
        private const val REQUEST_CODE_LOCATION_PICKER = 1001
    }

    private lateinit var binding: ActivityAiDailyItineraryBinding

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var itineraryDao: ItineraryDao

    @Inject
    lateinit var aiAgentItineraryGenerator: AIAgentItineraryGenerator

    @Inject
    lateinit var eventEngine: EventEngine

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var icsParser: IcsParser

    private var currentDate: LocalDate = LocalDate.now()
    private var currentRoleId: String? = null

    /** 文件选择器 */
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { handleFileSelected(it) }
    }

    /** 时间选择器状态 */
    private var dialogHour: Int = 9
    private var dialogMinute: Int = 0

    /** 当前编辑的位置触发配置 */
    private var currentGeofenceConfig: TriggerConfig.GeofenceConfig? = null

    /** 对话框中选中的角色ID */
    private var dialogSelectedRoleId: String? = null

    /** AI行程专用的roleId，使用特殊前缀与用户行程分离 */
    private val aiRoleId: String?
        get() = currentRoleId?.let { "AI_AGENT:$it" }

    private val adapter = AIDailyItineraryAdapter(
        onEditClick = { item -> showEditItemDialog(item) },
        onDeleteClick = { item -> deleteScheduleItem(item) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiDailyItineraryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        setupFab()

        // 加载数据（排除公众号，使用第一个非公众号角色）
        val activeRole = roleManager.getActiveRole()
        currentRoleId = if (activeRole != null && !activeRole.isOfficialAccount) {
            activeRole.id
        } else {
            roleManager.listRoles().firstOrNull { !it.isOfficialAccount }?.id
        }
        loadItinerary()
    }

    private fun setupToolbar() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    private fun setupRecyclerView() {
        binding.recyclerItinerary.layoutManager = LinearLayoutManager(this)
        binding.recyclerItinerary.adapter = adapter

        // 滚动时关闭滑开的项
        binding.recyclerItinerary.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING) {
                    adapter.closeCurrentSwiped()
                }
            }
        })
    }

    private fun setupFab() {
        binding.btnAddSchedule.setOnClickListener {
            showCreateMethodDialog()
        }
    }

    /**
     * 显示创建方式选择对话框 - 先选择日期
     */
    private fun showCreateMethodDialog() {
        com.example.chat.ui.components.ModernDatePicker.show(
            fragmentManager = supportFragmentManager,
            initialDate = currentDate
        ) { selectedDate ->
            currentDate = selectedDate
            showCreateMethodDialogInternal(selectedDate)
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
            showAddItemDialog()
        }

        dialogView.findViewById<com.google.android.material.card.MaterialCardView>(R.id.cardAiGenerate)?.setOnClickListener {
            dialog.dismiss()
            showRoleSelectorForGenerate()
        }

        dialogView.findViewById<com.google.android.material.card.MaterialCardView>(R.id.cardFileImport)?.setOnClickListener {
            dialog.dismiss()
            openFilePicker()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    /**
     * 显示角色选择对话框（用于AI生成）
     */
    private fun showRoleSelectorForGenerate() {
        val roles = roleManager.listRoles().filter { !it.isOfficialAccount }
        if (roles.isEmpty()) {
            UiNotifier.warning(findViewById(android.R.id.content), "没有可用的AI角色")
            return
        }

        RoleSelectorDialog(
            context = this,
            roles = roles,
            selectedRoleId = currentRoleId
        ) { role ->
            currentRoleId = role.id
            generateItinerary()
        }.show()
    }

    /**
     * 打开文件选择器
     */
    private fun openFilePicker() {
        try {
            filePickerLauncher.launch("*/*")
        } catch (e: Exception) {
            UiNotifier.error(findViewById(android.R.id.content), "无法打开文件选择器")
        }
    }

    /**
     * 处理文件选择
     */
    private fun handleFileSelected(uri: Uri) {
        try {
            val fileName = getFileName(uri)
            val extension = fileName.substringAfterLast('.', "").lowercase()

            val content = when (extension) {
                "txt", "csv", "ics" -> {
                    contentResolver.openInputStream(uri)?.use { inputStream ->
                        BufferedReader(InputStreamReader(inputStream)).readText()
                    } ?: ""
                }
                "docx" -> {
                    extractTextFromDocx(uri)
                }
                else -> {
                    UiNotifier.warning(findViewById(android.R.id.content), "不支持的文件格式：.$extension")
                    return
                }
            }

            if (content.isBlank()) {
                UiNotifier.info(findViewById(android.R.id.content), "文件内容为空")
                return
            }

            // 根据文件内容检测格式并解析
            val items = if (icsParser.isIcsFormat(content)) {
                icsParser.parse(content, currentDate)
            } else {
                emptyList()
            }

            if (items.isEmpty()) {
                UiNotifier.warning(findViewById(android.R.id.content), "未找到有效的行程数据")
            } else {
                // 导入行程
                importItineraryFromItems(items)
                UiNotifier.success(findViewById(android.R.id.content), "成功导入 ${items.size} 个行程")
            }
        } catch (e: Exception) {
            UiNotifier.error(findViewById(android.R.id.content), "读取文件失败：${e.message}")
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

                val zipFile = java.util.zip.ZipFile(tempFile)
                val documentXml = zipFile.getEntry("word/document.xml")?.let { entry ->
                    zipFile.getInputStream(entry).bufferedReader().readText()
                }
                zipFile.close()
                tempFile.delete()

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

    /**
     * 获取文件名
     */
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
     * 从行程项列表导入行程
     */
    private fun importItineraryFromItems(items: List<ScheduleItem>) {
        val roleId = currentRoleId ?: return
        val aiRoleId = "AI_AGENT:$roleId"

        lifecycleScope.launch {
            try {
                val dateStr = currentDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val itinerary = itineraryDao.getByDateAndRole(dateStr, aiRoleId)

                val existingItems = if (itinerary != null) {
                    ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                } else {
                    emptyList()
                }

                val updatedItems = existingItems + items

                val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(updatedItems)
                if (itinerary != null) {
                    itineraryDao.update(itinerary.copy(
                        scheduleItemsJson = updatedJson,
                        updatedAt = System.currentTimeMillis()
                    ))
                } else {
                    itineraryDao.insert(ItineraryEntity(
                        id = java.util.UUID.randomUUID().toString(),
                        date = dateStr,
                        roleId = aiRoleId,
                        rawText = "",
                        scheduleItemsJson = updatedJson
                    ))
                }

                // 为新项创建触发器
                items.forEach { item ->
                    eventEngine.createTriggerForItem(item, aiRoleId, dateStr)
                }

                loadItinerary()
            } catch (e: Exception) {
                UiNotifier.error(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "导入失败：${e.message}")
            }
        }
    }

    private fun loadItinerary() {
        val roleId = currentRoleId ?: run {
            showNoRoleMessage()
            return
        }
        val storedRoleId = "AI_AGENT:$roleId"

        lifecycleScope.launch {
            try {
                val dateStr = currentDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val itinerary = itineraryDao.getByDateAndRole(dateStr, storedRoleId)

                if (itinerary != null) {
                    val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                    val sortedItems = items.sortedBy { it.datetime }
                    adapter.submitList(sortedItems)
                    binding.textEmpty.visibility = if (sortedItems.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                } else {
                    adapter.submitList(emptyList())
                    binding.textEmpty.visibility = android.view.View.VISIBLE
                }
            } catch (e: Exception) {
                UiNotifier.error(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "加载失败: ${e.message}")
            }
        }
    }

    private fun showNoRoleMessage() {
        UiNotifier.warning(findViewById(android.R.id.content), "请先选择一个AI角色")
        finish()
    }

    /**
     * 为对话框显示角色选择器
     */
    private fun showRoleSelectorForDialog(dialogBinding: DialogEditScheduleItemBottomBinding) {
        // 只显示非公众号的AI角色
        val roles = roleManager.listRoles().filter { !it.isOfficialAccount }
        if (roles.isEmpty()) {
            UiNotifier.warning(findViewById(android.R.id.content), "没有可用的AI角色")
            return
        }

        RoleSelectorDialog(
            context = this,
            roles = roles,
            selectedRoleId = dialogSelectedRoleId
        ) { role ->
            dialogSelectedRoleId = role.id
            updateDialogRoleDisplay(dialogBinding)
        }.show()
    }

    /**
     * 更新对话框中的角色显示
     */
    private fun updateDialogRoleDisplay(dialogBinding: DialogEditScheduleItemBottomBinding) {
        val role = dialogSelectedRoleId?.let { roleManager.getRole(it) }
        if (role != null) {
            dialogBinding.textSelectRole.text = role.name
            dialogBinding.textRoleStatus.text = "已绑定角色"
            dialogBinding.textSelectRole.setTextColor(getColor(R.color.text_primary))
            dialogBinding.textRoleStatus.setTextColor(getColor(R.color.text_hint))

            // 加载角色头像
            if (!role.avatar.isNullOrBlank()) {
                try {
                    val uri = role.avatar.toUri()
                    dialogBinding.iconRole.setImageURI(uri)
                    dialogBinding.iconRole.imageTintList = null
                } catch (e: Exception) {
                    dialogBinding.iconRole.setImageResource(R.drawable.ic_bot)
                    dialogBinding.iconRole.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.primary))
                }
            } else {
                dialogBinding.iconRole.setImageResource(R.drawable.ic_bot)
                dialogBinding.iconRole.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.primary))
            }
        } else {
            dialogBinding.textSelectRole.text = "点击选择角色"
            dialogBinding.textRoleStatus.text = "选择要绑定的AI角色"
            dialogBinding.textSelectRole.setTextColor(getColor(R.color.primary))
            dialogBinding.iconRole.setImageResource(R.drawable.ic_bot)
            dialogBinding.iconRole.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.primary))
        }
    }

    private fun showAddItemDialog() {
        val roleId = currentRoleId

        val dialogBinding = DialogEditScheduleItemBottomBinding.inflate(layoutInflater)

        // 设置默认选中的角色（使用当前绑定的角色）
        dialogSelectedRoleId = roleId
        updateDialogRoleDisplay(dialogBinding)

        // 设置默认时间
        dialogHour = if (currentDate == LocalDate.now()) {
            LocalDateTime.now().plusHours(1).hour
        } else {
            9
        }
        dialogMinute = 0
        updateTimeDisplay(dialogBinding)

        // 清空位置触发配置
        currentGeofenceConfig = null
        updateGeofenceDisplay(dialogBinding)

        // 默认开启时间触发
        dialogBinding.switchTimeTrigger.isChecked = true
        dialogBinding.layoutTimePicker.visibility = View.VISIBLE

        // 默认关闭位置触发
        dialogBinding.switchGeofenceTrigger.isChecked = false
        dialogBinding.layoutGeofenceConfig.visibility = View.GONE

        // 角色选择点击
        dialogBinding.cardSelectRole.setOnClickListener {
            showRoleSelectorForDialog(dialogBinding)
        }

        // 时间触发开关
        dialogBinding.switchTimeTrigger.setOnCheckedChangeListener { _, isChecked ->
            dialogBinding.layoutTimePicker.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        // 滑动调整小时
        setupSwipeToAdjust(dialogBinding.layoutHour) { delta ->
            dialogHour = (dialogHour + delta + 24) % 24
            updateTimeDisplay(dialogBinding)
        }

        // 滑动调整分钟
        setupSwipeToAdjust(dialogBinding.layoutMinute) { delta ->
            dialogMinute = (dialogMinute + delta + 60) % 60
            updateTimeDisplay(dialogBinding)
        }

        // 位置触发开关
        dialogBinding.switchGeofenceTrigger.setOnCheckedChangeListener { _, isChecked ->
            dialogBinding.layoutGeofenceConfig.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (isChecked && currentGeofenceConfig == null) {
                // 自动打开位置选择器
                openLocationPicker()
            }
        }

        // 点击选择位置
        dialogBinding.cardSelectLocation.setOnClickListener {
            openLocationPicker()
        }

        // 创建底部弹窗
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        dialogBinding.textTitle.text = "新建行程"
        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            val activity = dialogBinding.editActivity.text?.toString()?.trim()
            val location = dialogBinding.editLocation.text?.toString()?.trim()
            val needPhoto = dialogBinding.switchNeedPhoto.isChecked
            val timeEnabled = dialogBinding.switchTimeTrigger.isChecked
            val geofenceEnabled = dialogBinding.switchGeofenceTrigger.isChecked
            val timeStr = String.format("%02d:%02d", dialogHour, dialogMinute)

            // 使用对话框中选中的角色
            val selectedRoleId = dialogSelectedRoleId

            if (selectedRoleId == null) {
                UiNotifier.warning(findViewById(android.R.id.content), "请选择绑定的角色")
                return@setOnClickListener
            }

            if (activity.isNullOrBlank()) {
                UiNotifier.warning(findViewById(android.R.id.content), "请输入活动内容")
                return@setOnClickListener
            }

            if (!timeEnabled && !geofenceEnabled) {
                UiNotifier.warning(findViewById(android.R.id.content), "请至少选择一种触发方式")
                return@setOnClickListener
            }

            // 位置触发开关打开时，必须有有效的位置配置
            if (geofenceEnabled && currentGeofenceConfig == null) {
                UiNotifier.warning(findViewById(android.R.id.content), "请选择触发位置")
                return@setOnClickListener
            }

            val geofenceConfig = if (geofenceEnabled) currentGeofenceConfig else null
            addScheduleItem(selectedRoleId, activity, timeStr, location, needPhoto, geofenceConfig, timeEnabled)
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showEditItemDialog(item: ScheduleItem) {
        val roleId = currentRoleId ?: return

        val dialogBinding = DialogEditScheduleItemBottomBinding.inflate(layoutInflater)

        // 设置当前选中的角色（使用行程绑定的角色或当前角色）
        dialogSelectedRoleId = roleId
        updateDialogRoleDisplay(dialogBinding)

        // 填充现有数据
        dialogBinding.editActivity.setText(item.activity)
        dialogBinding.editLocation.setText(item.location ?: "")
        dialogBinding.switchNeedPhoto.isChecked = item.needPhoto

        // 设置位置触发配置
        currentGeofenceConfig = item.geofenceTrigger
        dialogBinding.switchGeofenceTrigger.isChecked = item.geofenceTrigger != null
        updateGeofenceDisplay(dialogBinding)

        // 设置时间触发开关
        val hasTimeTrigger = item.hasTimeTrigger()
        dialogBinding.switchTimeTrigger.isChecked = hasTimeTrigger
        dialogBinding.layoutTimePicker.visibility = if (hasTimeTrigger) View.VISIBLE else View.GONE

        // 设置时间（如果有）
        dialogHour = item.datetime?.hour ?: 9
        dialogMinute = item.datetime?.minute ?: 0
        updateTimeDisplay(dialogBinding)

        // 角色选择点击
        dialogBinding.cardSelectRole.setOnClickListener {
            showRoleSelectorForDialog(dialogBinding)
        }

        // 时间触发开关
        dialogBinding.switchTimeTrigger.setOnCheckedChangeListener { _, isChecked ->
            dialogBinding.layoutTimePicker.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        // 滑动调整小时
        setupSwipeToAdjust(dialogBinding.layoutHour) { delta ->
            dialogHour = (dialogHour + delta + 24) % 24
            updateTimeDisplay(dialogBinding)
        }

        // 滑动调整分钟
        setupSwipeToAdjust(dialogBinding.layoutMinute) { delta ->
            dialogMinute = (dialogMinute + delta + 60) % 60
            updateTimeDisplay(dialogBinding)
        }

        // 位置触发开关
        dialogBinding.switchGeofenceTrigger.setOnCheckedChangeListener { _, isChecked ->
            dialogBinding.layoutGeofenceConfig.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (isChecked && currentGeofenceConfig == null) {
                openLocationPicker()
            }
        }

        // 点击选择位置
        dialogBinding.cardSelectLocation.setOnClickListener {
            openLocationPicker()
        }

        // 创建底部弹窗
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        }

        dialogBinding.textTitle.text = "编辑行程"
        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            val activity = dialogBinding.editActivity.text?.toString()?.trim()
            val location = dialogBinding.editLocation.text?.toString()?.trim()
            val needPhoto = dialogBinding.switchNeedPhoto.isChecked
            val timeEnabled = dialogBinding.switchTimeTrigger.isChecked
            val geofenceEnabled = dialogBinding.switchGeofenceTrigger.isChecked
            val timeStr = String.format("%02d:%02d", dialogHour, dialogMinute)

            if (activity.isNullOrBlank()) {
                UiNotifier.warning(findViewById(android.R.id.content), "请输入活动内容")
                return@setOnClickListener
            }

            if (!timeEnabled && !geofenceEnabled) {
                UiNotifier.warning(findViewById(android.R.id.content), "请至少选择一种触发方式")
                return@setOnClickListener
            }

            // 位置触发开关打开时，必须有有效的位置配置
            if (geofenceEnabled && currentGeofenceConfig == null) {
                UiNotifier.warning(findViewById(android.R.id.content), "请选择触发位置")
                return@setOnClickListener
            }

            val geofenceConfig = if (geofenceEnabled) currentGeofenceConfig else null
            updateScheduleItem(item, activity, timeStr, timeEnabled, location, needPhoto, geofenceConfig)
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    /**
     * 更新位置触发显示
     */
    private fun updateGeofenceDisplay(dialogBinding: DialogEditScheduleItemBottomBinding) {
        val config = currentGeofenceConfig
        if (config != null) {
            dialogBinding.textSelectLocation.text = config.name ?: "已选择位置"
            dialogBinding.textGeofenceStatus.text = "半径 ${config.radiusMeters.toInt()}m，${if (config.enter) "进入" else "离开"}时触发"
            dialogBinding.layoutGeofenceConfig.visibility = View.VISIBLE
        } else {
            dialogBinding.textSelectLocation.text = "点击选择触发位置"
            dialogBinding.textGeofenceStatus.text = "到达位置时触发提醒"
        }
    }

    /**
     * 打开位置选择器
     */
    private fun openLocationPicker() {
        val intent = android.content.Intent(this, LocationPickerActivity::class.java)
        // 如果已有配置，传入以便编辑
        currentGeofenceConfig?.let { config ->
            intent.putExtra(LocationPickerActivity.EXTRA_LATITUDE, config.latitude)
            intent.putExtra(LocationPickerActivity.EXTRA_LONGITUDE, config.longitude)
            intent.putExtra(LocationPickerActivity.EXTRA_RADIUS, config.radiusMeters)
            intent.putExtra(LocationPickerActivity.EXTRA_ENTER, config.enter)
            intent.putExtra(LocationPickerActivity.EXTRA_EXIT, config.exit)
            intent.putExtra(LocationPickerActivity.EXTRA_NAME, config.name)
        }
        startActivityForResult(intent, REQUEST_CODE_LOCATION_PICKER)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_LOCATION_PICKER && resultCode == Activity.RESULT_OK) {
            currentGeofenceConfig = LocationPickerActivity.createGeofenceConfigFromResult(data)
            // 提示用户已选择位置
            currentGeofenceConfig?.let { config ->
                UiNotifier.info(findViewById(android.R.id.content), "已选择: ${config.name ?: "位置"}")
            }
        }
    }

    private fun updateTimeDisplay(dialogBinding: DialogEditScheduleItemBottomBinding) {
        dialogBinding.textHour.text = String.format("%02d", dialogHour)
        dialogBinding.textMinute.text = String.format("%02d", dialogMinute)
    }

    /**
     * 设置滑动调整时间
     */
    private fun setupSwipeToAdjust(view: View, onDelta: (Int) -> Unit) {
        var lastY = 0f
        val sensitivity = 20f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastY = event.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaY = lastY - event.y
                    if (abs(deltaY) >= sensitivity) {
                        val adjust = if (deltaY > 0) 1 else -1
                        onDelta(adjust)
                        lastY = event.y
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    lastY = 0f
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    lastY = 0f
                    true
                }
                else -> false
            }
        }
    }

    private fun showDeleteConfirmDialog(item: ScheduleItem) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除行程",
            message = "确定要删除「${item.activity}」吗？",
            confirmText = "删除",
            cancelText = "取消"
        ) {
            deleteScheduleItem(item)
        }
    }

    private fun addScheduleItem(roleId: String, activity: String, timeStr: String, location: String?, needPhoto: Boolean, geofenceConfig: TriggerConfig.GeofenceConfig?, timeEnabled: Boolean = true) {
        val aiRoleId = "AI_AGENT:$roleId"
        lifecycleScope.launch {
            try {
                // 解析时间（仅当启用时间触发时）
                val datetime = if (timeEnabled) {
                    val timeParts = timeStr.split(":")
                    val hour = timeParts.getOrNull(0)?.toIntOrNull() ?: 9
                    val minute = timeParts.getOrNull(1)?.toIntOrNull() ?: 0
                    currentDate.atTime(hour, minute)
                } else {
                    null
                }

                // photoContext 由 AI 根据活动描述自动生成
                val autoPhotoContext = if (needPhoto) "在${location ?: "工作地点"}执行活动：$activity" else null

                val newItem = ScheduleItem(
                    id = java.util.UUID.randomUUID().toString(),
                    datetime = datetime,
                    activity = activity,
                    location = location?.takeIf { it.isNotBlank() },
                    needPhoto = needPhoto,
                    photoContext = autoPhotoContext,
                    dressCode = null,
                    geofenceTrigger = geofenceConfig
                )

                // 获取现有行程
                val dateStr = currentDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val itinerary = itineraryDao.getByDateAndRole(dateStr, aiRoleId)

                val existingItems = if (itinerary != null) {
                    ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                } else {
                    emptyList()
                }

                // 添加新项
                val updatedItems = existingItems + newItem

                // 直接保存到数据库，不走 LLM 解析
                val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(updatedItems)
                if (itinerary != null) {
                    itineraryDao.update(itinerary.copy(
                        scheduleItemsJson = updatedJson,
                        updatedAt = System.currentTimeMillis()
                    ))
                } else {
                    itineraryDao.insert(ItineraryEntity(
                        id = java.util.UUID.randomUUID().toString(),
                        date = dateStr,
                        roleId = aiRoleId,
                        rawText = "",
                        scheduleItemsJson = updatedJson
                    ))
                }

                // 为新项创建触发器
                eventEngine.createTriggerForItem(newItem, aiRoleId, dateStr)

                UiNotifier.success(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "「${activity}」已添加")
                loadItinerary()
            } catch (e: Exception) {
                UiNotifier.error(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "添加失败，请重试")
            }
        }
    }

    private fun updateScheduleItem(oldItem: ScheduleItem, activity: String, timeStr: String, timeEnabled: Boolean, location: String?, needPhoto: Boolean, geofenceConfig: TriggerConfig.GeofenceConfig?) {
        val roleId = currentRoleId ?: return
        val aiRoleId = "AI_AGENT:$roleId"

        lifecycleScope.launch {
            try {
                // 解析时间（仅当启用时间触发时）
                val datetime = if (timeEnabled) {
                    val timeParts = timeStr.split(":")
                    val hour = timeParts.getOrNull(0)?.toIntOrNull() ?: 9
                    val minute = timeParts.getOrNull(1)?.toIntOrNull() ?: 0
                    currentDate.atTime(hour, minute)
                } else {
                    null
                }

                // photoContext 由 AI 根据活动描述自动生成
                val autoPhotoContext = if (needPhoto) "在${location ?: "工作地点"}执行活动：$activity" else null

                val updatedItem = oldItem.copy(
                    datetime = datetime,
                    activity = activity,
                    location = location?.takeIf { it.isNotBlank() },
                    needPhoto = needPhoto,
                    photoContext = autoPhotoContext,
                    geofenceTrigger = geofenceConfig
                )

                // 获取现有行程
                val dateStr = currentDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val itinerary = itineraryDao.getByDateAndRole(dateStr, aiRoleId)

                if (itinerary != null) {
                    val existingItems = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                    val updatedItems = existingItems.map { if (it.id == oldItem.id) updatedItem else it }

                    // 直接保存到数据库，不走 LLM 解析
                    val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(updatedItems)
                    itineraryDao.update(itinerary.copy(
                        scheduleItemsJson = updatedJson,
                        updatedAt = System.currentTimeMillis()
                    ))

                    // 更新触发器（先取消旧的，再创建新的）
                    eventEngine.cancelTriggerForItem(oldItem)
                    eventEngine.createTriggerForItem(updatedItem, aiRoleId, dateStr)

                    UiNotifier.success(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "「${updatedItem.activity}」已保存")
                    loadItinerary()
                }
            } catch (e: Exception) {
                UiNotifier.error(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "保存失败，请重试")
            }
        }
    }

    private fun deleteScheduleItem(item: ScheduleItem) {
        val roleId = currentRoleId ?: return
        val aiRoleId = "AI_AGENT:$roleId"

        lifecycleScope.launch {
            try {
                // 先取消触发器（包括围栏触发器）
                eventEngine.cancelTriggerForItem(item)

                val dateStr = currentDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val itinerary = itineraryDao.getByDateAndRole(dateStr, aiRoleId)

                if (itinerary != null) {
                    val existingItems = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                    val updatedItems = existingItems.filter { it.id != item.id }

                    if (updatedItems.isEmpty()) {
                        // 如果没有剩余项，直接删除整个行程记录
                        itineraryDao.delete(itinerary)
                    } else {
                        // 更新行程记录
                        val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(updatedItems)
                        val updatedEntity = itinerary.copy(
                            scheduleItemsJson = updatedJson,
                            updatedAt = System.currentTimeMillis()
                        )
                        itineraryDao.update(updatedEntity)
                    }

                    UiNotifier.success(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "「${item.activity}」已删除")
                    loadItinerary()
                }
            } catch (e: Exception) {
                UiNotifier.error(this@AIDailyItineraryActivity.findViewById(android.R.id.content), "删除失败，请重试")
            }
        }
    }

    private fun generateItinerary() {
        val roleId = currentRoleId ?: run {
            UiNotifier.warning(findViewById(android.R.id.content), "请先选择一个AI角色")
            return
        }

        // 显示灵动岛样式的生成进度胶囊
        binding.generatingCapsule.show("正在为 ${roleManager.getRole(roleId)?.name ?: "AI"} 生成行程...")

        lifecycleScope.launch {
            try {
                val result = aiAgentItineraryGenerator.generateDailyItineraryForRole(roleId, currentDate)

                if (result.success) {
                    binding.generatingCapsule.showSuccess("生成完成")
                    loadItinerary()
                } else {
                    binding.generatingCapsule.showError("生成失败")
                }
            } catch (e: Exception) {
                binding.generatingCapsule.showError("生成失败")
            }
        }
    }
}