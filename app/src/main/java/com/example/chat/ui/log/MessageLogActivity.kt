package com.example.chat.ui.log

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.databinding.ActivityMessageLogBinding
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import com.example.chat.ui.common.ToastTop
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MessageLogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMessageLogBinding

    @Inject
    lateinit var database: ChatDatabase

    private var messageId: String = ""

    private val _logEntities = MutableStateFlow<List<MessageLogEntity>>(emptyList())
    val logEntitiesFlow: StateFlow<List<MessageLogEntity>> = _logEntities.asStateFlow()

    private val _currentLogIndex = MutableStateFlow(0)
    val currentLogIndexFlow: StateFlow<Int> = _currentLogIndex.asStateFlow()

    val currentLog: MessageLogEntity?
        get() = _logEntities.value.getOrNull(_currentLogIndex.value)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            binding = ActivityMessageLogBinding.inflate(layoutInflater)
            setContentView(binding.root)

            messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: ""

            android.util.Log.d("MessageLogActivity", "Received messageId: $messageId")

            if (messageId.isBlank()) {
                ToastTop.show(findViewById(android.R.id.content), "错误: 消息ID为空")
                finish()
                return
            }

            setupUI()
            loadLog()
        } catch (e: Exception) {
            android.util.Log.e("MessageLogActivity", "Error in onCreate: ${e.message}", e)
            ToastTop.show(findViewById(android.R.id.content), "错误: ${e.message}")
            finish()
        }
    }

    private fun setupUI() {
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }

        val adapter = LogPagerAdapter(this)
        binding.viewPager.adapter = adapter

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> "请求"
                1 -> "响应"
                2 -> "工具调用"
                else -> ""
            }
        }.attach()

        // 设置前后导航按钮
        binding.btnPrevious.setOnClickListener {
            showPreviousLog()
        }

        binding.btnNext.setOnClickListener {
            showNextLog()
        }
    }

    private fun loadLog() {
        lifecycleScope.launch {
            try {
                val logs = database.messageLogDao().getLogsByMessage(messageId)
                // 按执行顺序排序：有 spanId 的日志按 span 树 DFS 顺序，无 spanId 的按 timestamp
                val sortedLogs = orderLogsBySpanTree(logs)
                _logEntities.value = sortedLogs

                if (sortedLogs.isNotEmpty()) {
                    _currentLogIndex.value = 0
                    updateInfoCard(sortedLogs[0])
                }
            } catch (e: Exception) {
                android.util.Log.e("MessageLogActivity", "Error loading log: ${e.message}", e)
            }
        }
    }

    /**
     * 按 span 树结构排序日志
     *
     * 有 spanId 的日志构建执行树，DFS 遍历保证父子顺序正确：
     * - 父 span 在子 span 前面
     * - 同层级子 span 按 timestamp 排序
     *
     * 无 spanId 的旧日志按 timestamp 插入到时间线中合适的位置。
     */
    private fun orderLogsBySpanTree(logs: List<MessageLogEntity>): List<MessageLogEntity> {
        val spanLogs = logs.filter { it.spanId.isNotEmpty() }
        val flatLogs = logs.filter { it.spanId.isEmpty() }

        if (spanLogs.isEmpty()) {
            // 纯旧日志，按 timestamp 排序
            return flatLogs.sortedBy { it.timestamp }
        }

        // 构建 spanId → log 映射
        val bySpanId = spanLogs.associateBy { it.spanId }
        // 构建 parentSpanId → 子 span 列表映射
        val childrenMap = spanLogs
            .filter { it.parentSpanId != null }
            .groupBy { it.parentSpanId!! }
            .mapValues { (_, children) -> children.sortedBy { it.timestamp } }

        // DFS 遍历，从根 span 开始
        val ordered = mutableListOf<MessageLogEntity>()
        val roots = spanLogs.filter { it.parentSpanId == null }.sortedBy { it.timestamp }

        for (root in roots) {
            dfsAppend(root.spanId, bySpanId, childrenMap, ordered)
        }

        // 无 spanId 的旧日志按 timestamp 插入到对应位置
        if (flatLogs.isEmpty()) return ordered

        // 合并：将旧日志插入到时间线上与其 timestamp 最接近的 span 日志后面
        val merged = mutableListOf<MessageLogEntity>()
        var spanIdx = 0
        for (flatLog in flatLogs.sortedBy { it.timestamp }) {
            // 找到第一个 timestamp >= flatLog.timestamp 的 span 日志位置
            while (spanIdx < ordered.size && ordered[spanIdx].timestamp < flatLog.timestamp) {
                merged.add(ordered[spanIdx])
                spanIdx++
            }
            merged.add(flatLog)
        }
        // 添加剩余的 span 日志
        while (spanIdx < ordered.size) {
            merged.add(ordered[spanIdx])
            spanIdx++
        }
        return merged
    }

    /**
     * DFS 遍历 span 树，保证父在子前
     */
    private fun dfsAppend(
        spanId: String,
        bySpanId: Map<String, MessageLogEntity>,
        childrenMap: Map<String, List<MessageLogEntity>>,
        result: MutableList<MessageLogEntity>
    ) {
        val log = bySpanId[spanId]
        if (log != null) result.add(log)
        childrenMap[spanId]?.forEach { child ->
            dfsAppend(child.spanId, bySpanId, childrenMap, result)
        }
    }

    private fun updateInfoCard(log: MessageLogEntity) {
        try {
            val logs = _logEntities.value
            val totalLogs = logs.size
            val currentIndex = _currentLogIndex.value

            // 显示轮次信息
            val roundInfo = when (log.roundType) {
                // 旧 roundType
                "INITIAL_CALL" -> "初始调用"
                "TOOL_EXECUTION" -> "工具执行"
                "TOOL_RESULT" -> "结果处理"
                "IMAGE_GENERATION" -> "图片生成"
                "TEXT_RESPONSE" -> "文字回复"
                "FINAL_RESPONSE" -> "最终响应"
                "LLM_CALL" -> "LLM 调用"
                "TOOL_CALL" -> "工具调用"
                "AGENT_SINGLE" -> "Agent 单步"
                "AGENT_STEP" -> "Agent 步骤"
                "AGENT_SUMMARY" -> "Agent 汇总"
                // Span 类型：SPAN_ 前缀，提取名称显示
                else -> if (log.roundType.startsWith("SPAN_")) {
                    val name = log.roundType.removePrefix("SPAN_")
                        .lowercase()
                        .replace("_", " ")
                        .replaceFirstChar { it.uppercase() }
                    // 添加深度缩进指示
                    val indent = "  ".repeat(log.depth.coerceAtMost(4))
                    "$indent$name"
                } else {
                    "第${log.roundIndex}轮"
                }
            }
            binding.textRoundInfo.text = roundInfo
            binding.textRoundIndicator.text = "第 ${currentIndex + 1} 条，共 $totalLogs 条"

            // 如果有多条日志，显示导航栏
            if (totalLogs > 1) {
                binding.roundNavigationContainer.visibility = android.view.View.VISIBLE
            } else {
                binding.roundNavigationContainer.visibility = android.view.View.GONE
            }
        } catch (e: Exception) {
            android.util.Log.e("MessageLogActivity", "Error updating info card: ${e.message}", e)
        }
    }

    private fun showPreviousLog() {
        val logs = _logEntities.value
        val currentIndex = _currentLogIndex.value
        if (currentIndex > 0) {
            _currentLogIndex.value = currentIndex - 1
            updateInfoCard(logs[currentIndex - 1])
        }
    }

    private fun showNextLog() {
        val logs = _logEntities.value
        val currentIndex = _currentLogIndex.value
        if (currentIndex < logs.size - 1) {
            _currentLogIndex.value = currentIndex + 1
            updateInfoCard(logs[currentIndex + 1])
        }
    }

    companion object {
        const val EXTRA_MESSAGE_ID = "message_id"
    }
}