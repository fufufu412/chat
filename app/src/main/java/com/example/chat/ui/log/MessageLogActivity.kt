package com.example.chat.ui.log

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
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

    private val _currentLogIndex = MutableStateFlow(0)
    val currentLogIndexFlow: StateFlow<Int> = _currentLogIndex.asStateFlow()

    val currentLog: MessageLogEntity?
        get() = _logEntities.value.getOrNull(_currentLogIndex.value)

    // 滑动检测相关
    private var touchStartX = 0f
    private var touchStartY = 0f
    private val swipeThreshold = 100f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            binding = ActivityMessageLogBinding.inflate(layoutInflater)
            setContentView(binding.root)

            messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: ""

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
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.action) {
            android.view.MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.y
            }
            android.view.MotionEvent.ACTION_UP -> {
                val deltaX = event.x - touchStartX
                val deltaY = event.y - touchStartY

                // 确保是水平滑动（水平位移大于垂直位移）
                if (Math.abs(deltaX) > Math.abs(deltaY) && Math.abs(deltaX) > swipeThreshold) {
                    if (deltaX > 0) {
                        // 右滑 -> 上一条
                        showPreviousLog()
                    } else {
                        // 左滑 -> 下一条
                        showNextLog()
                    }
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun loadLog() {
        lifecycleScope.launch {
            try {
                val logs = database.messageLogDao().getLogsByMessage(messageId)
                val sortedLogs = logs.sortedBy { it.roundIndex }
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
            binding.textRoundIndicator.text = "${currentIndex + 1}/$totalLogs"

            // 如果有多条日志，显示导航栏
            if (totalLogs > 1) {
                binding.roundNavigationContainer.visibility = android.view.View.VISIBLE
            } else {
                binding.roundNavigationContainer.visibility = android.view.View.GONE
            }

            // 更新状态码
            binding.textStatusCode.text = "${log.responseStatusCode}"
            val isSuccess = log.responseStatusCode == 200
            binding.textStatusCode.setTextColor(
                if (isSuccess) getColor(R.color.miku_success)
                else getColor(R.color.morandi_error)
            )
            binding.iconStatus.setImageResource(
                if (isSuccess) R.drawable.ic_status_success
                else R.drawable.ic_status_error
            )

            binding.textModel.text = log.modelUsed ?: "-"
            binding.textProcessingTime.text = "${log.processingTimeMs}ms"
            binding.textTokens.text = "${log.tokensUsed} tokens"
            binding.textIntent.text = log.intentType ?: "-"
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