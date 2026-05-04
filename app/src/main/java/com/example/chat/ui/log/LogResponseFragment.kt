package com.example.chat.ui.log

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.databinding.FragmentLogResponseBinding
import kotlinx.coroutines.launch

/**
 * 显示响应日志的 Fragment
 */
class LogResponseFragment : Fragment() {

    private var _binding: FragmentLogResponseBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLogResponseBinding.inflate(inflater, container, false)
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
            binding.textStatus.text = "-"
            binding.textSummary.text = "无数据"
            binding.textBody.text = ""
            return
        }

        binding.textStatus.text = "${log.responseStatusCode}"

        // 显示响应摘要
        val summary = log.responseSummary
        if (!summary.isNullOrBlank()) {
            binding.textSummary.text = summary
        } else {
            binding.textSummary.text = "无摘要"
        }

        // 显示响应体（如果有）
        val responseBody = log.responseBody
        if (!responseBody.isNullOrBlank()) {
            binding.textBody.text = formatJson(responseBody)
        } else {
            binding.textBody.text = "无响应体"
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