package com.example.chat.ui.task

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.task.TaskRuleConfig
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.core.task.TaskResult
import com.example.chat.databinding.ActivityTaskRuleBinding
import com.example.chat.databinding.DialogEditTaskRuleBinding
import com.example.chat.databinding.DialogCustomDaysBinding
import com.example.chat.infra.scheduler.trigger.TaskScheduler
import com.example.chat.infra.storage.ActionType
import com.example.chat.infra.storage.TaskRuleEntity
import com.example.chat.infra.storage.TriggerType
import com.example.chat.ui.common.UiNotifier
import com.example.chat.ui.components.ModernDialogHelper
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 重复类型
 */
enum class RepeatType(val label: String, val desc: String) {
    ONCE("只响一次", "点击选择重复方式"),
    DAILY("每天", "每天准时提醒"),
    WEEKDAY("工作日", "周一至周五"),
    WEEKEND("周末", "周六和周日"),
    CUSTOM("自定义", "选择特定日期")
}

@AndroidEntryPoint
class TaskRuleListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTaskRuleBinding

    @Inject
    lateinit var taskRuleManager: TaskRuleManager

    @Inject
    lateinit var roleManager: RoleManager

    private lateinit var adapter: TaskRuleListAdapter
    private lateinit var taskScheduler: TaskScheduler
    private val gson = Gson()

    private var roles: List<BotRole> = emptyList()
    private var selectedRoleIndex: Int = -1

    private var currentRepeatType: RepeatType = RepeatType.ONCE
    private var selectedDays: Set<Int> = emptySet() // 0=周日, 1=周一, ..., 6=周六
    private var hour: Int = 8
    private var minute: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTaskRuleBinding.inflate(layoutInflater)
        setContentView(binding.root)

        taskScheduler = TaskScheduler(this)

        initViews()
        observeRules()
        loadRoles()
    }

    private fun initViews() {
        binding.btnBack.setOnClickListener { finish() }

        adapter = TaskRuleListAdapter(
            onItemClick = { rule -> showEditRuleDialog(rule) },
            onEnabledChanged = { rule, enabled -> toggleRuleEnabled(rule, enabled) },
            onExecuteClick = { rule -> confirmExecuteRule(rule) },
            onDeleteClick = { rule -> showDeleteConfirmDialog(rule) }
        )

        binding.recyclerTaskRules.layoutManager = LinearLayoutManager(this)
        binding.recyclerTaskRules.adapter = adapter

        // RecyclerView 触摸监听 - 点击空白区域或任何项时关闭展开项
        binding.recyclerTaskRules.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                if (e.action == android.view.MotionEvent.ACTION_DOWN) {
                    // 如果有展开的项，关闭它
                    if (adapter.currentSwipedHolder != null) {
                        adapter.closeCurrentSwiped()
                    }
                }
                return false
            }

            override fun onTouchEvent(rv: RecyclerView, e: android.view.MotionEvent) {}
            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        })

        binding.btnAddTask.setOnClickListener { showCreateRuleDialog() }
    }

    private fun loadRoles() {
        lifecycleScope.launch {
            roles = roleManager.listRoles().filter { !it.isOfficialAccount }
            if (roles.isNotEmpty() && selectedRoleIndex < 0) {
                selectedRoleIndex = 0
            }
        }
    }

    private fun observeRules() {
        lifecycleScope.launch {
            taskRuleManager.getAllRules().collectLatest { rules ->
                val items = rules.map { rule ->
                    val role = roleManager.getRole(rule.roleId)
                    TaskRuleListAdapter.TaskRuleItem(rule, role)
                }
                adapter.submitList(items)
                updateEmptyState(items.isEmpty())
            }
        }
    }

    private fun updateEmptyState(isEmpty: Boolean) {
        binding.emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.recyclerTaskRules.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun showCreateRuleDialog() {
        selectedRoleIndex = if (roles.isNotEmpty()) 0 else -1
        currentRepeatType = RepeatType.ONCE
        selectedDays = emptySet()
        hour = 8
        minute = 0
        showEditRuleDialog(null)
    }

    private fun showEditRuleDialog(existingRule: TaskRuleEntity?) {
        val dialogBinding = DialogEditTaskRuleBinding.inflate(layoutInflater)

        // Initial time display
        updateTimeDisplay(dialogBinding)

        // Swipe gesture for hour
        setupSwipeToAdjust(dialogBinding.layoutHour) { delta ->
            hour = (hour + delta + 24) % 24
            updateTimeDisplay(dialogBinding)
        }

        // Swipe gesture for minute
        setupSwipeToAdjust(dialogBinding.layoutMinute) { delta ->
            minute = (minute + delta + 60) % 60
            updateTimeDisplay(dialogBinding)
        }

        // Update title based on new or edit
        dialogBinding.textTitle.text = if (existingRule != null) "编辑任务" else "新建任务"

        // Repeat selection - bottom sheet
        dialogBinding.cardRepeat.setOnClickListener {
            val options = RepeatType.entries.map { it.label }.toTypedArray()
            val currentIndex = RepeatType.entries.indexOf(currentRepeatType)
            ModernDialogHelper.showListDialog(this, "选择重复方式", options, currentIndex) { index ->
                currentRepeatType = RepeatType.entries[index]
                updateRepeatDisplay(dialogBinding)
                if (currentRepeatType == RepeatType.CUSTOM) {
                    showCustomDaysDialog()
                }
            }
        }

        // Role selection - bottom sheet
        dialogBinding.cardRole.setOnClickListener {
            if (roles.isEmpty()) {
                UiNotifier.warning(findViewById(android.R.id.content), "暂无可用角色")
                return@setOnClickListener
            }
            val roleNames = roles.map { it.name }.toTypedArray()
            val currentIndex = selectedRoleIndex.coerceIn(0, roles.size - 1)
            ModernDialogHelper.showListDialog(this, "选择角色", roleNames, currentIndex) { index ->
                selectedRoleIndex = index
                updateRoleDisplay(dialogBinding, roles[index])
            }
        }

        // Pre-fill existing rule
        if (existingRule != null) {
            dialogBinding.editLabel.setText(existingRule.name)

            // Parse time from trigger config
            try {
                val config = gson.fromJson(existingRule.triggerConfig, Map::class.java)
                @Suppress("UNCHECKED_CAST")

                // 方式1: 从 times 字段解析 (SPECIFIC_TIME/INTERVAL)
                val times = config["times"] as? List<String>
                if (!times.isNullOrEmpty()) {
                    val timeParts = times[0].split(":")
                    if (timeParts.size == 2) {
                        hour = timeParts[0].toIntOrNull() ?: 8
                        minute = timeParts[1].toIntOrNull() ?: 0
                    }
                } else {
                    // 方式2: 从 CRON 表达式解析 (CRON类型，如LLM创建的一次性提醒)
                    val expression = config["expression"] as? String
                    if (!expression.isNullOrEmpty()) {
                        val parts = expression.split(" ")
                        if (parts.size >= 2) {
                            minute = parts[0].toIntOrNull() ?: minute
                            hour = parts[1].toIntOrNull() ?: hour
                        }
                    } else {
                        // 方式3: 从 nextTriggerAt 解析 (兜底)
                        if (existingRule.nextTriggerAt != null && existingRule.nextTriggerAt > System.currentTimeMillis()) {
                            val calendar = java.util.Calendar.getInstance().apply {
                                timeInMillis = existingRule.nextTriggerAt
                            }
                            hour = calendar.get(java.util.Calendar.HOUR_OF_DAY)
                            minute = calendar.get(java.util.Calendar.MINUTE)
                        }
                    }
                }
            } catch (e: Exception) { /* Ignore */ }

            // Set repeat type based on isRecurring and trigger config
            currentRepeatType = if (existingRule.isRecurring) {
                RepeatType.DAILY
            } else {
                RepeatType.ONCE
            }

            // Pre-select role
            val roleIndex = roles.indexOfFirst { it.id == existingRule.roleId }
            if (roleIndex >= 0) {
                selectedRoleIndex = roleIndex
                updateRoleDisplay(dialogBinding, roles[roleIndex])
            }

            // Parse action config
            try {
                val config = gson.fromJson(existingRule.actionConfig, Map::class.java)
                dialogBinding.editPromptTemplate.setText(config["promptTemplate"] as? String ?: "")
            } catch (e: Exception) { /* Ignore */ }
        } else {
            if (roles.isNotEmpty()) {
                updateRoleDisplay(dialogBinding, roles[0])
            }
        }

        updateTimeDisplay(dialogBinding)
        updateRepeatDisplay(dialogBinding)

        // Create bottom sheet dialog
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogBinding.root)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            if (saveRule(dialogBinding, existingRule)) {
                dialog.dismiss()
            }
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun updateTimeDisplay(dialogBinding: DialogEditTaskRuleBinding) {
        dialogBinding.textHour.text = String.format("%02d", hour)
        dialogBinding.textMinute.text = String.format("%02d", minute)
    }

    /**
     * 设置滑动调整时间
     * @param view 需要监听滑动的视图
     * @param onDelta 滑动回调，delta 为正表示向上滑动（增加），为负表示向下滑动（减少）
     */
    private fun setupSwipeToAdjust(view: View, onDelta: (Int) -> Unit) {
        var lastY = 0f
        val sensitivity = 20f // 每20像素移动触发一次调整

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

    private fun updateRepeatDisplay(dialogBinding: DialogEditTaskRuleBinding) {
        dialogBinding.textRepeatLabel.text = currentRepeatType.label
        dialogBinding.textRepeatDesc.text = currentRepeatType.desc
    }

    private fun updateRoleDisplay(dialogBinding: DialogEditTaskRuleBinding, role: BotRole) {
        dialogBinding.textRoleName.text = role.name
        if (role.avatar != null) {
            val avatarFile = File(role.avatar)
            if (avatarFile.exists()) {
                dialogBinding.imageRoleAvatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            }
        }
    }

    private fun showCustomDaysDialog() {
        val dialogBinding = DialogCustomDaysBinding.inflate(layoutInflater)
        val dayNames = listOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
        val dayCards = listOf(
            dialogBinding.cardDay0, dialogBinding.cardDay1, dialogBinding.cardDay2,
            dialogBinding.cardDay3, dialogBinding.cardDay4, dialogBinding.cardDay5,
            dialogBinding.cardDay6
        )
        val dayTexts = listOf(
            dialogBinding.textDay0, dialogBinding.textDay1, dialogBinding.textDay2,
            dialogBinding.textDay3, dialogBinding.textDay4, dialogBinding.textDay5,
            dialogBinding.textDay6
        )

        // 当前选中状态
        val currentSelected = BooleanArray(7) { selectedDays.contains(it) }

        // 更新选中状态显示
        fun updateSelectionDisplay() {
            for (i in dayCards.indices) {
                val isSelected = currentSelected[i]
                dayCards[i].strokeColor = getColor(if (isSelected) R.color.primary else R.color.divider)
                dayCards[i].setCardBackgroundColor(getColor(if (isSelected) R.color.primary_light else R.color.surface))
                dayTexts[i].setTextColor(getColor(if (isSelected) R.color.primary else R.color.text_primary))
                dayTexts[i].setTypeface(null, if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
        }

        // 初始化显示
        updateSelectionDisplay()

        // 设置点击事件
        for (i in dayCards.indices) {
            dayCards[i].setOnClickListener {
                currentSelected[i] = !currentSelected[i]
                updateSelectionDisplay()
            }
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

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnConfirm.setOnClickListener {
            selectedDays = currentSelected.mapIndexed { index, selected ->
                if (selected) index else null
            }.filterNotNull().toSet()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun saveRule(dialogBinding: DialogEditTaskRuleBinding, existingRule: TaskRuleEntity?): Boolean {
        val label = dialogBinding.editLabel.text.toString()
        if (label.isBlank()) {
            UiNotifier.warning(findViewById(android.R.id.content), "请输入闹钟名称")
            return false
        }

        if (selectedRoleIndex < 0 || selectedRoleIndex >= roles.size) {
            UiNotifier.warning(findViewById(android.R.id.content), "请选择关联角色")
            return false
        }

        val selectedRole = roles[selectedRoleIndex]
        val isRecurring = currentRepeatType != RepeatType.ONCE
        val timeStr = String.format("%02d:%02d", hour, minute)

        // Build trigger config
        val triggerConfig: String
        val triggerType = TriggerType.SPECIFIC_TIME

        when (currentRepeatType) {
            RepeatType.ONCE -> {
                triggerConfig = gson.toJson(mapOf("times" to listOf(timeStr)))
            }
            RepeatType.DAILY -> {
                triggerConfig = gson.toJson(mapOf("times" to listOf(timeStr)))
            }
            RepeatType.WEEKDAY -> {
                triggerConfig = gson.toJson(mapOf(
                    "times" to listOf(timeStr),
                    "days" to listOf(1, 2, 3, 4, 5)
                ))
            }
            RepeatType.WEEKEND -> {
                triggerConfig = gson.toJson(mapOf(
                    "times" to listOf(timeStr),
                    "days" to listOf(0, 6)
                ))
            }
            RepeatType.CUSTOM -> {
                if (selectedDays.isEmpty()) {
                    UiNotifier.warning(findViewById(android.R.id.content), "请选择至少一天")
                    return false
                }
                triggerConfig = gson.toJson(mapOf(
                    "times" to listOf(timeStr),
                    "days" to selectedDays.toList()
                ))
            }
        }

        // Build action config
        val promptTemplate = dialogBinding.editPromptTemplate.text.toString().ifBlank {
            "请执行「$label」任务"
        }
        val actionConfig = gson.toJson(mapOf("promptTemplate" to promptTemplate))

        val config = TaskRuleConfig(
            roleId = selectedRole.id,
            name = label,
            description = "",
            triggerType = triggerType,
            triggerConfig = triggerConfig,
            actionType = ActionType.LLM_QUERY,
            actionConfig = actionConfig,
            isRecurring = isRecurring
        )

        lifecycleScope.launch {
            val rule = if (existingRule != null) {
                taskRuleManager.updateRule(existingRule.id, config)
            } else {
                taskRuleManager.createRule(config)
            }

            if (rule != null) {
                val nextTrigger = taskScheduler.calculateNextTriggerTime(rule)
                if (nextTrigger != null && rule.isEnabled) {
                    taskScheduler.scheduleOneTime(rule, nextTrigger)
                    taskRuleManager.updateTriggerTimes(rule.id, rule.lastTriggeredAt ?: 0, nextTrigger)
                }
                UiNotifier.success(this@TaskRuleListActivity.findViewById(android.R.id.content), "闹钟已保存")
            }
        }
        return true
    }

    private fun toggleRuleEnabled(rule: TaskRuleEntity, enabled: Boolean) {
        lifecycleScope.launch {
            taskRuleManager.setRuleEnabled(rule.id, enabled)
            if (enabled) {
                val updatedRule = taskRuleManager.getRuleById(rule.id)
                if (updatedRule != null) {
                    val nextTrigger = taskScheduler.calculateNextTriggerTime(updatedRule)
                    if (nextTrigger != null) {
                        taskScheduler.scheduleOneTime(updatedRule, nextTrigger)
                        taskRuleManager.updateTriggerTimes(rule.id, rule.lastTriggeredAt ?: 0, nextTrigger)
                    }
                }
            } else {
                taskScheduler.cancelSchedule(rule.id)
            }
        }
    }

    private fun confirmExecuteRule(rule: TaskRuleEntity) {
        val options = arrayOf("立即执行", "取消")
        ModernDialogHelper.showListDialog(this, "手动执行任务", options, -1) { index ->
            if (index == 0) {
                executeRuleManually(rule)
            }
        }
    }

    private fun showDeleteConfirmDialog(rule: TaskRuleEntity) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除任务",
            message = "确定要删除「${rule.name}」吗？\n删除后将无法恢复。",
            confirmText = "删除",
            cancelText = "取消"
        ) {
            deleteRule(rule)
        }
    }

    private fun deleteRule(rule: TaskRuleEntity) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                taskRuleManager.deleteRule(rule.id)
            }
            taskScheduler.cancelSchedule(rule.id)
            UiNotifier.success(this@TaskRuleListActivity.findViewById(android.R.id.content), "任务已删除")
        }
    }

    private fun executeRuleManually(rule: TaskRuleEntity) {
        lifecycleScope.launch {
            UiNotifier.info(this@TaskRuleListActivity.findViewById(android.R.id.content), "正在执行任务...")
            when (val result = taskRuleManager.executeTask(rule)) {
                is TaskResult.Success -> {
                    UiNotifier.success(this@TaskRuleListActivity.findViewById(android.R.id.content), "任务执行成功")
                    val nextTrigger = taskScheduler.calculateNextTriggerTime(rule)
                    taskRuleManager.updateTriggerTimes(rule.id, System.currentTimeMillis(), nextTrigger)

                    // 如果是"只响一次"的任务，执行成功后自动禁用
                    if (!rule.isRecurring) {
                        taskRuleManager.setRuleEnabled(rule.id, false)
                        UiNotifier.info(this@TaskRuleListActivity.findViewById(android.R.id.content), "一次性任务已完成，已自动关闭")
                    }
                }
                is TaskResult.Failure -> {
                    taskRuleManager.recordFailure(rule.id, result.error)
                    UiNotifier.error(this@TaskRuleListActivity.findViewById(android.R.id.content), "任务执行失败: ${result.error}")
                }
            }
        }
    }
}