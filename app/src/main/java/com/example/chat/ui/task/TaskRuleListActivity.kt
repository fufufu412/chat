package com.example.chat.ui.task

import android.app.TimePickerDialog
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.task.TaskRuleConfig
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.databinding.ActivityTaskRuleBinding
import com.example.chat.databinding.DialogEditTaskRuleBinding
import com.example.chat.infra.scheduler.TaskScheduler
import com.example.chat.infra.storage.TriggerType
import com.example.chat.infra.storage.ActionType
import com.example.chat.infra.storage.TaskRuleEntity
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale
import kotlinx.coroutines.withContext
import java.util.Calendar
import javax.inject.Inject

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
    private var selectedTimes: MutableList<String> = mutableListOf()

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
            onEnabledChanged = { rule, enabled -> toggleRuleEnabled(rule, enabled) }
        )

        binding.recyclerTaskRules.layoutManager = LinearLayoutManager(this)
        binding.recyclerTaskRules.adapter = adapter

        // Swipe to delete
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ) = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                val item = adapter.currentList[position]
                deleteRuleWithUndo(item.rule, position)
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(binding.recyclerTaskRules)

        binding.fabAddTask.setOnClickListener {
            showCreateRuleDialog()
        }
    }

    private fun loadRoles() {
        lifecycleScope.launch {
            roles = roleManager.listRoles()
        }
    }

    private fun observeRules() {
        lifecycleScope.launch {
            taskRuleManager.getAllRules().collectLatest { rules ->
                // Load roles for each rule to get avatar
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
        showEditRuleDialog(null)
    }

    private fun showEditRuleDialog(existingRule: TaskRuleEntity?) {
        val dialogBinding = DialogEditTaskRuleBinding.inflate(layoutInflater)
        selectedTimes.clear()

        // Setup role spinner
        val roleNames = roles.map { it.name }
        val roleAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roleNames)
        dialogBinding.spinnerRole.adapter = roleAdapter

        // Pre-fill if editing
        if (existingRule != null) {
            dialogBinding.editTaskName.setText(existingRule.name)
            dialogBinding.editTaskDescription.setText(existingRule.description)

            // Select role
            val roleIndex = roles.indexOfFirst { it.id == existingRule.roleId }
            if (roleIndex >= 0) {
                dialogBinding.spinnerRole.setSelection(roleIndex)
            }

            // Parse trigger config
            when (existingRule.triggerType) {
                TriggerType.INTERVAL.name -> {
                    dialogBinding.radioInterval.isChecked = true
                    try {
                        val config = gson.fromJson(existingRule.triggerConfig, Map::class.java)
                        val minutes = (config["intervalMinutes"] as? Number)?.toInt() ?: 60
                        dialogBinding.editIntervalMinutes.setText((minutes / 60).toString())
                    } catch (e: Exception) {
                        dialogBinding.editIntervalMinutes.setText("1")
                    }
                }
                TriggerType.SPECIFIC_TIME.name -> {
                    dialogBinding.radioSpecificTime.isChecked = true
                    try {
                        val config = gson.fromJson(existingRule.triggerConfig, Map::class.java)
                        @Suppress("UNCHECKED_CAST")
                        val times = config["times"] as? List<String> ?: emptyList()
                        selectedTimes.addAll(times)
                    } catch (e: Exception) {
                        // Ignore
                    }
                }
                TriggerType.CRON.name -> {
                    dialogBinding.radioCron.isChecked = true
                    try {
                        val config = gson.fromJson(existingRule.triggerConfig, Map::class.java)
                        dialogBinding.editCronExpression.setText(config["expression"] as? String ?: "")
                    } catch (e: Exception) {
                        // Ignore
                    }
                }
            }

            // Parse action config
            try {
                val config = gson.fromJson(existingRule.actionConfig, Map::class.java)
                dialogBinding.editPromptTemplate.setText(config["promptTemplate"] as? String ?: "")
                @Suppress("UNCHECKED_CAST")
                val variables = config["variables"] as? Map<String, String> ?: emptyMap()
                dialogBinding.editCityVariable.setText(variables["city"] ?: "")
            } catch (e: Exception) {
                // Ignore
            }
        } else {
            dialogBinding.editPromptTemplate.setText("请查询{{city}}现在的天气情况，包括温度、湿度等信息。")
        }

        // Trigger type radio group listeners
        dialogBinding.radioGroupTrigger.setOnCheckedChangeListener { _, checkedId ->
            dialogBinding.layoutIntervalConfig.visibility =
                if (checkedId == R.id.radioInterval) View.VISIBLE else View.GONE
            dialogBinding.layoutSpecificTimeConfig.visibility =
                if (checkedId == R.id.radioSpecificTime) View.VISIBLE else View.GONE
            dialogBinding.editCronExpression.visibility =
                if (checkedId == R.id.radioCron) View.VISIBLE else View.GONE
        }

        // Add time button
        dialogBinding.btnAddTime.setOnClickListener {
            showTimePicker { time ->
                selectedTimes.add(time)
                updateTimeListView(dialogBinding)
            }
        }

        val title = if (existingRule != null) "编辑任务" else "创建任务"

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle(title)
            .setView(dialogBinding.root)
            .setPositiveButton("保存") { _, _ ->
                val name = dialogBinding.editTaskName.text.toString()
                val description = dialogBinding.editTaskDescription.text.toString()
                val selectedRoleIndex = dialogBinding.spinnerRole.selectedItemPosition

                if (name.isBlank()) {
                    Toast.makeText(this, "请输入任务名称", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                if (selectedRoleIndex < 0 || selectedRoleIndex >= roles.size) {
                    Toast.makeText(this, "请选择关联角色", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val selectedRole = roles[selectedRoleIndex]

                // Build trigger config
                val triggerType = when {
                    dialogBinding.radioInterval.isChecked -> TriggerType.INTERVAL
                    dialogBinding.radioSpecificTime.isChecked -> TriggerType.SPECIFIC_TIME
                    dialogBinding.radioCron.isChecked -> TriggerType.CRON
                    else -> TriggerType.INTERVAL
                }

                val triggerConfig = when (triggerType) {
                    TriggerType.INTERVAL -> {
                        val hours = dialogBinding.editIntervalMinutes.text.toString().toIntOrNull() ?: 1
                        gson.toJson(mapOf("intervalMinutes" to hours * 60))
                    }
                    TriggerType.SPECIFIC_TIME -> {
                        gson.toJson(mapOf("times" to selectedTimes))
                    }
                    TriggerType.CRON -> {
                        gson.toJson(mapOf("expression" to dialogBinding.editCronExpression.text.toString()))
                    }
                }

                // Build action config
                val promptTemplate = dialogBinding.editPromptTemplate.text.toString()
                val city = dialogBinding.editCityVariable.text.toString()
                val actionConfig = gson.toJson(
                    mapOf(
                        "promptTemplate" to promptTemplate,
                        "variables" to mapOf("city" to city)
                    )
                )

                val config = TaskRuleConfig(
                    roleId = selectedRole.id,
                    name = name,
                    description = description,
                    triggerType = triggerType,
                    triggerConfig = triggerConfig,
                    actionType = ActionType.LLM_QUERY,
                    actionConfig = actionConfig
                )

                lifecycleScope.launch {
                    val rule = if (existingRule != null) {
                        taskRuleManager.updateRule(existingRule.id, config)
                    } else {
                        taskRuleManager.createRule(config)
                    }

                    if (rule != null) {
                        // Schedule the task
                        val nextTrigger = taskScheduler.calculateNextTriggerTime(rule)
                        if (nextTrigger != null && rule.isEnabled) {
                            taskScheduler.scheduleOneTime(rule, nextTrigger)
                            taskRuleManager.updateTriggerTimes(rule.id, rule.lastTriggeredAt ?: 0, nextTrigger)
                        }
                        Toast.makeText(this@TaskRuleListActivity, "任务已保存", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showTimePicker(onTimeSelected: (String) -> Unit) {
        val calendar = Calendar.getInstance()
        TimePickerDialog(
            this,
            { _, hourOfDay, minute ->
                val time = String.format(Locale.getDefault(), "%02d:%02d", hourOfDay, minute)
                onTimeSelected(time)
            },
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            true
        ).show()
    }

    private fun updateTimeListView(dialogBinding: DialogEditTaskRuleBinding) {
        dialogBinding.layoutTimeList.removeAllViews()
        for (time in selectedTimes) {
            val chip = com.google.android.material.chip.Chip(this).apply {
                text = time
                isCloseIconVisible = true
                setOnCloseIconClickListener {
                    selectedTimes.remove(time)
                    updateTimeListView(dialogBinding)
                }
            }
            dialogBinding.layoutTimeList.addView(chip)
        }
    }

    private fun toggleRuleEnabled(rule: TaskRuleEntity, enabled: Boolean) {
        lifecycleScope.launch {
            taskRuleManager.setRuleEnabled(rule.id, enabled)

            if (enabled) {
                // Schedule next trigger
                val updatedRule = taskRuleManager.getRuleById(rule.id)
                if (updatedRule != null) {
                    val nextTrigger = taskScheduler.calculateNextTriggerTime(updatedRule)
                    if (nextTrigger != null) {
                        taskScheduler.scheduleOneTime(updatedRule, nextTrigger)
                        taskRuleManager.updateTriggerTimes(rule.id, rule.lastTriggeredAt ?: 0, nextTrigger)
                    }
                }
            } else {
                // Cancel scheduled trigger
                taskScheduler.cancelSchedule(rule.id)
            }
        }
    }

    private fun deleteRuleWithUndo(rule: TaskRuleEntity, position: Int) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                // Delete from database
                taskRuleManager.deleteRule(rule.id)
            }

            // Cancel scheduled alarm
            taskScheduler.cancelSchedule(rule.id)

            Snackbar.make(binding.root, "任务已删除", Snackbar.LENGTH_LONG)
                .setAction("撤销") {
                    lifecycleScope.launch {
                        // Re-create the rule
                        val newRule = taskRuleManager.createRule(
                            TaskRuleConfig(
                                roleId = rule.roleId,
                                name = rule.name,
                                description = rule.description,
                                triggerType = TriggerType.valueOf(rule.triggerType),
                                triggerConfig = rule.triggerConfig,
                                actionType = ActionType.valueOf(rule.actionType),
                                actionConfig = rule.actionConfig
                            )
                        )

                        if (newRule.isEnabled) {
                            val nextTrigger = taskScheduler.calculateNextTriggerTime(newRule)
                            if (nextTrigger != null) {
                                taskScheduler.scheduleOneTime(newRule, nextTrigger)
                            }
                        }
                    }
                }
                .show()
        }
    }
}
