package com.example.chat.ui.log

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.databinding.FragmentLogContentBinding
import com.example.chat.infra.logging.ChatLogger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class LogContentFragment : Fragment() {

    private var _binding: FragmentLogContentBinding? = null
    private val binding get() = _binding!!

    private var contentType: Int = TYPE_REQUEST

    @Inject
    lateinit var chatLogger: ChatLogger

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        contentType = arguments?.getInt(ARG_TYPE, TYPE_REQUEST) ?: TYPE_REQUEST
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLogContentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as MessageLogActivity
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 同时监听日志列表和当前索引的变化
                combine(
                    activity.logEntitiesFlow,
                    activity.currentLogIndexFlow
                ) { logs, index ->
                    logs.getOrNull(index)
                }.collect { log ->
                    if (log != null) {
                        displayContent(log)
                    }
                }
            }
        }
    }

    private fun displayContent(log: com.example.chat.infra.storage.MessageLogEntity) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val (headers, body) = withContext(Dispatchers.IO) {
                    // 构建头部信息
                    val headersText = buildString {
                        append("Method: ${log.requestMethod}\n")
                        append("URL: ${log.requestUrl}\n")
                        append("Model: ${log.modelUsed}\n")
                        append("Status: ${log.responseStatusCode}\n")
                        append("Tokens: ${log.tokensUsed}\n")
                        append("Time: ${log.processingTimeMs}ms\n")
                        append("Intent: ${log.intentType}")
                        log.toolCallSummary?.let {
                            append("\nTools: $it")
                        }
                        // Span 层级信息
                        if (log.spanId.isNotEmpty()) {
                            append("\n\n── Span Info ──")
                            append("\nSpanID: ${log.spanId.take(8)}...")
                            log.parentSpanId?.let {
                                append("\nParent: ${it.take(8)}...")
                            }
                            append("\nKind: ${log.spanKind}")
                            append("\nDepth: ${log.depth}")
                        }
                    }

                    // 构建主体内容
                    val bodyText = when (contentType) {
                        TYPE_REQUEST -> displayRequestBody(log)
                        TYPE_RESPONSE -> displayResponseBody(log)
                        else -> "Unknown content type"
                    }

                    Pair(headersText, bodyText)
                }

                binding.textHeaders.text = headers
                binding.textBody.text = body
            } catch (e: Exception) {
                Log.e("LogContentFragment", "Error displaying content: ${e.message}", e)
                binding.textBody.text = "Error: ${e.message}"
            } finally {
                binding.progressBar.visibility = View.GONE
            }
        }
    }

    /**
     * 显示请求体
     */
    private fun displayRequestBody(log: com.example.chat.infra.storage.MessageLogEntity): String {
        val requestBody = log.requestBody
        val toolCallsJson = log.toolCallsJson

        return buildString {
            var hasContent = false

            // 1. 显示请求体
            if (!requestBody.isNullOrBlank()) {
                append("========== Request Body ==========\n\n")
                append(chatLogger.formatJsonForDisplay(requestBody))
                append("\n")
                hasContent = true
            }

            // 2. 显示工具调用详情
            if (!toolCallsJson.isNullOrBlank()) {
                if (hasContent) append("\n")
                append("========== Tool Calls ==========\n\n")
                append(chatLogger.formatJsonForDisplay(toolCallsJson))
                append("\n")
                hasContent = true
            }

            // 3. 如果没有内容
            if (!hasContent) {
                append("No request data available")
            }
        }
    }

    /**
     * 显示响应体
     */
    private fun displayResponseBody(log: com.example.chat.infra.storage.MessageLogEntity): String {
        val responseBody = log.responseBody
        val responseSummary = log.responseSummary

        return buildString {
            var hasContent = false

            // 1. 显示响应摘要
            if (!responseSummary.isNullOrBlank()) {
                append("========== Response Summary ==========\n\n")
                append(responseSummary)
                append("\n")
                hasContent = true
            }

            // 2. 显示完整响应体
            if (!responseBody.isNullOrBlank()) {
                if (hasContent) append("\n")
                append("========== Full Response Body ==========\n\n")
                append(chatLogger.formatJsonForDisplay(responseBody))
                append("\n")
                hasContent = true
            }

            // 3. 如果没有内容
            if (!hasContent) {
                append("No response data available")
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TYPE_REQUEST = 0
        const val TYPE_RESPONSE = 1
        private const val ARG_TYPE = "type"

        fun newInstance(type: Int): LogContentFragment {
            return LogContentFragment().apply {
                arguments = Bundle().apply {
                    putInt(ARG_TYPE, type)
                }
            }
        }
    }
}
