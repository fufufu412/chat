package com.example.chat.ui.aiitinerary

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.ActivityAiDailyItineraryBinding
import com.example.chat.databinding.DialogEditScheduleItemBottomBinding
import com.example.chat.databinding.ItemAiDailyItineraryBinding
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ItineraryEntity
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.engine.EventEngine
import com.example.chat.infra.scheduler.executor.AIAgentItineraryGenerator
import com.example.chat.infra.scheduler.trigger.DailyItineraryScheduler
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.components.RoleSelectorDialog
import com.google.android.material.datepicker.MaterialDatePicker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import androidx.core.net.toUri
import kotlin.math.abs

/**
 * AI每日行程管理界面
 * 支持查看、创建、编辑、删除AI每日的行程安排
 */
@AndroidEntryPoint
class AIDailyItineraryActivity : AppCompatActivity() {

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

    private var currentDate: LocalDate = LocalDate.now()
    private var currentRoleId: String? = null

    /** 时间选择器状态 */
    private var dialogHour: Int = 9
    private var dialogMinute: Int = 0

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
        setupDateNavigation()
        setupRoleSelector()
        setupSwitchAutoGenerate()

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
        binding.btnGenerate.setOnClickListener {
            generateItinerary()
        }

        binding.btnAdd.setOnClickListener {
            showAddItemDialog()
        }

        // 点击任意位置关闭滑开的编辑/删除按钮
        binding.coordinatorLayout.setOnTouchListener { _, event ->
            if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                if (adapter.hasSwipedItem()) {
                    adapter.closeCurrentSwiped()
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
    }

    private fun setupDateNavigation() {
        updateDateDisplay()

        // 点击日期区域弹出日历选择器
        binding.btnSelectDate.setOnClickListener {
            showDatePicker()
        }
    }

    private fun showDatePicker() {
        val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText("选择日期")
            .setSelection(
                if (currentDate == LocalDate.now()) {
                    MaterialDatePicker.todayInUtcMilliseconds()
                } else {
                    currentDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
            )
            .build()

        datePicker.addOnPositiveButtonClickListener { selection ->
            currentDate = Instant.ofEpochMilli(selection)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
            updateDateDisplay()
            loadItinerary()
        }

        datePicker.show(supportFragmentManager, "DATE_PICKER")
    }

    private fun setupRoleSelector() {
        binding.btnRoleSelect.setOnClickListener {
            showRoleSelectorDialog()
        }
    }

    private fun setupSwitchAutoGenerate() {
        // 初始化开关状态
        binding.switchAutoGenerate.isChecked = preferencesStorage.aiDailyItineraryEnabled

        // 监听开关变化
        binding.switchAutoGenerate.setOnCheckedChangeListener { _, isChecked ->
            preferencesStorage.aiDailyItineraryEnabled = isChecked

            if (isChecked) {
                // 启用每日定时生成
                DailyItineraryScheduler.schedule(this)
                Toast.makeText(this, "已启用每日自动生成行程", Toast.LENGTH_SHORT).show()
            } else {
                // 禁用每日定时生成
                DailyItineraryScheduler.cancel(this)
                Toast.makeText(this, "已禁用每日自动生成行程", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateDateDisplay() {
        val dayOfWeek = when (currentDate.dayOfWeek.value) {
            1 -> "周一"
            2 -> "周二"
            3 -> "周三"
            4 -> "周四"
            5 -> "周五"
            6 -> "周六"
            7 -> "周日"
            else -> ""
        }
        binding.textDate.text = "${currentDate.monthValue}月${currentDate.dayOfMonth}日 $dayOfWeek"
        binding.textDateLabel.visibility = if (currentDate == LocalDate.now()) View.VISIBLE else View.GONE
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

                updateRoleDisplay()
            } catch (e: Exception) {
                Toast.makeText(this@AIDailyItineraryActivity, "加载失败: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateRoleDisplay() {
        val role = currentRoleId?.let { roleManager.getRole(it) }
        binding.textRoleName.text = role?.name ?: "选择角色"

        // 加载角色头像
        if (role != null && !role.avatar.isNullOrBlank()) {
            try {
                val uri = role.avatar.toUri()
                binding.imageRoleAvatar.setImageURI(uri)
                binding.imageRoleAvatar.imageTintList = null // 清除 tint，显示原图
            } catch (e: Exception) {
                binding.imageRoleAvatar.setImageResource(R.drawable.ic_bot)
                binding.imageRoleAvatar.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.primary))
            }
        } else {
            binding.imageRoleAvatar.setImageResource(R.drawable.ic_bot)
            binding.imageRoleAvatar.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.primary))
        }
    }

    private fun showNoRoleMessage() {
        Toast.makeText(this, "请先选择一个AI角色", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun showRoleSelectorDialog() {
        // 只显示非公众号的AI角色
        val roles = roleManager.listRoles().filter { !it.isOfficialAccount }
        if (roles.isEmpty()) {
            Toast.makeText(this, "没有可用的AI角色", Toast.LENGTH_SHORT).show()
            return
        }

        RoleSelectorDialog(
            context = this,
            roles = roles,
            selectedRoleId = currentRoleId
        ) { role ->
            currentRoleId = role.id
            loadItinerary()
        }.show()
    }

    private fun showAddItemDialog() {
        val roleId = currentRoleId ?: return

        val dialogBinding = DialogEditScheduleItemBottomBinding.inflate(layoutInflater)

        // 设置默认时间
        dialogHour = if (currentDate == LocalDate.now()) {
            LocalDateTime.now().plusHours(1).hour
        } else {
            9
        }
        dialogMinute = 0
        updateTimeDisplay(dialogBinding)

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
            val timeStr = String.format("%02d:%02d", dialogHour, dialogMinute)

            if (activity.isNullOrBlank()) {
                Toast.makeText(this, "请输入活动内容", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            addScheduleItem(roleId, activity, timeStr, location, needPhoto)
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showEditItemDialog(item: ScheduleItem) {
        val roleId = currentRoleId ?: return

        val dialogBinding = DialogEditScheduleItemBottomBinding.inflate(layoutInflater)

        // 填充现有数据
        dialogBinding.editActivity.setText(item.activity)
        dialogBinding.editLocation.setText(item.location ?: "")
        dialogBinding.switchNeedPhoto.isChecked = item.needPhoto

        // 设置时间
        dialogHour = item.datetime.hour
        dialogMinute = item.datetime.minute
        updateTimeDisplay(dialogBinding)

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

        // 创建底部弹窗
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        dialogBinding.textTitle.text = "编辑行程"
        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            val activity = dialogBinding.editActivity.text?.toString()?.trim()
            val location = dialogBinding.editLocation.text?.toString()?.trim()
            val needPhoto = dialogBinding.switchNeedPhoto.isChecked
            val timeStr = String.format("%02d:%02d", dialogHour, dialogMinute)

            if (activity.isNullOrBlank()) {
                Toast.makeText(this, "请输入活动内容", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            updateScheduleItem(item, activity, timeStr, location, needPhoto)
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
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

    private fun addScheduleItem(roleId: String, activity: String, timeStr: String, location: String?, needPhoto: Boolean) {
        val aiRoleId = "AI_AGENT:$roleId"
        lifecycleScope.launch {
            try {
                // 解析时间
                val timeParts = timeStr.split(":")
                val hour = timeParts.getOrNull(0)?.toIntOrNull() ?: 9
                val minute = timeParts.getOrNull(1)?.toIntOrNull() ?: 0
                val datetime = currentDate.atTime(hour, minute)

                // photoContext 由 AI 根据活动描述自动生成
                val autoPhotoContext = if (needPhoto) "在${location ?: "工作地点"}执行活动：$activity" else null

                val newItem = ScheduleItem(
                    id = java.util.UUID.randomUUID().toString(),
                    datetime = datetime,
                    activity = activity,
                    location = location?.takeIf { it.isNotBlank() },
                    needPhoto = needPhoto,
                    photoContext = autoPhotoContext,
                    dressCode = null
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

                Toast.makeText(this@AIDailyItineraryActivity, "添加成功", Toast.LENGTH_SHORT).show()
                loadItinerary()
            } catch (e: Exception) {
                Toast.makeText(this@AIDailyItineraryActivity, "添加失败: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateScheduleItem(oldItem: ScheduleItem, activity: String, timeStr: String, location: String?, needPhoto: Boolean) {
        val roleId = currentRoleId ?: return
        val aiRoleId = "AI_AGENT:$roleId"

        lifecycleScope.launch {
            try {
                // 解析时间
                val timeParts = timeStr.split(":")
                val hour = timeParts.getOrNull(0)?.toIntOrNull() ?: 9
                val minute = timeParts.getOrNull(1)?.toIntOrNull() ?: 0
                val datetime = currentDate.atTime(hour, minute)

                // photoContext 由 AI 根据活动描述自动生成
                val autoPhotoContext = if (needPhoto) "在${location ?: "工作地点"}执行活动：$activity" else null

                val updatedItem = oldItem.copy(
                    datetime = datetime,
                    activity = activity,
                    location = location?.takeIf { it.isNotBlank() },
                    needPhoto = needPhoto,
                    photoContext = autoPhotoContext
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

                    Toast.makeText(this@AIDailyItineraryActivity, "保存成功", Toast.LENGTH_SHORT).show()
                    loadItinerary()
                }
            } catch (e: Exception) {
                Toast.makeText(this@AIDailyItineraryActivity, "保存失败: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun deleteScheduleItem(item: ScheduleItem) {
        val roleId = currentRoleId ?: return
        val aiRoleId = "AI_AGENT:$roleId"

        lifecycleScope.launch {
            try {
                val dateStr = currentDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val itinerary = itineraryDao.getByDateAndRole(dateStr, aiRoleId)

                if (itinerary != null) {
                    val existingItems = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                    val updatedItems = existingItems.filter { it.id != item.id }

                    if (updatedItems.isEmpty()) {
                        // 如果没有剩余项，直接删除整个行程记录
                        itineraryDao.delete(itinerary)
                        // 取消该行程项的触发器
                        eventEngine.cancelTriggerForItem(item)
                    } else {
                        // 更新行程记录
                        val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(updatedItems)
                        val updatedEntity = itinerary.copy(
                            scheduleItemsJson = updatedJson,
                            updatedAt = System.currentTimeMillis()
                        )
                        itineraryDao.update(updatedEntity)
                    }

                    Toast.makeText(this@AIDailyItineraryActivity, "删除成功", Toast.LENGTH_SHORT).show()
                    loadItinerary()
                }
            } catch (e: Exception) {
                Toast.makeText(this@AIDailyItineraryActivity, "删除失败: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun generateItinerary() {
        val roleId = currentRoleId ?: run {
            Toast.makeText(this, "请先选择一个AI角色", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            try {
                Toast.makeText(this@AIDailyItineraryActivity, "正在生成行程...", Toast.LENGTH_SHORT).show()

                val result = aiAgentItineraryGenerator.generateDailyItineraryForRole(roleId, currentDate)

                if (result.success) {
                    Toast.makeText(this@AIDailyItineraryActivity, "生成成功！", Toast.LENGTH_SHORT).show()
                    loadItinerary()
                } else {
                    Toast.makeText(this@AIDailyItineraryActivity, "生成失败: ${result.error}", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@AIDailyItineraryActivity, "生成失败: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/**
 * AI每日行程列表适配器（支持左滑手势）
 */
class AIDailyItineraryAdapter(
    private val onEditClick: (ScheduleItem) -> Unit,
    private val onDeleteClick: (ScheduleItem) -> Unit
) : androidx.recyclerview.widget.ListAdapter<ScheduleItem, AIDailyItineraryAdapter.ViewHolder>(
    object : androidx.recyclerview.widget.DiffUtil.ItemCallback<ScheduleItem>() {
        override fun areItemsTheSame(oldItem: ScheduleItem, newItem: ScheduleItem) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: ScheduleItem, newItem: ScheduleItem) = oldItem == newItem
    }
) {

    private var currentSwipedHolder: ViewHolder? = null

    fun closeCurrentSwiped() {
        currentSwipedHolder?.resetSwipe()
        currentSwipedHolder = null
    }

    fun hasSwipedItem(): Boolean = currentSwipedHolder != null

    fun setSwipedHolder(holder: ViewHolder) {
        if (currentSwipedHolder != null && currentSwipedHolder != holder) {
            currentSwipedHolder?.resetSwipe()
        }
        currentSwipedHolder = holder
    }

    fun clearSwipedHolder() {
        currentSwipedHolder = null
    }

    inner class ViewHolder(
        private val binding: ItemAiDailyItineraryBinding
    ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(binding.root) {

        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentItem: ScheduleItem? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 116f * density  // 56dp * 2 + 4dp margin = 116dp
        }

        fun bind(item: ScheduleItem) {
            currentItem = item
            binding.textTime.text = item.datetime.format(DateTimeFormatter.ofPattern("HH:mm"))
            binding.textActivity.text = item.activity
            binding.locationContainer.visibility = if (item.location.isNullOrBlank()) View.GONE else View.VISIBLE
            binding.textLocation.text = item.location ?: ""
            binding.iconPhoto.visibility = if (item.needPhoto) View.VISIBLE else View.GONE

            resetSwipeInternal()
            setupSwipeGesture()

            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditClick(item)
            }

            binding.btnDelete.setOnClickListener {
                resetSwipe()
                ModernDialogHelper.showConfirmDialog(
                    context = itemView.context as AppCompatActivity,
                    title = "删除行程",
                    message = "确定要删除「${item.activity}」吗？",
                    confirmText = "删除",
                    cancelText = "取消"
                ) {
                    onDeleteClick(item)
                }
            }
        }

        private fun setupSwipeGesture() {
            var startX = 0f
            var lastX = 0f
            var isDragging = false

            binding.foregroundContent.setOnTouchListener { view, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        lastX = event.rawX
                        isDragging = false
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - lastX
                        val newTranslation = binding.foregroundContent.translationX + deltaX

                        if (newTranslation <= 0 && newTranslation >= -swipeThreshold) {
                            binding.foregroundContent.translationX = newTranslation
                        }

                        if (Math.abs(event.rawX - startX) > 10) {
                            isDragging = true
                        }
                        lastX = event.rawX
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val currentTranslation = binding.foregroundContent.translationX

                        when {
                            currentTranslation < -swipeThreshold / 4 -> {
                                binding.foregroundContent.animate()
                                    .translationX(-swipeThreshold)
                                    .setDuration(150)
                                    .start()
                                isSwipedOpen = true
                                setSwipedHolder(this)
                            }
                            else -> {
                                resetSwipe()
                            }
                        }

                        if (!isDragging) {
                            if (isSwipedOpen) {
                                resetSwipe()
                            }
                            view.performClick()
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        if (binding.foregroundContent.translationX < -swipeThreshold / 4) {
                            binding.foregroundContent.animate()
                                .translationX(-swipeThreshold)
                                .setDuration(150)
                                .start()
                            isSwipedOpen = true
                            setSwipedHolder(this)
                        } else {
                            resetSwipe()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        private fun resetSwipeInternal() {
            binding.foregroundContent.translationX = 0f
            isSwipedOpen = false
        }

        fun resetSwipe() {
            binding.foregroundContent.animate()
                .translationX(0f)
                .setDuration(150)
                .start()
            isSwipedOpen = false
            clearSwipedHolder()
        }
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemAiDailyItineraryBinding.inflate(
            android.view.LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}