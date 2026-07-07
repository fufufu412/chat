package com.example.chat.ui.settings.token

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.R
import com.example.chat.databinding.ActivityTokenProviderListBinding
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.ProviderTokenSummary
import com.example.chat.infra.storage.TokenUsageDao
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject

/**
 * Token 用量 Provider 列表入口页。
 *
 * 展示有 token 消耗数据的各 provider，点击进入按 provider 过滤的详情页。
 * 设计原则：只展示有实际数据的 provider，值是默认值（从未产生 token 调用）的不显示。
 */
@AndroidEntryPoint
class TokenProviderListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTokenProviderListBinding

    @Inject
    lateinit var tokenUsageDao: TokenUsageDao

    private val numberFormat = NumberFormat.getNumberInstance(Locale.getDefault())

    /** 当前选中的时间范围 */
    private enum class TimeRange {
        TODAY, DAYS_7, DAYS_30, ALL
    }

    private var currentTimeRange = TimeRange.TODAY
    private val filterButtons = mutableListOf<TextView>()

    /** 当前数据观察协程 Job */
    private var observeJob: kotlinx.coroutines.Job? = null

    companion object {
        /** Intent extra：指定查看某个 provider 的 token 用量 */
        const val EXTRA_PROVIDER = "extra_provider"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTokenProviderListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupFilterButtons()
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

        observeData()
    }

    private fun getTimeRange(): Pair<Long, Long> {
        val now = System.currentTimeMillis()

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
            TimeRange.DAYS_7 -> now - 7 * 24 * 60 * 60 * 1000L
            TimeRange.DAYS_30 -> now - 30 * 24 * 60 * 60 * 1000L
            TimeRange.ALL -> 0L
        }

        return Pair(startTime, now)
    }

    private fun observeData() {
        observeJob?.cancel()
        val (startTime, endTime) = getTimeRange()

        observeJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    tokenUsageDao.observeTokensInRange(startTime, endTime),
                    tokenUsageDao.observeCallCountInRange(startTime, endTime),
                    tokenUsageDao.observeTokenByProviderInRange(startTime, endTime)
                ) { values ->
                    @Suppress("UNCHECKED_CAST")
                    val totalTokens = values[0] as Long
                    val totalCalls = values[1] as Int
                    val providers = values[2] as List<ProviderTokenSummary>
                    Triple(totalTokens, totalCalls, providers)
                }.collect { (totalTokens, totalCalls, providers) ->
                    updateUI(totalTokens, totalCalls, providers)
                }
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updateUI(totalTokens: Long, totalCalls: Int, providers: List<ProviderTokenSummary>) {
        binding.textTotalTokens.text = numberFormat.format(totalTokens)
        binding.textTotalCalls.text = "${numberFormat.format(totalCalls)}次"

        if (providers.isEmpty()) {
            binding.textEmptyState.visibility = View.VISIBLE
            binding.textProviderTitle.visibility = View.GONE
            binding.layoutProviders.visibility = View.GONE
            return
        }

        binding.textEmptyState.visibility = View.GONE
        binding.textProviderTitle.visibility = View.VISIBLE
        binding.layoutProviders.visibility = View.VISIBLE

        renderProviderList(providers)
    }

    /**
     * 渲染 provider 列表。每行复用 item_token_usage_row 布局，
     * 显示 provider 显示名、总 token、调用次数、占比进度条。
     * 点击跳转 TokenUsageActivity 并携带 provider 参数。
     */
    @SuppressLint("SetTextI18n")
    private fun renderProviderList(providers: List<ProviderTokenSummary>) {
        val container = binding.layoutProviders
        container.removeAllViews()

        val providerTotal = providers.sumOf { it.total }

        providers.forEach { p ->
            val percentage = if (providerTotal > 0) (p.total * 100 / providerTotal).toInt() else 0
            val row = layoutInflater.inflate(R.layout.item_token_usage_row, container, false)

            val displayName = getProviderDisplayName(p.provider)
            row.findViewById<TextView>(R.id.textCategoryName).text = displayName
            row.findViewById<TextView>(R.id.textTokenCount).text =
                "${numberFormat.format(p.total)} ($percentage%)"
            row.findViewById<TextView>(R.id.textCallCount).text = "${p.callCount}次调用"
            row.findViewById<TextView>(R.id.textPromptCompletion).text =
                "输入:${numberFormat.format(p.prompt)} 输出:${numberFormat.format(p.completion)}"

            val progressBar = row.findViewById<ProgressBar>(R.id.progressCategory)
            progressBar.max = 1000
            progressBar.progress = 0

            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 600L
                addUpdateListener { animator ->
                    val fraction = animator.animatedValue as Float
                    progressBar.progress = (percentage * 10 * fraction).toInt()
                }
                start()
            }

            // 点击跳转详情页
            row.setOnClickListener {
                val intent = Intent(this, TokenUsageActivity::class.java).apply {
                    putExtra(EXTRA_PROVIDER, p.provider)
                }
                startActivity(intent)
            }

            // 可点击视觉反馈
            val outValue = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
            row.setBackgroundResource(outValue.resourceId)
            row.isClickable = true
            row.isFocusable = true

            container.addView(row)
        }
    }

    /**
     * 将 provider ID 转为用户友好的显示名。
     * 优先从 LLMProviderFactory 查找，找不到则原样返回。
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
}
