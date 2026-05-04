package com.example.chat.ui.calendar

import android.os.Bundle
import android.view.MenuItem
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.ActivityAiDailyItineraryBinding
import com.example.chat.infra.scheduler.AIAgentItineraryGenerator
import com.example.chat.infra.scheduler.DailyItineraryScheduler
import com.example.chat.infra.scheduler.EventEngine
import com.example.chat.infra.scheduler.ItineraryDao
import com.example.chat.infra.scheduler.ItineraryEntity
import com.example.chat.infra.scheduler.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.storage.PreferencesStorage
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject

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

    /** AI行程专用的roleId，使用特殊前缀与用户行程分离 */
    private val aiRoleId: String?
        get() = currentRoleId?.let { "AI_AGENT:$it" }

    private val adapter = AIDailyItineraryAdapter(
        onEditClick = { item -> showEditItemDialog(item) },
        onDeleteClick = { item -> showDeleteConfirmDialog(item) }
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
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "AI今日行程"
    }

    private fun setupRecyclerView() {
        binding.recyclerItinerary.layoutManager = LinearLayoutManager(this)
        binding.recyclerItinerary.adapter = adapter
    }

    private fun setupFab() {
        binding.fabAdd.setOnClickListener {
            showAddItemDialog()
        }

        binding.fabGenerate.setOnClickListener {
            generateItinerary()
        }
    }

    private fun setupDateNavigation() {
        updateDateDisplay()

        binding.btnPrevDay.setOnClickListener {
            currentDate = currentDate.minusDays(1)
            updateDateDisplay()
            loadItinerary()
        }

        binding.btnNextDay.setOnClickListener {
            currentDate = currentDate.plusDays(1)
            updateDateDisplay()
            loadItinerary()
        }

        binding.btnToday.setOnClickListener {
            currentDate = LocalDate.now()
            updateDateDisplay()
            loadItinerary()
        }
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
        binding.textDate.text = currentDate.format(DateTimeFormatter.ofPattern("yyyy年MM月dd日"))
        binding.textDateLabel.text = if (currentDate == LocalDate.now()) "今天" else ""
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
        binding.btnRoleSelect.text = role?.name ?: "选择角色"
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

        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_schedule_item, null)
        val editActivity = dialogView.findViewById<TextInputEditText>(R.id.editActivity)
        val editTime = dialogView.findViewById<TextInputEditText>(R.id.editTime)
        val editLocation = dialogView.findViewById<TextInputEditText>(R.id.editLocation)
        val checkNeedPhoto = dialogView.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.checkNeedPhoto)

        // 默认时间设置为当前时间
        val defaultTime = if (currentDate == LocalDate.now()) {
            LocalDateTime.now().plusHours(1).format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            "09:00"
        }
        editTime.setText(defaultTime)

        AlertDialog.Builder(this)
            .setTitle("添加行程")
            .setView(dialogView)
            .setPositiveButton("添加") { _, _ ->
                val activity = editActivity.text?.toString()?.trim()
                val timeStr = editTime.text?.toString()?.trim()
                val location = editLocation.text?.toString()?.trim()
                val needPhoto = checkNeedPhoto.isChecked

                if (activity.isNullOrBlank()) {
                    Toast.makeText(this, "请输入活动内容", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                if (timeStr.isNullOrBlank()) {
                    Toast.makeText(this, "请输入时间", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                addScheduleItem(roleId, activity, timeStr, location, needPhoto)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditItemDialog(item: ScheduleItem) {
        val roleId = currentRoleId ?: return

        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_schedule_item, null)
        val editActivity = dialogView.findViewById<TextInputEditText>(R.id.editActivity)
        val editTime = dialogView.findViewById<TextInputEditText>(R.id.editTime)
        val editLocation = dialogView.findViewById<TextInputEditText>(R.id.editLocation)
        val checkNeedPhoto = dialogView.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.checkNeedPhoto)

        // 填充现有数据
        editActivity.setText(item.activity)
        editTime.setText(item.datetime.format(DateTimeFormatter.ofPattern("HH:mm")))
        editLocation.setText(item.location ?: "")
        checkNeedPhoto.isChecked = item.needPhoto

        AlertDialog.Builder(this)
            .setTitle("编辑行程")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val activity = editActivity.text?.toString()?.trim()
                val timeStr = editTime.text?.toString()?.trim()
                val location = editLocation.text?.toString()?.trim()
                val needPhoto = checkNeedPhoto.isChecked

                if (activity.isNullOrBlank()) {
                    Toast.makeText(this, "请输入活动内容", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                if (timeStr.isNullOrBlank()) {
                    Toast.makeText(this, "请输入时间", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                updateScheduleItem(item, activity, timeStr, location, needPhoto)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDeleteConfirmDialog(item: ScheduleItem) {
        AlertDialog.Builder(this)
            .setTitle("删除行程")
            .setMessage("确定要删除「${item.activity}」吗？")
            .setPositiveButton("删除") { _, _ ->
                deleteScheduleItem(item)
            }
            .setNegativeButton("取消", null)
            .show()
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

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}

/**
 * AI每日行程列表适配器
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

    class ViewHolder(itemView: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(itemView) {
        val textTime: android.widget.TextView = itemView.findViewById(R.id.textTime)
        val textActivity: android.widget.TextView = itemView.findViewById(R.id.textActivity)
        val locationContainer: android.view.View = itemView.findViewById(R.id.locationContainer)
        val textLocation: android.widget.TextView = itemView.findViewById(R.id.textLocation)
        val iconPhoto: android.widget.ImageView = itemView.findViewById(R.id.iconPhoto)
        val btnEdit: android.widget.ImageButton = itemView.findViewById(R.id.btnEdit)
        val btnDelete: android.widget.ImageButton = itemView.findViewById(R.id.btnDelete)
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
        val view = android.view.LayoutInflater.from(parent.context)
            .inflate(R.layout.item_ai_daily_itinerary, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)

        holder.textTime.text = item.datetime.format(DateTimeFormatter.ofPattern("HH:mm"))
        holder.textActivity.text = item.activity
        holder.locationContainer.visibility = if (item.location.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
        holder.textLocation.text = item.location ?: ""
        holder.iconPhoto.visibility = if (item.needPhoto) android.view.View.VISIBLE else android.view.View.GONE

        holder.btnEdit.setOnClickListener { onEditClick(item) }
        holder.btnDelete.setOnClickListener { onDeleteClick(item) }
    }
}