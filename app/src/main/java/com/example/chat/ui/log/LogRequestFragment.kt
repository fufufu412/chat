package com.example.chat.ui.log

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.chat.R
import com.example.chat.databinding.FragmentLogRequestBinding
import kotlinx.coroutines.launch

/**
 * 显示请求日志的 Fragment
 */
class LogRequestFragment : Fragment() {

    private var _binding: FragmentLogRequestBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLogRequestBinding.inflate(inflater, container, false)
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
            binding.textUrl.text = "-"
            binding.textMethod.text = "-"
            binding.textBody.text = "无数据"
            return
        }

        binding.textUrl.text = log.requestUrl
        binding.textMethod.text = log.requestMethod

        // 显示请求体（如果有）
        val requestBody = log.requestBody
        if (!requestBody.isNullOrBlank()) {
            binding.textBody.text = formatJson(requestBody)
        } else {
            binding.textBody.text = "无请求体"
        }
    }

    private fun formatJson(json: String): String {
        return try {
            // 简单的 JSON 格式化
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