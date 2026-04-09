package com.example.chat.ui.log

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.adapter.FragmentStateAdapter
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

    private val _logEntity = MutableStateFlow<MessageLogEntity?>(null)
    val logEntityFlow: StateFlow<MessageLogEntity?> = _logEntity.asStateFlow()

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
        binding.btnBack.setOnClickListener { finish() }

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
                    android.util.Log.d("MessageLogActivity", "Recent[$index]: messageId=${log.messageId}, status=${log.responseStatusCode}")
                }

                val logs = database.messageLogDao().getLogsByMessage(messageId)
                android.util.Log.d("MessageLogActivity", "Found ${logs.size} logs for messageId: $messageId")
                val log = logs.firstOrNull()
                _logEntity.value = log

                log?.let {
                    android.util.Log.d("MessageLogActivity", "Log found - Status: ${it.responseStatusCode}, Model: ${it.modelUsed}")
                    updateInfoCard(it)
                } ?: run {
                    android.util.Log.d("MessageLogActivity", "No log found for messageId: $messageId")
                }
            } catch (e: Exception) {
                android.util.Log.e("MessageLogActivity", "Error loading log: ${e.message}", e)
            }
        }
    }

    private fun updateInfoCard(log: MessageLogEntity) {
        try {
            binding.textStatusCode.text = "${log.responseStatusCode}"
            binding.textStatusCode.setTextColor(
                if (log.responseStatusCode == 200) getColor(com.example.chat.R.color.miku_success)
                else getColor(com.example.chat.R.color.morandi_error)
            )

            binding.textModel.text = log.modelUsed
            binding.textProcessingTime.text = "${log.processingTimeMs}ms"
            binding.textTokens.text = "total=${log.tokensUsed}"
            binding.textIntent.text = log.intentType
        } catch (e: Exception) {
            android.util.Log.e("MessageLogActivity", "Error updating info card: ${e.message}", e)
        }
    }

    private class LogPagerAdapter(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount(): Int = 3

        override fun createFragment(position: Int): androidx.fragment.app.Fragment {
            return when (position) {
                0 -> LogContentFragment.newInstance(LogContentFragment.TYPE_REQUEST)
                1 -> LogContentFragment.newInstance(LogContentFragment.TYPE_RESPONSE)
                2 -> ToolCallsFragment()
                else -> throw IllegalArgumentException("Invalid position")
            }
        }
    }

    companion object {
        const val EXTRA_MESSAGE_ID = "message_id"
    }
}