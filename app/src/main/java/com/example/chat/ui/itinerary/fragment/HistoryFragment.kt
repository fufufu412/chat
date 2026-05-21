package com.example.chat.ui.itinerary.fragment

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.DialogEditScheduleItemBottomBinding
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ItineraryEntity
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.engine.EventEngine
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.scheduler.model.TriggerConfig
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.components.RoleSelectorDialog
import com.example.chat.ui.itinerary.ItineraryActivity
import com.example.chat.ui.itinerary.adapter.ItineraryHistoryAdapter
import com.example.chat.ui.itinerary.adapter.ScheduleItemSwipeAdapter
import com.example.chat.ui.location.LocationPickerActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.abs

/**
 * History Fragment - 通过父Activity访问注入的依赖
 * 使用现代化底部弹窗和滑动列表项
 */
class HistoryFragment : Fragment(R.layout.fragment_itinerary_history) {

    private lateinit var adapter: ItineraryHistoryAdapter

    // 通过父Activity访问注入的依赖
    private val itineraryDao: ItineraryDao
        get() = (requireActivity() as ItineraryActivity).itineraryDao

    private val eventEngine: EventEngine
        get() = (requireActivity() as ItineraryActivity).eventEngine

    // 当前编辑的位置触发配置
    private var currentGeofenceConfig: TriggerConfig.GeofenceConfig? = null
    private var currentEditingItinerary: ItineraryEntity? = null
    private var currentEditingItem: ScheduleItem? = null
    private var currentEditDialog: Dialog? = null

    // 时间选择器状态
    private var dialogHour: Int = 9
    private var dialogMinute: Int = 0

    // 对话框中选中的角色ID
    private var dialogSelectedRoleId: String? = null

    // 位置选择器
    private val locationPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            currentGeofenceConfig = LocationPickerActivity.createGeofenceConfigFromResult(result.data)
            // 更新弹窗UI显示
            currentEditDialog?.let { dialog ->
                updateGeofenceDisplayInDialog(dialog)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerHistory)
        adapter = ItineraryHistoryAdapter(
            onItemClick = { itinerary -> showItineraryDetail(itinerary) },
            onEditClick = { itinerary -> showItineraryEditDialog(itinerary) },
            onDeleteClick = { itinerary -> confirmDelete(itinerary) }
        )
        recyclerView.adapter = adapter
        recyclerView.layoutManager = LinearLayoutManager(requireContext())

        // 滚动时关闭滑开的项
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    adapter.closeCurrentSwiped()
                }
            }
        })

        // 点击容器关闭滑开的项
        view.findViewById<View>(R.id.rootContainer)?.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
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

        loadHistory()
    }

    private fun loadHistory() {
        lifecycleScope.launch {
            itineraryDao.getAllItineraries().collect { itineraries ->
                // 过滤掉AI行程（roleId以"AI_AGENT:"开头），只显示用户行程
                val userItineraries = itineraries.filter { !it.roleId.startsWith("AI_AGENT:") }

                if (userItineraries.isEmpty()) {
                    view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.VISIBLE
                    view?.findViewById<RecyclerView>(R.id.recyclerHistory)?.visibility = View.GONE
                } else {
                    view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.GONE
                    view?.findViewById<RecyclerView>(R.id.recyclerHistory)?.visibility = View.VISIBLE
                    adapter.submitList(userItineraries)
                }
            }
        }
    }

    /**
     * 外部调用：为指定日期显示添加行程项对话框
     */
    fun showAddItemDialogForDateExternal(date: LocalDate) {
        showAddItemDialogForDate(date)
    }

    /**
     * 外部调用：刷新数据
     */
    fun refreshData() {
        refreshHistoryList()
    }

    private fun showItineraryDetail(itinerary: ItineraryEntity) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
            .sortedBy { it.datetime }

        if (items.isEmpty()) {
            Snackbar.make(requireView(), "行程数据为空", Snackbar.LENGTH_SHORT).show()
            return
        }

        // 使用底部弹窗显示详情
        val dialog = Dialog(requireContext(), R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(createDetailView(itinerary, items))
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun createDetailView(itinerary: ItineraryEntity, items: List<ScheduleItem>): View {
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(context.getColor(R.color.surface))
            setPadding(24, 16, 24, 24)
        }

        // Drag Handle
        val handle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(40.dpToPx(), 4.dpToPx()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setBackgroundResource(R.drawable.miku_dialog_handle)
        }
        container.addView(handle)

        // Title
        val title = TextView(context).apply {
            text = "${itinerary.date} 行程详情"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(context.getColor(R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 16.dpToPx()
            }
        }
        container.addView(title)

        // Items list - 使用卡片样式
        for (item in items) {
            val card = MaterialCardView(context).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = 8.dpToPx()
                }
                radius = 12f.dpToPx()
                cardElevation = 0f
                setCardBackgroundColor(context.getColor(R.color.surface_variant))
                strokeColor = context.getColor(R.color.divider)
                strokeWidth = 1.dpToPx()
            }

            val cardContent = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dpToPx(), 12.dpToPx(), 16.dpToPx(), 12.dpToPx())
            }

            // 活动内容
            val activityText = TextView(context).apply {
                text = item.activity
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(context.getColor(R.color.text_primary))
            }
            cardContent.addView(activityText)

            // 地点（如果有）
            if (!item.location.isNullOrBlank()) {
                val locationText = TextView(context).apply {
                    text = item.location
                    textSize = 13f
                    setTextColor(context.getColor(R.color.text_secondary))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = 4.dpToPx()
                    }
                }
                cardContent.addView(locationText)
            }

            // 触发方式标签
            val triggerInfo = TextView(context).apply {
                val triggerText = buildString {
                    if (item.hasTimeTrigger()) append("时间触发")
                    if (item.hasGeofenceTrigger()) {
                        if (isNotEmpty()) append(" · ")
                        append("位置触发")
                    }
                }
                text = triggerText.ifEmpty { "无触发设置" }
                textSize = 12f
                setTextColor(context.getColor(R.color.text_hint))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = 6.dpToPx()
                }
            }
            cardContent.addView(triggerInfo)

            // 拍照标记
            if (item.needPhoto) {
                val photoTag = TextView(context).apply {
                    text = "拍照留念"
                    textSize = 12f
                    setTextColor(context.getColor(R.color.primary))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = 4.dpToPx()
                    }
                }
                cardContent.addView(photoTag)
            }

            card.addView(cardContent)
            container.addView(card)
        }

        // Close button
        val closeBtn = MaterialButton(context).apply {
            text = "关闭"
            setBackgroundColor(context.getColor(R.color.primary))
            setTextColor(context.getColor(R.color.white))
            cornerRadius = 24.dpToPx()
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48.dpToPx()).apply {
                topMargin = 24.dpToPx()
            }
            setOnClickListener {
                (parent as? Dialog)?.dismiss()
            }
        }
        container.addView(closeBtn)

        return container
    }

    private fun Int.dpToPx(): Int {
        return (this * resources.displayMetrics.density).toInt()
    }

    private fun Float.dpToPx(): Float {
        return this * resources.displayMetrics.density
    }

    /**
     * 显示行程编辑对话框 - 选择要编辑的行程项
     */
    private fun showItineraryEditDialog(itinerary: ItineraryEntity) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
            .sortedBy { it.datetime }

        if (items.isEmpty()) {
            Snackbar.make(requireView(), "行程数据为空", Snackbar.LENGTH_SHORT).show()
            return
        }

        // 使用底部弹窗显示选择列表
        val dialog = Dialog(requireContext(), R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(createEditSelectView(itinerary, items, this))
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun createEditSelectView(itinerary: ItineraryEntity, items: List<ScheduleItem>, parentDialog: Dialog): View {
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(context.getColor(R.color.surface))
            setPadding(24, 16, 24, 24)
        }

        // Drag Handle
        val handle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(40.dpToPx(), 4.dpToPx()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setBackgroundResource(R.drawable.miku_dialog_handle)
        }
        container.addView(handle)

        // 顶部日期标题行
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 16.dpToPx()
            }
        }

        // 解析日期并显示
        val date = try {
            LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (e: Exception) {
            null
        }

        val dateText = TextView(context).apply {
            text = when (date) {
                LocalDate.now() -> "今天"
                LocalDate.now().plusDays(1) -> "明天"
                LocalDate.now().minusDays(1) -> "昨天"
                else -> date?.format(DateTimeFormatter.ofPattern("MM月dd日")) ?: itinerary.date
            }
            textSize = 13f
            setTextColor(context.getColor(R.color.text_hint))
            // 与列表项时间标签对齐：列表项容器padding=12dp + 时间标签padding=6dp
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = 18.dpToPx()
            }
        }
        headerRow.addView(dateText)
        container.addView(headerRow)

        // RecyclerView
        val recyclerView = RecyclerView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 8.dpToPx()
            }
            layoutManager = LinearLayoutManager(context)
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER
        }

        val adapter = ScheduleItemSwipeAdapter(
            onEditClick = { item ->
                // 关闭弹窗并进入编辑
                parentDialog.dismiss()
                showEditItemDialog(itinerary, item)
            },
            onDeleteClick = { item ->
                // 先显示确认对话框，确认后再关闭弹窗并删除
                ModernDialogHelper.showConfirmDialog(
                    context = context,
                    title = "删除行程项",
                    message = "确定要删除「${item.activity}」吗？",
                    confirmText = "删除",
                    cancelText = "取消"
                ) {
                    // 确认后关闭底部弹窗
                    parentDialog.dismiss()
                    // 执行删除
                    lifecycleScope.launch {
                        deleteScheduleItem(itinerary, item)
                    }
                }
            }
        )
        adapter.submitList(items)
        recyclerView.adapter = adapter

        // 滚动时关闭滑开的项
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    adapter.closeCurrentSwiped()
                }
            }
        })

        container.addView(recyclerView)

        // Cancel button
        val cancelBtn = MaterialButton(context).apply {
            text = "取消"
            setBackgroundColor(context.getColor(R.color.surface_variant))
            setTextColor(context.getColor(R.color.text_primary))
            cornerRadius = 24.dpToPx()
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48.dpToPx()).apply {
                topMargin = 16.dpToPx()
            }
            setOnClickListener {
                (parent as? Dialog)?.dismiss()
            }
        }
        container.addView(cancelBtn)

        return container
    }

    private fun confirmDelete(itinerary: ItineraryEntity) {
        ModernDialogHelper.showConfirmDialog(
            context = requireContext(),
            title = "删除行程",
            message = "确定要删除 ${itinerary.date} 的行程吗？",
            confirmText = "删除",
            cancelText = "取消"
        ) {
            lifecycleScope.launch {
                eventEngine.deleteItinerary(
                    LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
                )
            }
        }
    }

    private fun confirmDeleteItem(itinerary: ItineraryEntity, item: ScheduleItem) {
        ModernDialogHelper.showConfirmDialog(
            context = requireContext(),
            title = "删除行程项",
            message = "确定要删除「${item.activity}」吗？",
            confirmText = "删除",
            cancelText = "取消"
        ) {
            lifecycleScope.launch {
                deleteScheduleItem(itinerary, item)
            }
        }
    }

    /**
     * 为指定日期显示添加行程项对话框
     */
    private fun showAddItemDialogForDate(date: LocalDate) {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)

        // 检查该日期是否已有行程（使用Activity当前选中的角色）
        lifecycleScope.launch {
            val activity = requireActivity() as ItineraryActivity
            val currentRoleId = activity.getSelectedRole()?.id ?: ""
            // 用户行程使用不带 "AI_AGENT:" 前缀的 roleId
            val existingItinerary = itineraryDao.getByDateAndRole(dateStr, currentRoleId)

            // 使用现代化底部弹窗
            val dialogBinding = DialogEditScheduleItemBottomBinding.inflate(layoutInflater)

            // 清空位置触发配置
            currentGeofenceConfig = null
            currentEditingItinerary = existingItinerary
            currentEditingItem = null

            // 设置默认选中的角色（使用Activity当前选中的角色）
            dialogSelectedRoleId = currentRoleId

            // 设置默认时间
            dialogHour = if (date == LocalDate.now()) {
                LocalDateTime.now().plusHours(1).hour
            } else {
                9
            }
            dialogMinute = 0
            updateTimeDisplay(dialogBinding)

            // 默认开启时间触发
            dialogBinding.switchTimeTrigger.isChecked = true
            dialogBinding.layoutTimePicker.visibility = View.VISIBLE

            // 默认关闭位置触发
            dialogBinding.switchGeofenceTrigger.isChecked = false
            dialogBinding.layoutGeofenceConfig.visibility = View.GONE
            updateGeofenceDisplay(dialogBinding)

            // 更新角色显示
            updateDialogRoleDisplay(dialogBinding)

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
            val dialog = Dialog(requireContext(), R.style.ThemeOverlay_Chat_BottomSheet).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setContentView(dialogBinding.root)
                window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                window?.setGravity(Gravity.BOTTOM)
                window?.setWindowAnimations(R.style.DialogSlideAnimation)
                window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            }
            currentEditDialog = dialog

            dialogBinding.textTitle.text = "新建日程 - ${date.format(DateTimeFormatter.ofPattern("MM月dd日"))}"
            dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
            dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
            dialogBinding.btnSave.setOnClickListener {
                val activityText = dialogBinding.editActivity.text?.toString()?.trim()
                val location = dialogBinding.editLocation.text?.toString()?.trim()
                val needPhoto = dialogBinding.switchNeedPhoto.isChecked
                val geofenceEnabled = dialogBinding.switchGeofenceTrigger.isChecked
                val timeEnabled = dialogBinding.switchTimeTrigger.isChecked
                val timeStr = String.format("%02d:%02d", dialogHour, dialogMinute)

                if (activityText.isNullOrBlank()) {
                    Snackbar.make(requireView(), "请输入活动内容", Snackbar.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                if (!timeEnabled && !geofenceEnabled) {
                    Snackbar.make(requireView(), "请至少选择一种触发方式", Snackbar.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                // 位置触发开关打开时，必须有有效的位置配置
                if (geofenceEnabled && currentGeofenceConfig == null) {
                    Snackbar.make(requireView(), "请选择触发位置", Snackbar.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val geofenceConfig = if (geofenceEnabled) currentGeofenceConfig else null

                lifecycleScope.launch {
                    addScheduleItem(date, activityText, timeStr, timeEnabled, location, needPhoto, geofenceConfig)
                }
                dialog.dismiss()
            }

            dialog.setCanceledOnTouchOutside(true)
            dialog.setOnDismissListener {
                currentEditDialog = null
            }
            dialog.show()
        }
    }

    /**
     * 添加行程项
     */
    private suspend fun addScheduleItem(
        date: LocalDate,
        activity: String,
        timeStr: String,
        timeEnabled: Boolean,
        location: String?,
        needPhoto: Boolean,
        geofenceTrigger: TriggerConfig.GeofenceConfig?
    ) {
        val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)

        // 解析时间
        val datetime = if (timeEnabled) {
            val timeParts = timeStr.split(":")
            val hour = timeParts.getOrNull(0)?.toIntOrNull() ?: 9
            val minute = timeParts.getOrNull(1)?.toIntOrNull() ?: 0
            date.atTime(hour, minute)
        } else {
            null
        }

        val autoPhotoContext = if (needPhoto) "在${location ?: "工作地点"}执行活动：$activity" else null

        // 创建新的行程项
        val newItem = ScheduleItem(
            id = UUID.randomUUID().toString(),
            activity = activity,
            datetime = datetime,
            location = location?.takeIf { it.isNotBlank() },
            needPhoto = needPhoto,
            photoContext = autoPhotoContext,
            geofenceTrigger = geofenceTrigger
        )

        // 获取或创建行程记录（使用 roleId 区分用户行程和AI行程）
        // 用户行程使用不带 "AI_AGENT:" 前缀的 roleId
        val roleId = dialogSelectedRoleId ?: ""
        val existingItinerary = itineraryDao.getByDateAndRole(dateStr, roleId)

        if (existingItinerary == null) {
            // 创建新的行程记录（用户行程）
            val newItinerary = ItineraryEntity(
                id = UUID.randomUUID().toString(),
                date = dateStr,
                roleId = roleId,
                rawText = activity,  // 用户手动创建，rawText 为活动内容
                scheduleItemsJson = ScheduleItemJsonConverter.fromScheduleItems(listOf(newItem))
            )
            itineraryDao.insert(newItinerary)
        } else {
            // 添加到现有行程（确保是用户行程）
            val existingItems = ScheduleItemJsonConverter.toScheduleItems(existingItinerary.scheduleItemsJson).toMutableList()
            existingItems.add(newItem)
            val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(existingItems)
            itineraryDao.insert(existingItinerary.copy(scheduleItemsJson = updatedJson))
        }

        // 创建触发器
        eventEngine.createTriggerForItem(newItem, roleId, dateStr)

        Snackbar.make(requireView(), "「${activity}」已添加", Snackbar.LENGTH_SHORT).show()
    }

    private fun showEditItemDialog(itinerary: ItineraryEntity, item: ScheduleItem) {
        // 使用现代化底部弹窗
        val dialogBinding = DialogEditScheduleItemBottomBinding.inflate(layoutInflater)

        // 保存当前编辑的行程和项
        currentEditingItinerary = itinerary
        currentEditingItem = item
        currentGeofenceConfig = item.geofenceTrigger

        // 填充现有数据
        dialogBinding.editActivity.setText(item.activity)
        dialogBinding.editLocation.setText(item.location ?: "")
        dialogBinding.switchNeedPhoto.isChecked = item.needPhoto

        // 设置时间触发开关
        val hasTimeTrigger = item.hasTimeTrigger()
        dialogBinding.switchTimeTrigger.isChecked = hasTimeTrigger
        dialogBinding.layoutTimePicker.visibility = if (hasTimeTrigger) View.VISIBLE else View.GONE

        // 设置位置触发配置
        dialogBinding.switchGeofenceTrigger.isChecked = item.geofenceTrigger != null
        updateGeofenceDisplay(dialogBinding)

        // 设置时间
        dialogHour = item.datetime?.hour ?: 9
        dialogMinute = item.datetime?.minute ?: 0
        updateTimeDisplay(dialogBinding)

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
        val dialog = Dialog(requireContext(), R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        currentEditDialog = dialog

        dialogBinding.textTitle.text = "编辑行程"
        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            val activity = dialogBinding.editActivity.text?.toString()?.trim()
            val location = dialogBinding.editLocation.text?.toString()?.trim()
            val needPhoto = dialogBinding.switchNeedPhoto.isChecked
            val geofenceEnabled = dialogBinding.switchGeofenceTrigger.isChecked
            val timeEnabled = dialogBinding.switchTimeTrigger.isChecked
            val timeStr = String.format("%02d:%02d", dialogHour, dialogMinute)

            if (activity.isNullOrBlank()) {
                Snackbar.make(requireView(), "请输入活动内容", Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // 至少需要一种触发方式
            if (!timeEnabled && !geofenceEnabled) {
                Snackbar.make(requireView(), "请至少选择一种触发方式", Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // 位置触发开关打开时，必须有有效的位置配置
            if (geofenceEnabled && currentGeofenceConfig == null) {
                Snackbar.make(requireView(), "请选择触发位置", Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val geofenceConfig = if (geofenceEnabled) currentGeofenceConfig else null
            lifecycleScope.launch {
                updateScheduleItem(itinerary, item, activity, timeStr, timeEnabled, location, needPhoto, geofenceConfig)
            }
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener {
            currentEditDialog = null
        }
        dialog.show()
    }

    /**
     * 更新弹窗中的位置触发显示
     */
    private fun updateGeofenceDisplayInDialog(dialog: Dialog) {
        currentEditDialog?.let {
            val textSelectLocation = it.findViewById<TextView>(R.id.textSelectLocation)
            val textGeofenceStatus = it.findViewById<TextView>(R.id.textGeofenceStatus)
            val layoutGeofenceConfig = it.findViewById<View>(R.id.layoutGeofenceConfig)

            val config = currentGeofenceConfig
            if (config != null) {
                textSelectLocation?.text = config.name ?: "已选择位置"
                textGeofenceStatus?.text = "半径 ${config.radiusMeters.toInt()}m，${if (config.enter) "进入" else "离开"}时触发"
                layoutGeofenceConfig?.visibility = View.VISIBLE
            }
        }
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
        val intent = Intent(requireContext(), LocationPickerActivity::class.java)
        currentGeofenceConfig?.let { config ->
            intent.putExtra(LocationPickerActivity.EXTRA_LATITUDE, config.latitude)
            intent.putExtra(LocationPickerActivity.EXTRA_LONGITUDE, config.longitude)
            intent.putExtra(LocationPickerActivity.EXTRA_RADIUS, config.radiusMeters)
            intent.putExtra(LocationPickerActivity.EXTRA_ENTER, config.enter)
            intent.putExtra(LocationPickerActivity.EXTRA_EXIT, config.exit)
            intent.putExtra(LocationPickerActivity.EXTRA_NAME, config.name)
        }
        locationPickerLauncher.launch(intent)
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

    private suspend fun deleteScheduleItem(itinerary: ItineraryEntity, item: ScheduleItem) {
        // 先取消触发器
        eventEngine.cancelTriggerForItem(item)

        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson).toMutableList()
        items.removeAll { it.id == item.id }

        if (items.isEmpty()) {
            // 如果没有剩余项，删除整个行程
            itineraryDao.delete(itinerary)
        } else {
            // 否则更新行程，移除该项
            val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(items)
            val updatedEntity = itinerary.copy(
                scheduleItemsJson = updatedJson,
                updatedAt = System.currentTimeMillis()
            )
            itineraryDao.update(updatedEntity)
        }

        // 手动刷新列表
        refreshHistoryList()
    }

    private fun refreshHistoryList() {
        lifecycleScope.launch {
            val itineraries = itineraryDao.getAllItinerariesOnce()
            val userItineraries = itineraries.filter { !it.roleId.startsWith("AI_AGENT:") }

            if (userItineraries.isEmpty()) {
                view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.VISIBLE
                view?.findViewById<RecyclerView>(R.id.recyclerHistory)?.visibility = View.GONE
            } else {
                view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.GONE
                view?.findViewById<RecyclerView>(R.id.recyclerHistory)?.visibility = View.VISIBLE
                adapter.submitList(userItineraries)
            }
        }
    }

    private suspend fun updateScheduleItem(
        itinerary: ItineraryEntity,
        item: ScheduleItem,
        newActivity: String,
        timeStr: String,
        timeEnabled: Boolean,
        newLocation: String?,
        needPhoto: Boolean,
        geofenceTrigger: TriggerConfig.GeofenceConfig?
    ) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson).toMutableList()
        val index = items.indexOfFirst { it.id == item.id }

        if (index >= 0) {
            // 解析新时间（仅在启用时间触发时）
            val newDateTime = if (timeEnabled) {
                val timeParts = timeStr.split(":")
                val hour = timeParts.getOrNull(0)?.toIntOrNull() ?: 9
                val minute = timeParts.getOrNull(1)?.toIntOrNull() ?: 0

                item.datetime?.withHour(hour)?.withMinute(minute)
                    ?: LocalDateTime.of(
                        LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE),
                        LocalTime.of(hour, minute)
                    )
            } else {
                null  // 只有位置触发，没有时间
            }

            val autoPhotoContext = if (needPhoto) "在${newLocation ?: "工作地点"}执行活动：$newActivity" else null

            val updatedItem = item.copy(
                activity = newActivity,
                datetime = newDateTime,
                location = newLocation?.takeIf { it.isNotBlank() },
                needPhoto = needPhoto,
                photoContext = autoPhotoContext,
                geofenceTrigger = geofenceTrigger
            )
            items[index] = updatedItem

            val updatedJson = ScheduleItemJsonConverter.fromScheduleItems(items)
            val updatedEntity = itinerary.copy(scheduleItemsJson = updatedJson)
            itineraryDao.insert(updatedEntity)

            // 更新触发器（先取消旧的，再创建新的）
            eventEngine.cancelTriggerForItem(item)
            eventEngine.createTriggerForItem(updatedItem, itinerary.roleId, itinerary.date)

            Snackbar.make(requireView(), "保存成功", Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * 更新对话框中的角色显示
     */
    private fun updateDialogRoleDisplay(dialogBinding: DialogEditScheduleItemBottomBinding) {
        val activity = requireActivity() as ItineraryActivity
        val roleManager = activity.roleManager
        val role = dialogSelectedRoleId?.let { roleManager.getRole(it) }

        if (role != null) {
            dialogBinding.textSelectRole.text = role.name
            dialogBinding.textRoleStatus.text = "已绑定AI角色"
            // 加载角色头像
            if (!role.avatar.isNullOrBlank()) {
                try {
                    val uri = role.avatar.toUri()
                    dialogBinding.iconRole.setImageURI(uri)
                    dialogBinding.iconRole.imageTintList = null
                } catch (e: Exception) {
                    dialogBinding.iconRole.setImageResource(R.drawable.ic_bot)
                    dialogBinding.iconRole.imageTintList = ColorStateList.valueOf(requireContext().getColor(R.color.primary))
                }
            } else {
                dialogBinding.iconRole.setImageResource(R.drawable.ic_bot)
                dialogBinding.iconRole.imageTintList = ColorStateList.valueOf(requireContext().getColor(R.color.primary))
            }
        } else {
            dialogBinding.textSelectRole.text = "点击选择角色"
            dialogBinding.textRoleStatus.text = "选择要绑定的AI角色"
            dialogBinding.iconRole.setImageResource(R.drawable.ic_bot)
            dialogBinding.iconRole.imageTintList = ColorStateList.valueOf(requireContext().getColor(R.color.primary))
        }
    }

    /**
     * 显示角色选择对话框
     */
    private fun showRoleSelectorForDialog(dialogBinding: DialogEditScheduleItemBottomBinding) {
        val activity = requireActivity() as ItineraryActivity
        val roleManager = activity.roleManager
        val roles = roleManager.listRoles().filter { !it.isOfficialAccount }

        if (roles.isEmpty()) {
            Snackbar.make(requireView(), "没有可用的AI角色", Snackbar.LENGTH_SHORT).show()
            return
        }

        RoleSelectorDialog(
            context = requireContext(),
            roles = roles,
            selectedRoleId = dialogSelectedRoleId
        ) { role ->
            dialogSelectedRoleId = role.id
            updateDialogRoleDisplay(dialogBinding)
        }.show()
    }
}