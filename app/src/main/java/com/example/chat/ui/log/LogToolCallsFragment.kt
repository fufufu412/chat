package com.example.chat.ui.log

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.databinding.FragmentLogToolCallsBinding
import kotlinx.coroutines.launch

/**
 * 显示工具调用日志的 Fragment
 */
class LogToolCallsFragment : Fragment() {

    private var _binding: FragmentLogToolCallsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLogToolCallsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as? MessageLogActivity
        if (activity != null) {
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    launch {
                        activity.currentLogIndexFlow.collect {
                            updateContent(activity.currentLog)
                        }
                    }
                }
            }
        }
    }

    private fun updateContent(log: com.example.chat.infra.storage.MessageLogEntity?) {
        if (log == null) {
            binding.textSummary.text = "无数据"
            binding.textDetails.text = ""
            return
        }

        // 显示工具调用摘要
        val summary = log.toolCallSummary
        if (!summary.isNullOrBlank()) {
            binding.textSummary.text = summary
        } else {
            binding.textSummary.text = "无工具调用"
        }

        // 显示工具调用详情（如果有）
        val toolCallsJson = log.toolCallsJson
        if (!toolCallsJson.isNullOrBlank()) {
            binding.textDetails.text = formatJson(toolCallsJson)
        } else {
            binding.textDetails.text = "无详细数据"
        }
    }

    private fun formatJson(json: String): String {
        return try {
            val sb = StringBuilder()
            var indent = 0
            for (char in json) {
                when (char) {
                    '{', '[' -> {
                        sb.append(char).append('\n')
                        indent++
                        repeat(indent) { sb.append("  ") }
                    }
                    '}', ']' -> {
                        sb.append('\n')
                        indent--
                        repeat(indent) { sb.append("  ") }
                        sb.append(char)
                    }
                    ',' -> {
                        sb.append(char).append('\n')
                        repeat(indent) { sb.append("  ") }
                    }
                    else -> sb.append(char)
                }
            }
            sb.toString()
        } catch (e: Exception) {
            json
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}