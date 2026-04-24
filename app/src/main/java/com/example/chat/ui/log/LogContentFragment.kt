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
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LogContentFragment : Fragment() {

    private var _binding: FragmentLogContentBinding? = null
    private val binding get() = _binding!!

    private var contentType: Int = TYPE_REQUEST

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
                activity.logEntityFlow.collect { log ->
                    if (log != null) {
                        displayContent(log)
                    }
                }
            }
        }
    }

    private fun displayContent(log: com.example.chat.infra.storage.MessageLogEntity) {
        binding.textBody.text = "加载中..."
        binding.progressBar.visibility = View.VISIBLE

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val (title, headers, body) = withContext(Dispatchers.IO) {
                    val titleText = when (contentType) {
                        TYPE_REQUEST -> "请求信息 (Round ${log.roundIndex})"
                        TYPE_RESPONSE -> "响应摘要"
                        else -> ""
                    }
                    // Headers now show basic request info
                    val headersText = buildString {
                        append("Method: ${log.requestMethod}\n")
                        append("URL: ${log.requestUrl}\n")
                        append("Model: ${log.modelUsed}\n")
                        append("Status: ${log.responseStatusCode}\n")
                        append("Tokens: ${log.tokensUsed}\n")
                        append("Time: ${log.processingTimeMs}ms\n")
                        append("Intent: ${log.intentType}\n")
                        log.toolCallSummary?.let {
                            append("Tools: $it\n")
                        }
                    }
                    // Body shows response summary or tool call details
                    val bodyText = when (contentType) {
                        TYPE_REQUEST -> {
                            // Show tool call details if available
                            log.toolCallsJson?.let { toolCallsJson ->
                                try {
                                    val toolCalls = Gson().fromJson(toolCallsJson, Array<com.example.chat.core.response.ResponseToolCall>::class.java)
                                    buildString {
                                        append("Tool Calls (${toolCalls.size}):\n\n")
                                        toolCalls.forEachIndexed { index, tc ->
                                            append("[$index] ${tc.name}\n")
                                            append("   ID: ${tc.id}\n")
                                            append("   Arguments: ${tc.arguments}\n")
                                            tc.result?.let { result ->
                                                append("   Result: $result\n")
                                            }
                                            append("\n")
                                        }
                                    }
                                } catch (e: Exception) {
                                    toolCallsJson
                                }
                            } ?: "No tool calls"
                        }
                        TYPE_RESPONSE -> log.responseSummary ?: "No response summary"
                        else -> ""
                    }
                    Triple(titleText, headersText, bodyText)
                }

                binding.textSectionTitle.text = title
                binding.textHeaders.text = headers
                binding.textBody.text = body
            } catch (e: Exception) {
                Log.e("LogContentFragment", "Error in displayContent: ${e.message}", e)
                binding.textBody.text = "Error: ${e.message}"
            } finally {
                binding.progressBar.visibility = View.GONE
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