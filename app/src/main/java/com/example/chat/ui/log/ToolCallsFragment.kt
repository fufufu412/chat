package com.example.chat.ui.log

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ToolCallsFragment : Fragment() {

    private var recyclerView: RecyclerView? = null
    private var textNoToolCalls: View? = null
    private var progressBar: View? = null
    private var adapter: ToolCallAdapter? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_tool_calls, container, false)
        recyclerView = view.findViewById(R.id.recyclerToolCalls)
        textNoToolCalls = view.findViewById(R.id.textNoToolCalls)
        progressBar = view.findViewById(R.id.progressTool)
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = ToolCallAdapter()
        recyclerView?.layoutManager = LinearLayoutManager(requireContext())
        recyclerView?.adapter = adapter
        // 隐藏滚动条
        recyclerView?.isVerticalScrollBarEnabled = false
        recyclerView?.overScrollMode = android.view.View.OVER_SCROLL_NEVER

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
                        displayToolCalls(log)
                    }
                }
            }
        }
    }

    private fun displayToolCalls(log: com.example.chat.infra.storage.MessageLogEntity) {
        progressBar?.isVisible = true
        recyclerView?.isVisible = false
        textNoToolCalls?.isVisible = false

        viewLifecycleOwner.lifecycleScope.launch {
            val toolCalls = withContext(Dispatchers.IO) {
                try {
                    log.toolCallsJson?.let { json ->
                        if (json.isNotBlank()) {
                            Gson().fromJson(json, Array<ResponseToolCall>::class.java).toList()
                        } else {
                            emptyList()
                        }
                    } ?: emptyList()
                } catch (e: Exception) {
                    Log.e("ToolCallsFragment", "Error parsing tool calls: ${e.message}", e)
                    emptyList()
                }
            }

            progressBar?.isVisible = false

            if (toolCalls.isEmpty()) {
                textNoToolCalls?.isVisible = true
                recyclerView?.isVisible = false
            } else {
                textNoToolCalls?.isVisible = false
                recyclerView?.isVisible = true
                adapter?.submitList(toolCalls)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        recyclerView = null
        textNoToolCalls = null
        progressBar = null
        adapter = null
    }

    private class ToolCallAdapter : RecyclerView.Adapter<ToolCallViewHolder>() {
        private var toolCalls: List<ResponseToolCall> = emptyList()

        fun submitList(list: List<ResponseToolCall>) {
            toolCalls = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ToolCallViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_tool_call, parent, false)
            return ToolCallViewHolder(view)
        }

        override fun onBindViewHolder(holder: ToolCallViewHolder, position: Int) {
            holder.bind(toolCalls[position])
        }

        override fun getItemCount(): Int = toolCalls.size
    }

    private class ToolCallViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textToolName: android.widget.TextView = itemView.findViewById(R.id.textToolName)
        private val textToolArguments: android.widget.TextView = itemView.findViewById(R.id.textToolArguments)
        private val textToolResult: android.widget.TextView = itemView.findViewById(R.id.textToolResult)
        private val progressTool: android.widget.ProgressBar = itemView.findViewById(R.id.progressTool)
        private val iconSuccess: android.widget.ImageView = itemView.findViewById(R.id.iconToolSuccess)
        private val iconError: android.widget.ImageView = itemView.findViewById(R.id.iconToolError)

        fun bind(toolCall: ResponseToolCall) {
            textToolName.text = toolCall.name
            textToolArguments.text = formatJson(toolCall.arguments)
            textToolResult.visibility = View.GONE
            progressTool.visibility = View.GONE
            iconSuccess.visibility = View.GONE
            iconError.visibility = View.GONE
        }

        private fun formatJson(json: String): String {
            return try {
                val parsed = com.google.gson.JsonParser.parseString(json)
                com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(parsed)
            } catch (e: Exception) {
                json
            }
        }
    }
}
