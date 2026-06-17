package com.example.chat.ui.settings

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.R
import com.example.chat.databinding.ActivityTokenUsageBinding
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.infra.storage.TokenCategorySummary
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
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

    @Inject
    lateinit var mcpManager: MCPManager

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

    private val numberFormat = NumberFormat.getNumberInstance(Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTokenUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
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

    @Suppress("UNCHECKED_CAST")
    private fun observeData() {
        val todayStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    tokenUsageDao.observeTotalTokens(),
                    tokenUsageDao.observeTotalCallCount(),
                    tokenUsageDao.observeTodayTokens(todayStart),
                    tokenUsageDao.observeUsageByCategory(),
                    tokenUsageDao.observeOrchestratorUsageByStage(),
                    tokenUsageDao.observeSubAgentUsageBySkill()
                ) { values ->
                    TokenUsageState(
                        totalTokens = values[0] as Long,
                        totalCalls = values[1] as Int,
                        todayTokens = values[2] as Long,
                        categories = values[3] as List<TokenCategorySummary>,
                        orchestratorDetails = values[4] as List<TokenCategorySummary>,
                        subAgentDetails = values[5] as List<TokenCategorySummary>
                    )
                }.collect { state ->
                    updateUI(state)
                }
            }
        }
    }

    private data class TokenUsageState(
        val totalTokens: Long,
        val totalCalls: Int,
        val todayTokens: Long,
        val categories: List<TokenCategorySummary>,
        val orchestratorDetails: List<TokenCategorySummary>,
        val subAgentDetails: List<TokenCategorySummary>
    )

    private fun updateUI(state: TokenUsageState) {
        binding.textTotalTokens.text = "总计: ${numberFormat.format(state.totalTokens)} tokens"
        binding.textTotalCalls.text = "调用: ${numberFormat.format(state.totalCalls)}次"
        binding.textTodayTokens.text = "今日: ${numberFormat.format(state.todayTokens)}"

        if (state.totalTokens == 0L) {
            binding.textEmptyState.visibility = View.VISIBLE
            binding.layoutCategories.visibility = View.GONE
            binding.layoutOrchestratorSection.visibility = View.GONE
            binding.layoutSubAgentSection.visibility = View.GONE
            binding.btnClearTokenUsage.visibility = View.GONE
            return
        }

        binding.textEmptyState.visibility = View.GONE
        binding.layoutCategories.visibility = View.VISIBLE
        binding.btnClearTokenUsage.visibility = View.VISIBLE

        renderCategories(state.categories, state.totalTokens)

        if (state.orchestratorDetails.isNotEmpty()) {
            binding.layoutOrchestratorSection.visibility = View.VISIBLE
            val orchestratorTotal = state.categories.find { it.category == "orchestrator" }?.total ?: 1L
            renderOrchestratorDetails(state.orchestratorDetails, orchestratorTotal)
        } else {
            binding.layoutOrchestratorSection.visibility = View.GONE
        }

        if (state.subAgentDetails.isNotEmpty()) {
            binding.layoutSubAgentSection.visibility = View.VISIBLE
            val subAgentTotal = state.categories.find { it.category == "subagent" }?.total ?: 1L
            renderSubAgentDetails(state.subAgentDetails, subAgentTotal)
        } else {
            binding.layoutSubAgentSection.visibility = View.GONE
        }
    }

    private fun renderCategories(categories: List<TokenCategorySummary>, total: Long) {
        val container = binding.layoutCategories
        container.removeAllViews()

        val categoryNames = mapOf(
            "orchestrator" to "编排器（总计）",
            "subagent" to "子Agent",
            "summarizer" to "摘要器",
            "compressor" to "压缩器"
        )

        for (summary in categories) {
            val displayName = categoryNames[summary.category] ?: summary.category
            val percentage = if (total > 0) (summary.total * 100 / total).toInt() else 0
            addCategoryRow(container, displayName, summary.total, summary.prompt, summary.completion, summary.callCount, percentage)
        }
    }

    private fun renderSubAgentDetails(details: List<TokenCategorySummary>, subAgentTotal: Long) {
        val container = binding.layoutSubAgentDetails
        container.removeAllViews()

        for (detail in details) {
            val displayName = resolveSkillDisplayName(detail.category)
            val percentage = if (subAgentTotal > 0) (detail.total * 100 / subAgentTotal).toInt() else 0
            addCategoryRow(container, displayName, detail.total, detail.prompt, detail.completion, detail.callCount, percentage)
        }
    }

    /**
     * 将 skillId 映射为友好显示名称
     *
     * 优先级：
     * 1. MCP skill (mcp_xxx) → 通过 MCPManager 获取服务器名称
     * 2. 其他 skill → 通过 AgentSkillLoader 获取元数据名称
     * 3. fallback → 格式化原始 ID
     */
    private fun resolveSkillDisplayName(skillId: String): String {
        // MCP skill: "mcp_<serverId>" → 查询服务器名称
        if (skillId.startsWith("mcp_")) {
            val serverId = skillId.removePrefix("mcp_")
            val serverName = mcpManager.getServerNameById(serverId)
            if (!serverName.isNullOrEmpty()) return serverName
        }

        // 通过 skillLoader 查找元数据名称
        val entry = agentSkillLoader.loadSkillEntry(skillId)
        if (entry != null) {
            val name = entry.metadata.name
            if (name.isNotEmpty()) return name
        }

        // fallback: 格式化原始 ID
        return skillId
            .replace("_", " ")
            .replace("([a-z])([A-Z])".toRegex(), "$1 $2")
            .trim()
    }

    private fun renderOrchestratorDetails(details: List<TokenCategorySummary>, orchestratorTotal: Long) {
        val container = binding.layoutOrchestratorDetails
        container.removeAllViews()

        val stageNames = mapOf(
            "planner" to "规划器 Planner",
            "executor" to "执行器 Executor",
            "reviewer" to "审查器 Reviewer",
            "legacy" to "历史未拆分"
        )

        for (detail in details) {
            val percentage = if (orchestratorTotal > 0) (detail.total * 100 / orchestratorTotal).toInt() else 0
            addCategoryRow(container, stageNames[detail.category] ?: detail.category, detail.total, detail.prompt, detail.completion, detail.callCount, percentage)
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
