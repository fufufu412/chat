package com.example.chat.ui.settings.skill

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.agent.orchestrator.OrchestratorAgent
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.DynamicSkillStore
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.databinding.ActivitySkillsBinding
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 技能列表界面
 *
 * 展示所有静态（assets/skills/）和动态（MCP 等运行时生成）的 Skill，
 * 支持按类型筛选，点击进入技能详情页。
 *
 * 行内操作：
 * - 点击行 → 详情
 * - 行右侧 Switch → 启用/禁用（所有 skill 均可切换）
 * - 长按动态行 → 弹确认删除菜单（仅动态 skill；MCP skill 删除提示下次仍会重建）
 */
@AndroidEntryPoint
class SkillsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySkillsBinding
    private lateinit var adapter: SkillAdapter

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

    @Inject
    lateinit var mcpSkillGenerator: McpSkillGenerator

    @Inject
    lateinit var dynamicSkillStore: DynamicSkillStore

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var orchestratorAgent: OrchestratorAgent

    private var allItems: List<SkillItem> = emptyList()
    private var currentFilter = SkillFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySkillsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 同步持久化的 disabled 集合到 loader 内存态，确保首次进入就生效
        agentSkillLoader.setDisabledIds(preferencesStorage.disabledSkillIds)

        setupToolbar()
        setupRecyclerView()
        setupFilterTabs()
        loadSkills()
    }

    override fun onResume() {
        super.onResume()
        // 处理从其他页面（设置/重启）回来后，disabled 集合可能已变；重新拉一次并刷新
        agentSkillLoader.setDisabledIds(preferencesStorage.disabledSkillIds)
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
        adapter = SkillAdapter(
            onClick = { entry -> openSkillDetail(entry) },
            onDisableChange = { entry, disable ->
                SkillMenuActions.toggleDisable(
                    context = this,
                    entry = entry,
                    disable = disable,
                    preferencesStorage = preferencesStorage,
                    agentSkillLoader = agentSkillLoader,
                    orchestratorAgent = orchestratorAgent,
                )
                // 同步列表里这一项的 isDisabled 状态（其他项未变，无需全量 reload）
                updateSingleItemDisabled(entry.skillDir, disable)
            },
            onLongClick = { entry ->
                if (entry.skillDir !in agentSkillLoader.getDynamicIds()) return@SkillAdapter
                SkillMenuActions.confirmAndDelete(
                    context = this,
                    scope = lifecycleScope,
                    entry = entry,
                    dynamicSkillStore = dynamicSkillStore,
                    onDone = { loadSkills() },
                )
            },
        )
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
        val disabledIds = agentSkillLoader.getDisabledIds()
        val entries = agentSkillLoader.loadAllSkillEntries()
            .filter { it.metadata.domain != "system" }

        allItems = entries.map { entry ->
            SkillItem(
                entry = entry,
                isDynamic = entry.skillDir in dynamicIds,
                isDisabled = entry.skillDir in disabledIds,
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
        val disabledCount = allItems.count { it.isDisabled }
        binding.textTotalCount.text = "$totalCount 个技能"
        val disabledNote = if (disabledCount > 0) " · 已禁用 $disabledCount" else ""
        binding.textStatsDetail.text = "静态: $staticCount · 动态: $dynamicCount$disabledNote"
    }

    /**
     * 单项 isDisabled 状态变更后，只更新该项避免 DiffUtil 大范围重绘。
     */
    private fun updateSingleItemDisabled(skillId: String, disabled: Boolean) {
        val newList = allItems.map { item ->
            if (item.entry.skillDir == skillId) item.copy(isDisabled = disabled) else item
        }
        allItems = newList
        updateStats()
        applyFilter()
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
