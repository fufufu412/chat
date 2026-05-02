package com.example.chat.ui.log

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.databinding.ActivityMessageLogBinding
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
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

    // 使用单独的 StateFlow 跟踪当前日志索引，这样切换时能正确触发更新
    private val _currentLogIndex = MutableStateFlow(0)
    val currentLogIndexFlow: StateFlow<Int> = _currentLogIndex.asStateFlow()

    // 当前显示的日志
    val currentLog: MessageLogEntity?
        get() = _logEntities.value.getOrNull(_currentLogIndex.value)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            binding = ActivityMessageLogBinding.inflate(layoutInflater)
            setContentView(binding.root)

            messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: ""

            android.util.Log.d("MessageLogActivity", "========== onCreate ==========")
            android.util.Log.d("MessageLogActivity", "Received messageId: $messageId")

            if (messageId.isBlank()) {
                Toast.makeText(this, "错误: 消息ID为空", Toast.LENGTH_SHORT).show()
                finish()
                return
            }

            setupUI()
            loadLog()
        } catch (e: Exception) {
            android.util.Log.e("MessageLogActivity", "Error in onCreate: ${e.message}", e)
            Toast.makeText(this, "错误: ${e.message}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun setupUI() {
        // Setup Toolbar navigation
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }

        // Setup ViewPager with tabs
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

        // 设置导航按钮点击事件
        binding.btnPrevLog.setOnClickListener {
            showPreviousLog()
        }
        binding.btnNextLog.setOnClickListener {
            showNextLog()
        }
    }

    private fun loadLog() {
        lifecycleScope.launch {
            try {
                android.util.Log.d("MessageLogActivity", "========== Loading Log ==========")
                android.util.Log.d("MessageLogActivity", "MessageId: $messageId")

                // First check if any logs exist at all
                val totalCount = database.messageLogDao().getLogCount()
                android.util.Log.d("MessageLogActivity", "Total logs in database: $totalCount")

                // Get recent logs for debugging
                val recentLogs = database.messageLogDao().getRecentLogs()
                android.util.Log.d("MessageLogActivity", "Recent logs: ${recentLogs.size}")
                recentLogs.forEachIndexed { index, log ->
                    android.util.Log.d("MessageLogActivity", "Recent[$index]: messageId=${log.messageId}, roundIndex=${log.roundIndex}, status=${log.responseStatusCode}")
                }

                val logs = database.messageLogDao().getLogsByMessage(messageId)
                android.util.Log.d("MessageLogActivity", "Found ${logs.size} logs for messageId: $messageId")

                // 按 roundIndex 排序，确保图片生成（roundIndex=0）在前
                val sortedLogs = logs.sortedBy { it.roundIndex }
                _logEntities.value = sortedLogs

                if (sortedLogs.isNotEmpty()) {
                    // 默认显示第一条（图片生成）
                    _currentLogIndex.value = 0
                    updateInfoCard(sortedLogs[0])
                    updateNavigationButtons()
                } else {
                    android.util.Log.d("MessageLogActivity", "No log found for messageId: $messageId")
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

            // 显示轮次信息标签
            val roundInfo = when (log.roundIndex) {
                0 -> "图片生成"
                1 -> "文字回复"
                else -> "第${log.roundIndex}轮"
            }
            binding.textRoundInfo.text = roundInfo

            // 如果有多条日志，显示导航栏
            if (totalLogs > 1) {
                binding.roundNavigationContainer.visibility = android.view.View.VISIBLE
                binding.dividerNavigation.visibility = android.view.View.VISIBLE
                binding.textLogTitle.text = "${currentIndex + 1}/${totalLogs}"
            } else {
                binding.roundNavigationContainer.visibility = android.view.View.GONE
                binding.dividerNavigation.visibility = android.view.View.GONE
            }

            // 更新状态码和图标
            binding.textStatusCode.text = "${log.responseStatusCode}"
            val isSuccess = log.responseStatusCode == 200
            binding.textStatusCode.setTextColor(
                if (isSuccess) getColor(com.example.chat.R.color.miku_success)
                else getColor(com.example.chat.R.color.morandi_error)
            )
            binding.iconStatus.setImageResource(
                if (isSuccess) com.example.chat.R.drawable.ic_status_success
                else com.example.chat.R.drawable.ic_status_error
            )

            binding.textModel.text = log.modelUsed ?: "-"
            binding.textProcessingTime.text = "${log.processingTimeMs}ms"
            binding.textTokens.text = "${log.tokensUsed}"
            binding.textIntent.text = log.intentType ?: "-"
        } catch (e: Exception) {
            android.util.Log.e("MessageLogActivity", "Error updating info card: ${e.message}", e)
        }
    }

    private fun updateNavigationButtons() {
        val logs = _logEntities.value
        val totalLogs = logs.size
        val currentIndex = _currentLogIndex.value

        if (totalLogs <= 1) {
            binding.btnPrevLog.visibility = android.view.View.INVISIBLE
            binding.btnNextLog.visibility = android.view.View.INVISIBLE
            return
        }

        // 显示导航按钮
        binding.btnPrevLog.visibility = android.view.View.VISIBLE
        binding.btnNextLog.visibility = android.view.View.VISIBLE

        // 更新按钮状态
        binding.btnPrevLog.isEnabled = currentIndex > 0
        binding.btnNextLog.isEnabled = currentIndex < totalLogs - 1

        // 更新按钮透明度（禁用时半透明）
        binding.btnPrevLog.alpha = if (currentIndex > 0) 1.0f else 0.3f
        binding.btnNextLog.alpha = if (currentIndex < totalLogs - 1) 1.0f else 0.3f
    }

    private fun showPreviousLog() {
        val logs = _logEntities.value
        val currentIndex = _currentLogIndex.value
        if (currentIndex > 0) {
            _currentLogIndex.value = currentIndex - 1
            updateInfoCard(logs[currentIndex - 1])
            updateNavigationButtons()
        }
    }

    private fun showNextLog() {
        val logs = _logEntities.value
        val currentIndex = _currentLogIndex.value
        if (currentIndex < logs.size - 1) {
            _currentLogIndex.value = currentIndex + 1
            updateInfoCard(logs[currentIndex + 1])
            updateNavigationButtons()
        }
    }

    companion object {
        const val EXTRA_MESSAGE_ID = "message_id"
    }
}