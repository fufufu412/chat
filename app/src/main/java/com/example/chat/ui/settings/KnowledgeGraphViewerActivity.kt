package com.example.chat.ui.settings

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.R
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.example.chat.databinding.ActivityKnowledgeGraphViewerBinding
import com.example.chat.core.memory.KnowledgeGraphExtractor
import com.example.chat.infra.storage.KnowledgeEntityDao
import com.example.chat.infra.storage.KnowledgeFactDao
import com.example.chat.infra.storage.KnowledgeRelationDao
import com.example.chat.infra.storage.KnowledgeEventDao
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class KnowledgeGraphViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityKnowledgeGraphViewerBinding

    @Inject
    lateinit var entityDao: KnowledgeEntityDao

    @Inject
    lateinit var relationDao: KnowledgeRelationDao

    @Inject
    lateinit var factDao: KnowledgeFactDao

    @Inject
    lateinit var eventDao: KnowledgeEventDao

    @Inject
    lateinit var extractor: KnowledgeGraphExtractor

    @Inject
    lateinit var sessionDao: SessionDao

    private var currentSessionId: String = "default"
    private var sessions: List<SessionEntity> = emptyList()
    private var pagerAdapter: KnowledgeGraphPagerAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityKnowledgeGraphViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupSessionSpinner()
        setupViewPager()
        setupClearButton()

        currentSessionId = intent.getStringExtra("sessionId") ?: "default"

        loadSessions()
    }

    private fun setupClearButton() {
        binding.btnClearKnowledgeGraph.setOnClickListener {
            if (currentSessionId == "default") {
                Toast.makeText(this, "请先选择具体会话", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showClearKgConfirmation()
        }
    }

    private fun showClearKgConfirmation() {
        val sessionTitle = sessions.find { it.id == currentSessionId }?.title ?: "该会话"
        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("清除知识图谱")
            .setMessage("确定要清除「$sessionTitle」的知识图谱数据吗？此操作不可撤销。")
            .setPositiveButton("清除") { _, _ ->
                clearCurrentSessionKg()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun clearCurrentSessionKg() {
        CoroutineScope(Dispatchers.Main).launch {
            withContext(Dispatchers.IO) {
                extractor.clearSession(currentSessionId)
            }
            Toast.makeText(this@KnowledgeGraphViewerActivity, "已清除知识图谱", Toast.LENGTH_SHORT).show()
            loadStats()
            refreshFragments()
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "知识图谱"
        }
    }

    private fun setupSessionSpinner() {
        binding.spinnerSession.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == 0) {
                    // "全部会话" selected
                    currentSessionId = "default"
                } else {
                    val selectedSession = sessions.getOrNull(position - 1)
                    currentSessionId = selectedSession?.id ?: "default"
                }
                // Refresh data and fragments
                loadStats()
                refreshFragments()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun loadSessions() {
        CoroutineScope(Dispatchers.Main).launch {
            val sessionList = withContext(Dispatchers.IO) {
                sessionDao.getAllSessions().first()
            }
            sessions = sessionList

            // Build session names for spinner
            val sessionNames = mutableListOf("全部会话")
            sessionNames.addAll(sessions.map { it.title ?: "会话 ${it.id.take(8)}" })

            val adapter = ArrayAdapter(this@KnowledgeGraphViewerActivity,
                R.layout.spinner_item, sessionNames)
            adapter.setDropDownViewResource(R.layout.spinner_dropdown_item)
            binding.spinnerSession.adapter = adapter

            // If we have a specific sessionId from intent, select it
            if (currentSessionId != "default") {
                val index = sessions.indexOfFirst { it.id == currentSessionId }
                if (index >= 0) {
                    binding.spinnerSession.setSelection(index + 1)
                }
            }

            loadStats()
        }
    }

    private fun setupViewPager() {
        pagerAdapter = KnowledgeGraphPagerAdapter(this)
        binding.viewPager.adapter = pagerAdapter

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> "实体"
                1 -> "关系"
                2 -> "事实"
                else -> ""
            }
        }.attach()
    }

    private fun refreshFragments() {
        pagerAdapter?.notifyDataSetChanged()
    }

    private fun loadStats() {
        CoroutineScope(Dispatchers.Main).launch {
            val stats = withContext(Dispatchers.IO) {
                if (currentSessionId == "default") {
                    // Query all sessions' data
                    KnowledgeGraphExtractor.KgStats(
                        entityCount = entityDao.getTotalEntityCount(),
                        relationCount = relationDao.getTotalRelationCount(),
                        factCount = factDao.getTotalFactCount(),
                        eventCount = eventDao.getTotalEventCount()
                    )
                } else {
                    extractor.getSessionStats(currentSessionId)
                }
            }
            binding.textEntityCount.text = stats.entityCount.toString()
            binding.textRelationCount.text = stats.relationCount.toString()
            binding.textFactCount.text = stats.factCount.toString()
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

    /**
     * ViewPager Adapter for tabs
     */
    inner class KnowledgeGraphPagerAdapter(activity: FragmentActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount(): Int = 3

        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> EntityListFragment.newInstance(currentSessionId)
                1 -> RelationListFragment.newInstance(currentSessionId)
                2 -> FactListFragment.newInstance(currentSessionId)
                else -> EntityListFragment.newInstance(currentSessionId)
            }
        }
    }
}
