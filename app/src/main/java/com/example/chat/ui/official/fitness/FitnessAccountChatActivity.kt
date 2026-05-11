package com.example.chat.ui.official.fitness

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityOfficialAccountChatBinding
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class FitnessAccountChatActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOfficialAccountChatBinding
    private lateinit var fitnessDataAdapter: FitnessDataAdapter

    @Inject
    lateinit var fitnessService: FitnessService

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    private var currentData: FitnessData? = null
    private var weeklyStats: WeeklyStats? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOfficialAccountChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val roleName = intent.getStringExtra("role_name") ?: "运动健康"
        binding.textRoleName.text = roleName

        setupViews()
        loadFitnessData()
    }

    private fun setupViews() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        // 隐藏分类列表，直接显示数据
        binding.recyclerCategories.visibility = View.GONE
        binding.recyclerMessages.visibility = View.VISIBLE
    }

    private fun loadFitnessData() {
        binding.loadingContainer.visibility = View.VISIBLE
        binding.recyclerMessages.visibility = View.GONE

        lifecycleScope.launch {
            // 检查权限
            if (!fitnessService.hasActivityRecognitionPermission()) {
                binding.loadingContainer.visibility = View.GONE
                showPermissionRequired()
                return@launch
            }

            // 获取今日数据
            val todayResult = fitnessService.getTodayFitnessData()
            // 获取周统计
            val weeklyResult = fitnessService.getWeeklyStats()

            binding.loadingContainer.visibility = View.GONE
            binding.recyclerMessages.visibility = View.VISIBLE

            todayResult.onSuccess { data ->
                currentData = data
                weeklyResult.onSuccess { stats ->
                    weeklyStats = stats
                }
                setupFitnessRecyclerView(data)
                // 保存预览
                preferencesStorage.latestFitnessPreview = "今日 ${data.steps} 步"
            }.onFailure { error ->
                Toast.makeText(this@FitnessAccountChatActivity, "获取运动数据失败: ${error.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showPermissionRequired() {
        if (!::fitnessDataAdapter.isInitialized) {
            fitnessDataAdapter = FitnessDataAdapter(emptyList())
            binding.recyclerMessages.layoutManager = LinearLayoutManager(this)
            binding.recyclerMessages.adapter = fitnessDataAdapter
        }
        fitnessDataAdapter.updateData(listOf(FitnessItem.PermissionRequired))
    }

    private fun setupFitnessRecyclerView(data: FitnessData) {
        val items = buildFitnessItems(data)

        if (!::fitnessDataAdapter.isInitialized) {
            fitnessDataAdapter = FitnessDataAdapter(items)
            binding.recyclerMessages.layoutManager = LinearLayoutManager(this)
            binding.recyclerMessages.adapter = fitnessDataAdapter
        } else {
            fitnessDataAdapter.updateData(items)
        }
    }

    private fun buildFitnessItems(data: FitnessData): List<FitnessItem> {
        val items = mutableListOf<FitnessItem>()

        // 今日概览
        items.add(FitnessItem.TodayOverview(data))

        // 周统计
        weeklyStats?.let { stats ->
            items.add(FitnessItem.WeeklyStatsItem(stats))
        }

        // 健康提示
        fitnessService.getHealthTips().forEach { tip ->
            items.add(FitnessItem.HealthTipItem(tip))
        }

        return items
    }
}

// 运动数据项类型
sealed class FitnessItem {
    data class TodayOverview(val data: FitnessData) : FitnessItem()
    data class WeeklyStatsItem(val stats: WeeklyStats) : FitnessItem()
    data class HealthTipItem(val tip: HealthTip) : FitnessItem()
    object PermissionRequired : FitnessItem()
}

// 运动数据适配器
class FitnessDataAdapter(private var items: List<FitnessItem>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_TODAY_OVERVIEW = 1
        private const val TYPE_WEEKLY_STATS = 2
        private const val TYPE_HEALTH_TIP = 3
        private const val TYPE_PERMISSION_REQUIRED = 4
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is FitnessItem.TodayOverview -> TYPE_TODAY_OVERVIEW
            is FitnessItem.WeeklyStatsItem -> TYPE_WEEKLY_STATS
            is FitnessItem.HealthTipItem -> TYPE_HEALTH_TIP
            is FitnessItem.PermissionRequired -> TYPE_PERMISSION_REQUIRED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_TODAY_OVERVIEW -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_fitness_overview, parent, false)
                TodayOverviewViewHolder(view)
            }
            TYPE_WEEKLY_STATS -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_fitness_weekly, parent, false)
                WeeklyStatsViewHolder(view)
            }
            TYPE_HEALTH_TIP -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_health_tip, parent, false)
                HealthTipViewHolder(view)
            }
            TYPE_PERMISSION_REQUIRED -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_permission_required, parent, false)
                PermissionRequiredViewHolder(view)
            }
            else -> throw IllegalArgumentException("Unknown view type")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is FitnessItem.TodayOverview -> (holder as TodayOverviewViewHolder).bind(item.data)
            is FitnessItem.WeeklyStatsItem -> (holder as WeeklyStatsViewHolder).bind(item.stats)
            is FitnessItem.HealthTipItem -> (holder as HealthTipViewHolder).bind(item.tip)
            is FitnessItem.PermissionRequired -> { /* 权限提示视图 */ }
        }
    }

    override fun getItemCount(): Int = items.size

    fun updateData(newItems: List<FitnessItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    // 今日概览 ViewHolder
    class TodayOverviewViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textSteps: TextView = itemView.findViewById(R.id.textSteps)
        private val textDistance: TextView = itemView.findViewById(R.id.textDistance)
        private val textCalories: TextView = itemView.findViewById(R.id.textCalories)
        private val textActiveTime: TextView = itemView.findViewById(R.id.textActiveTime)
        private val progressCircle: ProgressBar = itemView.findViewById(R.id.progressCircle)
        private val textStepGoal: TextView = itemView.findViewById(R.id.textStepGoal)
        private val textProgressPercent: TextView = itemView.findViewById(R.id.textProgressPercent)

        fun bind(data: FitnessData) {
            textSteps.text = data.steps.toString()
            textDistance.text = String.format("%.2f", data.distance / 1000)
            textCalories.text = data.calories.toString()
            textActiveTime.text = data.activeMinutes.toString()

            val progress = if (data.stepGoal > 0) {
                ((data.steps.toFloat() / data.stepGoal) * 100).toInt().coerceAtMost(100)
            } else 0

            progressCircle.progress = progress
            textStepGoal.text = "目标 ${data.stepGoal} 步"
            textProgressPercent.text = "完成 $progress%"
        }
    }

    // 周统计 ViewHolder
    class WeeklyStatsViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textTotalSteps: TextView = itemView.findViewById(R.id.textTotalSteps)
        private val textAvgSteps: TextView = itemView.findViewById(R.id.textAvgSteps)

        private val barViewIds = listOf(
            R.id.barMon, R.id.barTue, R.id.barWed, R.id.barThu,
            R.id.barFri, R.id.barSat, R.id.barSun
        )

        private val stepsTextIds = listOf(
            R.id.stepsMon, R.id.stepsTue, R.id.stepsWed, R.id.stepsThu,
            R.id.stepsFri, R.id.stepsSat, R.id.stepsSun
        )

        fun bind(stats: WeeklyStats) {
            // 更新统计摘要
            textTotalSteps.text = stats.totalSteps.toString()
            textAvgSteps.text = stats.averageSteps.toString()

            // 找出最大步数用于计算比例
            val maxSteps = stats.dailySteps.maxOrNull()?.coerceAtLeast(1) ?: 1

            // 更新每天的柱状图高度
            stats.dailySteps.forEachIndexed { index, steps ->
                if (index < barViewIds.size) {
                    val barView = itemView.findViewById<View>(barViewIds[index])
                    val stepsText = itemView.findViewById<TextView>(stepsTextIds[index])

                    // 计算高度比例（最大高度80dp）
                    val heightRatio = steps.toFloat() / maxSteps
                    val maxHeightPx = (80 * itemView.resources.displayMetrics.density).toInt()
                    val heightPx = (heightRatio * maxHeightPx).toInt().coerceAtLeast(4)

                    // 设置柱状图高度
                    barView?.layoutParams?.height = heightPx
                    barView?.requestLayout()

                    // 显示今日步数（周日是今天）
                    if (index == 6) {
                        stepsText?.text = steps.toString()
                        stepsText?.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    // 健康提示 ViewHolder
    class HealthTipViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val imageIcon: ImageView = itemView.findViewById(R.id.imageIcon)
        private val textTitle: TextView = itemView.findViewById(R.id.textTitle)
        private val textContent: TextView = itemView.findViewById(R.id.textContent)

        fun bind(tip: HealthTip) {
            imageIcon.setImageResource(tip.iconRes)
            textTitle.text = tip.title
            textContent.text = tip.content
        }
    }

    // 权限提示 ViewHolder
    class PermissionRequiredViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val btnGrantPermission: TextView = itemView.findViewById(R.id.btnGrantPermission)

        init {
            btnGrantPermission.setOnClickListener {
                // 打开应用设置页面
                try {
                    val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", itemView.context.packageName, null)
                    }
                    itemView.context.startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(itemView.context, "无法打开设置页面", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
