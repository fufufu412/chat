package com.example.chat.ui.settings.skill

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.databinding.ActivitySkillsBinding
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 技能列表界面
 *
 * 展示所有静态（assets/skills/）和动态（MCP 等运行时生成）的 Skill，
 * 支持按类型筛选，点击进入技能详情页。
 */
@AndroidEntryPoint
class SkillsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySkillsBinding
    private lateinit var adapter: SkillAdapter

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

    @Inject
    lateinit var mcpSkillGenerator: McpSkillGenerator

    private var allItems: List<SkillItem> = emptyList()
    private var currentFilter = SkillFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySkillsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        setupFilterTabs()
        loadSkills()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "技能管理"
        }
    }

    private fun setupRecyclerView() {
        adapter = SkillAdapter { entry -> openSkillDetail(entry) }
        binding.recyclerSkills.layoutManager = LinearLayoutManager(this)
        binding.recyclerSkills.adapter = adapter
    }

    private fun openSkillDetail(entry: SkillEntry) {
        val intent = Intent(this, SkillDetailActivity::class.java).apply {
            putExtra(SkillDetailActivity.EXTRA_SKILL_DIR, entry.skillDir)
        }
        startActivity(intent)
    }

    private fun setupFilterTabs() {
        val tabs = listOf(binding.tabAll, binding.tabStatic, binding.tabDynamic)
        val filters = listOf(SkillFilter.ALL, SkillFilter.STATIC, SkillFilter.DYNAMIC)

        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener {
                currentFilter = filters[index]
                tabs.forEach { it.setTextColor(getColor(R.color.text_secondary)) }
                tab.setTextColor(getColor(R.color.text_primary))
                applyFilter()
            }
        }
    }

    private fun loadSkills() {
        // 进入页面时主动刷新 MCP 动态 skill，确保动态技能立即可见
        mcpSkillGenerator.refreshMcpSkills()

        val dynamicIds = agentSkillLoader.getDynamicIds()
        val entries = agentSkillLoader.loadAllSkillEntries()
            .filter { it.metadata.domain != "system" }

        allItems = entries.map { entry ->
            SkillItem(
                entry = entry,
                isDynamic = entry.skillDir in dynamicIds
            )
        }

        updateStats()
        applyFilter()
    }

    private fun applyFilter() {
        val filtered = when (currentFilter) {
            SkillFilter.ALL -> allItems
            SkillFilter.STATIC -> allItems.filter { !it.isDynamic }
            SkillFilter.DYNAMIC -> allItems.filter { it.isDynamic }
        }

        adapter.submitList(filtered)

        binding.recyclerSkills.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
        binding.textEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateStats() {
        val totalCount = allItems.size
        val staticCount = allItems.count { !it.isDynamic }
        val dynamicCount = allItems.count { it.isDynamic }
        binding.textTotalCount.text = "$totalCount 个技能"
        binding.textStatsDetail.text = "静态: $staticCount · 动态: $dynamicCount"
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}

/**
 * 技能筛选类型
 */
private enum class SkillFilter {
    ALL, STATIC, DYNAMIC
}
