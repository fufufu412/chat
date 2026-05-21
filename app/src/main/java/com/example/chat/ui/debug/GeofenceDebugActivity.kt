package com.example.chat.ui.debug

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityGeofenceDebugBinding
import com.example.chat.infra.scheduler.executor.ItineraryTaskExecutor
import com.example.chat.infra.scheduler.trigger.FenceTriggerInfo
import com.example.chat.infra.scheduler.trigger.LocationTriggerHandler
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 地理围栏调试界面
 * 用于测试位置触发功能
 */
@AndroidEntryPoint
class GeofenceDebugActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "GeofenceDebug"
    }

    @Inject
    lateinit var locationTriggerHandler: LocationTriggerHandler

    @Inject
    lateinit var itineraryTaskExecutor: ItineraryTaskExecutor

    private lateinit var binding: ActivityGeofenceDebugBinding
    private lateinit var adapter: FenceInfoAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGeofenceDebugBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupList()
        setupButtons()
        loadFences()
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }
    }

    private fun setupList() {
        adapter = FenceInfoAdapter()
        binding.recyclerFences.layoutManager = LinearLayoutManager(this)
        binding.recyclerFences.adapter = adapter
    }

    private fun setupButtons() {
        binding.btnRefresh.setOnClickListener {
            loadFences()
        }

        binding.btnTestTrigger.setOnClickListener {
            testSelectedFence()
        }
    }

    private fun loadFences() {
        // 获取所有注册的围栏信息
        val fences = locationTriggerHandler.getAllFences()
        adapter.setData(fences)

        binding.textFenceCount.text = "已注册围栏: ${fences.size} 个"

        if (fences.isEmpty()) {
            Toast.makeText(this, "暂无已注册的围栏", Toast.LENGTH_SHORT).show()
        }
    }

    private fun testSelectedFence() {
        val selectedInfo = adapter.getSelectedInfo()
        if (selectedInfo == null) {
            Toast.makeText(this, "请先选择一个围栏", Toast.LENGTH_SHORT).show()
            return
        }

        Log.i(TAG, "Manual trigger: ${selectedInfo.customId}")
        Toast.makeText(this, "触发: ${selectedInfo.taskId}", Toast.LENGTH_SHORT).show()

        try {
            itineraryTaskExecutor.execute(
                this,
                selectedInfo.taskId,
                selectedInfo.itineraryDate,
                selectedInfo.roleId
            )
            Log.d(TAG, "Task execution started")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute task: ${e.message}", e)
            Toast.makeText(this, "执行失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * 围栏信息适配器
 */
class FenceInfoAdapter : RecyclerView.Adapter<FenceInfoAdapter.ViewHolder>() {

    private var items: List<FenceTriggerInfo> = emptyList()
    private var selectedPosition = -1

    fun setData(newItems: List<FenceTriggerInfo>) {
        items = newItems
        selectedPosition = -1
        notifyDataSetChanged()
    }

    fun getSelectedInfo(): FenceTriggerInfo? {
        return if (selectedPosition >= 0 && selectedPosition < items.size) {
            items[selectedPosition]
        } else {
            null
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_fence_info, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val info = items[position]
        holder.bind(info, position == selectedPosition)
        holder.itemView.setOnClickListener {
            selectedPosition = if (selectedPosition == position) -1 else position
            notifyDataSetChanged()
        }
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val textTriggerId: TextView = view.findViewById(R.id.textTriggerId)
        private val textTaskId: TextView = view.findViewById(R.id.textTaskId)
        private val textDate: TextView = view.findViewById(R.id.textDate)
        private val textRoleId: TextView = view.findViewById(R.id.textRoleId)

        fun bind(info: FenceTriggerInfo, selected: Boolean) {
            textTriggerId.text = "触发器: ${info.triggerId.take(8)}..."
            textTaskId.text = "任务: ${info.taskId.take(20)}${if (info.taskId.length > 20) "..." else ""}"
            textDate.text = "日期: ${info.itineraryDate.ifEmpty { "无" }}"
            textRoleId.text = "角色: ${info.roleId.ifEmpty { "无" }}"

            itemView.setBackgroundColor(
                if (selected) {
                    itemView.context.getColor(R.color.primary_light)
                } else {
                    itemView.context.getColor(R.color.background)
                }
            )
        }
    }
}
