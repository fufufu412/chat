package com.example.chat.ui.settings.token

import android.animation.ValueAnimator
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.R
import com.example.chat.databinding.ActivityTokenUsageBinding
import com.example.chat.infra.storage.DailyTokenUsage
import com.example.chat.infra.storage.HourlyTokenUsage
import com.example.chat.infra.storage.TokenCategorySummary
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class TokenUsageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTokenUsageBinding

    @Inject
    lateinit var tokenUsageDao: TokenUsageDao

    private val numberFormat = NumberFormat.getNumberInstance(Locale.getDefault())

    /** 当前选中的时间范围 */
    private enum class TimeRange {
        TODAY, DAYS_7, DAYS_30, ALL
    }

    private var currentTimeRange = TimeRange.TODAY
    private val filterButtons = mutableListOf<TextView>()

    /** 当前数据观察协程 Job，切换 tab 时取消旧 Job 避免数据混乱 */
    private var observeJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTokenUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupFilterButtons()
        setupListeners()
        observeData()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "Token 用量统计"
        }
    }

    private fun setupFilterButtons() {
        filterButtons.clear()
        filterButtons.add(binding.btnFilterToday)
        filterButtons.add(binding.btnFilter7Days)
        filterButtons.add(binding.btnFilter30Days)
        filterButtons.add(binding.btnFilterAll)

        filterButtons.forEach { btn ->
            btn.setOnClickListener {
                updateFilterSelection(filterButtons.indexOf(btn))
            }
        }
    }

    private fun updateFilterSelection(selectedIndex: Int) {
        currentTimeRange = TimeRange.entries[selectedIndex]

        filterButtons.forEachIndexed { index, btn ->
            if (index == selectedIndex) {
                btn.setBackgroundResource(R.drawable.token_filter_btn_bg_selected)
                btn.setTextColor(ContextCompat.getColor(this, R.color.white))
            } else {
                btn.setBackgroundResource(R.drawable.token_filter_btn_bg)
                btn.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }

        // 重新加载数据
        observeData()
    }

    private fun setupListeners() {
        binding.btnClearTokenUsage.setOnClickListener {
            ModernDialogHelper.showConfirmDialog(
                context = this,
                title = "清除统计数据",
                message = "确定要清除所有 Token 用量统计数据吗？此操作不可撤销。"
            ) {
                lifecycleScope.launch {
                    tokenUsageDao.deleteAll()
                }
            }
        }
    }

    /**
     * 获取时间范围的起止时间戳
     * @return Pair<startTime, endTime>，endTime 为当前时间
     */
    private fun getTimeRange(): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val endTime = now

        val startTime = when (currentTimeRange) {
            TimeRange.TODAY -> {
                Calendar.getInstance().apply {
                    timeInMillis = now
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
            TimeRange.DAYS_7 -> {
                now - 7 * 24 * 60 * 60 * 1000L
            }
            TimeRange.DAYS_30 -> {
                now - 30 * 24 * 60 * 60 * 1000L
            }
            TimeRange.ALL -> {
                0L // 从头开始
            }
        }

        return Pair(startTime, endTime)
    }

    private fun observeData() {
        observeJob?.cancel()
        val (startTime, endTime) = getTimeRange()

        observeJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (currentTimeRange == TimeRange.TODAY) {
                    combine(
                        tokenUsageDao.observeTokensInRange(startTime, endTime),
                        tokenUsageDao.observeCallCountInRange(startTime, endTime),
                        tokenUsageDao.observeUsageByCategoryInRange(startTime, endTime),
                        tokenUsageDao.observeHourlyUsageInRange(startTime, endTime)
                    ) { totalTokens, totalCalls, categories, hourlyUsage ->
                        TokenUsageState(
                            totalTokens = totalTokens,
                            totalCalls = totalCalls,
                            categories = categories,
                            dailyUsage = emptyList(),
                            hourlyUsage = hourlyUsage
                        )
                    }.collect { state -> updateUI(state) }
                } else {
                    combine(
                        tokenUsageDao.observeTokensInRange(startTime, endTime),
                        tokenUsageDao.observeCallCountInRange(startTime, endTime),
                        tokenUsageDao.observeUsageByCategoryInRange(startTime, endTime),
                        getDailyUsageFlow(startTime, endTime)
                    ) { totalTokens, totalCalls, categories, dailyUsage ->
                        TokenUsageState(
                            totalTokens = totalTokens,
                            totalCalls = totalCalls,
                            categories = categories,
                            dailyUsage = dailyUsage,
                            hourlyUsage = emptyList()
                        )
                    }.collect { state -> updateUI(state) }
                }
            }
        }
    }

    /**
     * 根据时间范围获取每日用量数据
     */
    private fun getDailyUsageFlow(startTime: Long, endTime: Long): Flow<List<DailyTokenUsage>> {
        return if (startTime > 0) {
            tokenUsageDao.observeDailyUsageInRange(startTime, endTime)
        } else {
            // 全部数据：取最近 30 天
            val thirtyDaysAgo = endTime - 30 * 24 * 60 * 60 * 1000L
            tokenUsageDao.observeDailyUsageInRange(thirtyDaysAgo, endTime)
        }
    }

    private data class TokenUsageState(
        val totalTokens: Long,
        val totalCalls: Int,
        val categories: List<TokenCategorySummary>,
        val dailyUsage: List<DailyTokenUsage>,
        val hourlyUsage: List<HourlyTokenUsage>
    )

    private fun updateUI(state: TokenUsageState) {
        // 更新汇总数据
        binding.textTotalTokens.text = numberFormat.format(state.totalTokens)
        binding.textTotalCalls.text = "${numberFormat.format(state.totalCalls)}次"

        val avgTokens = if (state.totalCalls > 0) state.totalTokens / state.totalCalls else 0L
        binding.textAverageTokens.text = "平均每次调用: ${numberFormat.format(avgTokens)} tokens"

        if (state.totalTokens == 0L) {
            binding.textEmptyState.visibility = View.VISIBLE
            binding.layoutCategories.visibility = View.GONE
            binding.layoutChartCard.visibility = View.GONE
            binding.btnClearTokenUsage.visibility = View.GONE
            binding.textCategoryTitle.visibility = View.GONE
            // Planner-First 架构：无 orchestrator/subAgent 双层之分，隐藏旧区块
            binding.layoutOrchestratorSection.visibility = View.GONE
            binding.layoutSubAgentSection.visibility = View.GONE
            return
        }

        binding.textEmptyState.visibility = View.GONE
        binding.layoutCategories.visibility = View.VISIBLE
        binding.btnClearTokenUsage.visibility = View.VISIBLE
        binding.textCategoryTitle.visibility = View.VISIBLE
        // Planner-First 架构：单循环，无需展示 orchestrator / subAgent 拆分
        binding.layoutOrchestratorSection.visibility = View.GONE
        binding.layoutSubAgentSection.visibility = View.GONE

        // 更新折线图
        val isHourly = currentTimeRange == TimeRange.TODAY
        val hasData = if (isHourly) state.hourlyUsage.isNotEmpty() else state.dailyUsage.isNotEmpty()
        if (hasData) {
            binding.layoutChartCard.visibility = View.VISIBLE
            if (isHourly) {
                binding.lineChartView.setHourlyData(state.hourlyUsage)
                binding.textDataCount.text = "${state.hourlyUsage.size} 小时数据"
            } else {
                binding.lineChartView.data = state.dailyUsage
                binding.textDataCount.text = "${state.dailyUsage.size} 天数据"
            }
            binding.textChartTitle.text = getTimeRangeTitle()
        } else {
            binding.layoutChartCard.visibility = View.GONE
        }

        renderCategories(state.categories)
    }

    private fun getTimeRangeTitle(): String {
        return when (currentTimeRange) {
            TimeRange.TODAY -> "今日趋势"
            TimeRange.DAYS_7 -> "近7天趋势"
            TimeRange.DAYS_30 -> "近30天趋势"
            TimeRange.ALL -> "近期趋势"
        }
    }

    private fun renderCategories(categories: List<TokenCategorySummary>) {
        val container = binding.layoutCategories
        container.removeAllViews()

        val categoryTotal = categories.sumOf { it.total }

        // Planner-First 架构：callerTag 即类别，按新架构标签映射显示名
        val categoryNames = mapOf(
            "planner" to "Planner 引擎（单循环）",
            "memory_agent" to "记忆抽取",
            "image_prompt_enhancer" to "图片提示词增强",
            "emotion_analyzer" to "用户情绪分析",
            "bot_emotion_analyzer" to "Bot 情绪分析",
            "summarizer" to "摘要器",
            "compressor" to "上下文压缩"
        )

        categories.forEach { summary ->
            val displayName = categoryNames[summary.category] ?: summary.category
            val percentage = if (categoryTotal > 0) (summary.total * 100 / categoryTotal).toInt() else 0
            addCategoryRow(container, displayName, summary.total, summary.prompt, summary.completion, summary.callCount, percentage)
        }
    }

    private fun addCategoryRow(
        container: LinearLayout,
        name: String,
        tokens: Long,
        promptTokens: Long,
        completionTokens: Long,
        callCount: Int,
        percentage: Int
    ) {
        val row = layoutInflater.inflate(R.layout.item_token_usage_row, container, false)

        row.findViewById<TextView>(R.id.textCategoryName).text = name
        row.findViewById<TextView>(R.id.textTokenCount).text =
            "${numberFormat.format(tokens)} ($percentage%)"
        row.findViewById<TextView>(R.id.textCallCount).text = "${callCount}次调用"
        row.findViewById<TextView>(R.id.textPromptCompletion).text =
            "输入:${numberFormat.format(promptTokens)} 输出:${numberFormat.format(completionTokens)}"

        val progressBar = row.findViewById<ProgressBar>(R.id.progressCategory)
        // max 放大到 1000，动画目标同步 ×10，使小百分比也能平滑过渡，避免整数量化卡顿
        progressBar.max = 1000
        progressBar.progress = 0

        // 动画：所有进度条同步从0增长到目标值，同时结束
        // 使用 ValueAnimator.ofFloat + listener 计算 progress，便于未来扩展插值器
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600L
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                progressBar.progress = (percentage * 10 * fraction).toInt()
            }
            start()
        }

        container.addView(row)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}