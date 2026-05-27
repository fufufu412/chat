package com.example.chat.ui.settings

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.databinding.ActivityTokenUsageBinding
import com.example.chat.infra.storage.TokenCategorySummary
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTokenUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupListeners()
        loadData()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "Token 用量统计"
        }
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
                    loadData()
                }
            }
        }
    }

    private fun loadData() {
        lifecycleScope.launch {
            val totalTokens = tokenUsageDao.getTotalTokens()
            val totalCalls = tokenUsageDao.getTotalCallCount()

            val todayStart = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val todayTokens = tokenUsageDao.getTodayTokens(todayStart)

            val categories = tokenUsageDao.getUsageByCategory()
            val subAgentDetails = tokenUsageDao.getSubAgentUsageBySkill()

            // 更新汇总
            binding.textTotalTokens.text = "总计: ${numberFormat.format(totalTokens)} tokens"
            binding.textTotalCalls.text = "调用: ${numberFormat.format(totalCalls)}次"
            binding.textTodayTokens.text = "今日: ${numberFormat.format(todayTokens)}"

            // 空状态
            if (totalTokens == 0L) {
                binding.textEmptyState.visibility = View.VISIBLE
                binding.layoutCategories.visibility = View.GONE
                binding.layoutSubAgentSection.visibility = View.GONE
                binding.btnClearTokenUsage.visibility = View.GONE
                return@launch
            }

            binding.textEmptyState.visibility = View.GONE
            binding.layoutCategories.visibility = View.VISIBLE
            binding.btnClearTokenUsage.visibility = View.VISIBLE

            // 渲染分类
            renderCategories(categories, totalTokens)

            // 渲染子Agent明细
            if (subAgentDetails.isNotEmpty()) {
                binding.layoutSubAgentSection.visibility = View.VISIBLE
                val subAgentTotal = categories.find { it.category == "subagent" }?.total ?: 1L
                renderSubAgentDetails(subAgentDetails, subAgentTotal)
            } else {
                binding.layoutSubAgentSection.visibility = View.GONE
            }
        }
    }

    private fun renderCategories(categories: List<TokenCategorySummary>, total: Long) {
        val container = binding.layoutCategories
        container.removeAllViews()

        val categoryNames = mapOf(
            "orchestrator" to "编排器",
            "subagent" to "子Agent",
            "summarizer" to "摘要器",
            "compressor" to "压缩器"
        )

        for (summary in categories) {
            val displayName = categoryNames[summary.category] ?: summary.category
            val percentage = if (total > 0) (summary.total * 100 / total).toInt() else 0
            addCategoryRow(container, displayName, summary.total, summary.callCount, percentage)
        }
    }

    private fun renderSubAgentDetails(details: List<TokenCategorySummary>, subAgentTotal: Long) {
        val container = binding.layoutSubAgentDetails
        container.removeAllViews()

        for (detail in details) {
            val percentage = if (subAgentTotal > 0) (detail.total * 100 / subAgentTotal).toInt() else 0
            addCategoryRow(container, detail.category, detail.total, detail.callCount, percentage)
        }
    }

    private fun addCategoryRow(
        container: LinearLayout,
        name: String,
        tokens: Long,
        callCount: Int,
        percentage: Int
    ) {
        val row = layoutInflater.inflate(R.layout.item_token_usage_row, container, false)

        row.findViewById<TextView>(R.id.textCategoryName).text = name
        row.findViewById<TextView>(R.id.textTokenCount).text =
            "${numberFormat.format(tokens)} ($percentage%)"
        row.findViewById<TextView>(R.id.textCallCount).text = "${callCount}次调用"

        val progressBar = row.findViewById<ProgressBar>(R.id.progressCategory)
        progressBar.max = 100
        progressBar.progress = percentage

        container.addView(row)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
