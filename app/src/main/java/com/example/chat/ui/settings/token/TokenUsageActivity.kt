package com.example.chat.ui.settings.token

import android.animation.ValueAnimator
import android.os.Bundle
import android.view.Gravity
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
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.CacheStats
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

/**
 * Token 用量详情页。
 *
 * 支持两种模式：
 * 1. 无 provider 参数：显示所有 provider 的汇总数据（兼容旧入口）
 * 2. 有 provider 参数（从 TokenProviderListActivity 跳转）：仅显示指定 provider 的数据
 */
@AndroidEntryPoint
class TokenUsageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTokenUsageBinding

    @Inject
    lateinit var tokenUsageDao: TokenUsageDao

    private val numberFormat = NumberFormat.getNumberInstance(Locale.getDefault())

    /** 当前查看的 provider，为 null 时显示全部 */
    private var targetProvider: String? = null

    /** 当前选中的时间范围 */
    private enum class TimeRange {
        TODAY, DAYS_7, DAYS_30, ALL
    }

    private var currentTimeRange = TimeRange.TODAY
    private val filterButtons = mutableListOf<TextView>()

    /** 当前数据观察协程 Job，切换 tab 时取消旧 Job 避免数据混乱 */
    private var observeJob: kotlinx.coroutines.Job? = null

    /** 缓存进度条动画，避免数据更新时硬跳 */
    private var cacheProgressAnimator: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTokenUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        targetProvider = intent.getStringExtra(EXTRA_PROVIDER)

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
            title = if (targetProvider != null) {
                "Token 用量 · ${getProviderDisplayName(targetProvider!!)}"
            } else {
                "Token 用量统计"
            }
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

        val provider = targetProvider

        observeJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (provider != null) {
                    // 按 provider 过滤模式
                    observeByProvider(provider, startTime, endTime)
                } else {
                    // 全量模式（兼容旧入口）
                    observeAll(startTime, endTime)
                }
            }
        }
    }

    /**
     * 按 provider 过滤观察数据
     */
    private suspend fun observeByProvider(provider: String, startTime: Long, endTime: Long) {
        if (currentTimeRange == TimeRange.TODAY) {
            combine(
                tokenUsageDao.observeTokensByProviderInRange(provider, startTime, endTime),
                tokenUsageDao.observeCallCountByProviderInRange(provider, startTime, endTime),
                tokenUsageDao.observeUsageByCategoryAndProviderInRange(provider, startTime, endTime),
                tokenUsageDao.observeHourlyUsageByProviderInRange(provider, startTime, endTime),
                tokenUsageDao.observeCacheStatsBySingleProviderInRange(provider, startTime, endTime)
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                TokenUsageState(
                    totalTokens = values[0] as Long,
                    totalCalls = values[1] as Int,
                    categories = values[2] as List<TokenCategorySummary>,
                    dailyUsage = emptyList(),
                    hourlyUsage = values[3] as List<HourlyTokenUsage>,
                    cacheStats = values[4] as CacheStats
                )
            }.collect { state -> updateUI(state) }
        } else {
            combine(
                tokenUsageDao.observeTokensByProviderInRange(provider, startTime, endTime),
                tokenUsageDao.observeCallCountByProviderInRange(provider, startTime, endTime),
                tokenUsageDao.observeUsageByCategoryAndProviderInRange(provider, startTime, endTime),
                getDailyUsageFlow(provider, startTime, endTime),
                tokenUsageDao.observeCacheStatsBySingleProviderInRange(provider, startTime, endTime)
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                TokenUsageState(
                    totalTokens = values[0] as Long,
                    totalCalls = values[1] as Int,
                    categories = values[2] as List<TokenCategorySummary>,
                    dailyUsage = values[3] as List<DailyTokenUsage>,
                    hourlyUsage = emptyList(),
                    cacheStats = values[4] as CacheStats
                )
            }.collect { state -> updateUI(state) }
        }
    }

    /**
     * 全量观察数据（无 provider 过滤，兼容旧入口）
     */
    private suspend fun observeAll(startTime: Long, endTime: Long) {
        if (currentTimeRange == TimeRange.TODAY) {
            combine(
                tokenUsageDao.observeTokensInRange(startTime, endTime),
                tokenUsageDao.observeCallCountInRange(startTime, endTime),
                tokenUsageDao.observeUsageByCategoryInRange(startTime, endTime),
                tokenUsageDao.observeHourlyUsageInRange(startTime, endTime),
                tokenUsageDao.observeCacheStatsInRange(startTime, endTime)
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                TokenUsageState(
                    totalTokens = values[0] as Long,
                    totalCalls = values[1] as Int,
                    categories = values[2] as List<TokenCategorySummary>,
                    dailyUsage = emptyList(),
                    hourlyUsage = values[3] as List<HourlyTokenUsage>,
                    cacheStats = values[4] as CacheStats
                )
            }.collect { state -> updateUI(state) }
        } else {
            combine(
                tokenUsageDao.observeTokensInRange(startTime, endTime),
                tokenUsageDao.observeCallCountInRange(startTime, endTime),
                tokenUsageDao.observeUsageByCategoryInRange(startTime, endTime),
                getDailyUsageFlow(null, startTime, endTime),
                tokenUsageDao.observeCacheStatsInRange(startTime, endTime)
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                TokenUsageState(
                    totalTokens = values[0] as Long,
                    totalCalls = values[1] as Int,
                    categories = values[2] as List<TokenCategorySummary>,
                    dailyUsage = values[3] as List<DailyTokenUsage>,
                    hourlyUsage = emptyList(),
                    cacheStats = values[4] as CacheStats
                )
            }.collect { state -> updateUI(state) }
        }
    }

    /**
     * 根据时间范围获取每日用量数据
     */
    private fun getDailyUsageFlow(provider: String?, startTime: Long, endTime: Long): Flow<List<DailyTokenUsage>> {
        val effectiveStart = if (startTime > 0) startTime else endTime - 30 * 24 * 60 * 60 * 1000L
        return if (provider != null) {
            tokenUsageDao.observeDailyUsageByProviderInRange(provider, effectiveStart, endTime)
        } else {
            tokenUsageDao.observeDailyUsageInRange(effectiveStart, endTime)
        }
    }

    private data class TokenUsageState(
        val totalTokens: Long,
        val totalCalls: Int,
        val categories: List<TokenCategorySummary>,
        val dailyUsage: List<DailyTokenUsage>,
        val hourlyUsage: List<HourlyTokenUsage>,
        val cacheStats: CacheStats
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
            binding.layoutCacheCard.visibility = View.GONE
            binding.btnClearTokenUsage.visibility = View.GONE
            binding.textCategoryTitle.visibility = View.GONE
            return
        }

        binding.textEmptyState.visibility = View.GONE
        binding.layoutCategories.visibility = View.VISIBLE
        binding.btnClearTokenUsage.visibility = View.VISIBLE
        binding.textCategoryTitle.visibility = View.VISIBLE

        // 缓存卡片：只要有过任何 prompt token 就展示（即使全无命中，也告诉用户当前 provider 没上报 cache 字段）
        renderCacheCard(state)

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

    /**
     * 渲染缓存命中率卡片。
     *
     * 设计原则：
     * 1. 缓存命中率为 0 不等于"没数据"——可能是 provider 没上报 cache 字段，要给用户明确提示
     * 2. progressBar 用动画过渡，避免 Room Flow 推送时数字硬跳
     */
    private fun renderCacheCard(state: TokenUsageState) {
        val stats = state.cacheStats
        if (stats.callCount == 0) {
            // 极端兜底：完全没数据时连卡片都隐藏
            binding.layoutCacheCard.visibility = View.GONE
            return
        }
        binding.layoutCacheCard.visibility = View.VISIBLE

        // 大数字：命中率百分比
        val hitPercent = (stats.hitRate * 100).toInt()
        binding.textCacheHitRate.text = "$hitPercent%"

        // 进度条（max=1000，对应 0~100%）
        cacheProgressAnimator?.cancel()
        cacheProgressAnimator = ValueAnimator.ofInt(binding.progressCacheHit.progress, hitPercent * 10).apply {
            duration = 600L
            addUpdateListener { binding.progressCacheHit.progress = it.animatedValue as Int }
            start()
        }

        // 数字细节
        binding.textCacheHitDetail.text = "${numberFormat.format(stats.cachedTokens)} / ${numberFormat.format(stats.promptTokens)} tokens"
        binding.textCacheCallCount.text = "${numberFormat.format(stats.callCount)}次调用"
        binding.textCacheHitTokens.text = numberFormat.format(stats.cachedTokens)
        binding.textCacheCreatedTokens.text = numberFormat.format(stats.cacheCreatedTokens)

        // 按 provider 过滤时隐藏 provider 拆分明细（已经在看单个 provider 了）
        if (targetProvider != null) {
            binding.layoutCacheByProvider.removeAllViews()
        }
    }

    private fun renderCategories(categories: List<TokenCategorySummary>) {
        val container = binding.layoutCategories
        container.removeAllViews()

        val categoryTotal = categories.sumOf { it.total }

        // Planner-First 架构：callerTag 即类别，按新架构标签映射显示名
        val categoryNames = mapOf(
            "react" to "ReAct 引擎（单循环）",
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

    /**
     * 将 provider ID 转为用户友好的显示名
     */
    private fun getProviderDisplayName(providerId: String): String {
        return LLMProviderFactory.supportedProviders()
            .find { it.id == providerId }?.name ?: providerId
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        const val EXTRA_PROVIDER = "extra_provider"
    }
}
