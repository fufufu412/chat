package com.example.chat.ui.log

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.databinding.ActivityMessageLogBinding
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import com.example.chat.ui.common.UiNotifier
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
                UiNotifier.error(findViewById(android.R.id.content), "错误: 消息ID为空")
                finish()
                return
            }

            setupUI()
            loadLog()
        } catch (e: Exception) {
            android.util.Log.e("MessageLogActivity", "Error in onCreate: ${e.message}", e)
            UiNotifier.error(findViewById(android.R.id.content), "错误: ${e.message}")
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
                // 按时间戳排序，确保日志按实际发生顺序显示
                val sortedLogs = logs.sortedBy { it.timestamp }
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

    private fun updateInfoCard(log: MessageLogEntity) {
        try {
            val logs = _logEntities.value
            val totalLogs = logs.size
            val currentIndex = _currentLogIndex.value

            // 显示轮次信息
            val roundInfo = when (log.roundType) {
                "INITIAL_CALL" -> "初始调用"
                "TOOL_EXECUTION" -> "工具执行"
                "TOOL_RESULT" -> "结果处理"
                "IMAGE_GENERATION" -> "图片生成"
                "TEXT_RESPONSE" -> "文字回复"
                "FINAL_RESPONSE" -> "最终响应"
                else -> "第${log.roundIndex}轮"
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