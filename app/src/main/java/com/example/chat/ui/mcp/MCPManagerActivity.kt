package com.example.chat.ui.mcp

import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.protocol.ConnectionState
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.MCPServerConfig
import com.example.chat.core.protocol.MCPTool
import com.example.chat.core.protocol.TransportType
import com.example.chat.databinding.ActivityMcpManagerBinding
import com.example.chat.databinding.ItemMcpServerBinding
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MCPManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMcpManagerBinding

    @Inject
    lateinit var mcpManager: MCPManager

    private val serverAdapter = MCPServerAdapter()

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMcpManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        hideStatusBar()

        setupToolbar()
        setupUI()
        observeState()

        // Load saved servers
        loadServers()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun hideStatusBar() {
        window.insetsController?.let { controller ->
            controller.hide(android.view.WindowInsets.Type.statusBars())
            controller.systemBarsBehavior =
                android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            title = "MCP 配置"
        }
    }

    private fun setupUI() {
        binding.recyclerServers.apply {
            layoutManager = LinearLayoutManager(this@MCPManagerActivity)
            adapter = serverAdapter
        }

        binding.btnAddServer.setOnClickListener {
            showAddServerDialog()
        }

        // Hide Connect All and Disconnect All buttons - not needed in one-time connection model
        binding.btnConnectAll.visibility = View.GONE
        binding.btnDisconnectAll.visibility = View.GONE
    }

    private fun observeState() {
        lifecycleScope.launch {
            mcpManager.servers.collectLatest { servers ->
                serverAdapter.submitList(servers)
                updateServerCount(servers.size)
            }
        }

        lifecycleScope.launch {
            mcpManager.connectionStates.collectLatest { states ->
                serverAdapter.updateConnectionStates(states)
            }
        }
    }

    private fun loadServers() {
        val savedServers = com.example.chat.infra.storage.SecureStorage(
            applicationContext
        ).getMCPServers()
        mcpManager.loadServers(savedServers)
    }

    private fun saveServers() {
        val servers = mcpManager.servers.value
        com.example.chat.infra.storage.SecureStorage(
            applicationContext
        ).saveMCPServers(servers)
    }

    private fun updateServerCount(count: Int) {
        binding.textServerCount.text = "服务器数量: $count"
    }

    private fun showAddServerDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_add_mcp_server, null)
        val editName = dialogView.findViewById<EditText>(R.id.editServerName)
        val editUrl = dialogView.findViewById<EditText>(R.id.editServerUrl)
        val editToken = dialogView.findViewById<EditText>(R.id.editAuthToken)
        val radioGroup = dialogView.findViewById<RadioGroup>(R.id.radioGroupTransport)

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("添加 MCP 服务器")
            .setView(dialogView)
            .setPositiveButton("添加") { _, _ ->
                val name = editName.text.toString().trim()
                val url = editUrl.text.toString().trim()
                val token = editToken.text.toString().trim().takeIf { it.isNotEmpty() }
                val transportType = when (radioGroup.checkedRadioButtonId) {
                    R.id.radioHttpStreamable -> TransportType.HTTP_STREAMABLE
                    R.id.radioHttpSSE -> TransportType.HTTP_SSE
                    else -> TransportType.HTTP_STREAMABLE
                }
                if (name.isNotBlank() && url.isNotBlank()) {
                    addServer(name, url, transportType, token)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun addServer(name: String, url: String, transportType: TransportType = TransportType.HTTP_STREAMABLE, authToken: String? = null) {
        val server = MCPServerConfig(
            name = name,
            url = url,
            transportType = transportType,
            authToken = authToken,
            enabled = true,
            tools = emptyList()  // Tools will be fetched on demand
        )
        mcpManager.addServer(server)
        saveServers()
        // No auto-connect - user will click "Test & Fetch Tools" when ready
    }

    /**
     * One-time connection to test and fetch tools from MCP server
     * Tools are saved to database after successful fetch
     */
    private suspend fun testAndFetchTools(server: MCPServerConfig) {
        // Show connecting state
        mcpManager.updateConnectionState(server.id, ConnectionState.Connecting)

        val result = mcpManager.connectAndFetchTools(server.id)

        if (result.success) {
            // Update server config with fetched tools and save
            val updatedServer = mcpManager.servers.value.find { it.id == server.id }
            if (updatedServer != null) {
                mcpManager.updateServerWithTools(server.id, updatedServer.tools)
                saveServers()
            }
            Snackbar.make(binding.root, "工具获取成功: ${result.toolCount} 个工具", Snackbar.LENGTH_SHORT).show()
        } else {
            mcpManager.updateConnectionState(server.id, ConnectionState.Error(result.message ?: "连接失败"))
            Snackbar.make(binding.root, "连接失败: ${result.message}", Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun deleteServer(serverId: String) {
        mcpManager.removeServer(serverId)
        saveServers()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /**
     * MCP Server adapter
     */
    inner class MCPServerAdapter : androidx.recyclerview.widget.RecyclerView.Adapter<MCPServerAdapter.ViewHolder>() {

        private var servers: List<MCPServerConfig> = emptyList()
        private var connectionStates: Map<String, ConnectionState> = emptyMap()
        private val expandedItems = mutableSetOf<String>()

        fun submitList(newServers: List<MCPServerConfig>) {
            servers = newServers
            notifyDataSetChanged()
        }

        fun updateConnectionStates(states: Map<String, ConnectionState>) {
            connectionStates = states
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemMcpServerBinding.inflate(
                layoutInflater, parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(servers[position])
        }

        override fun getItemCount(): Int = servers.size

        inner class ViewHolder(
            private val binding: ItemMcpServerBinding
        ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(binding.root) {

            fun bind(server: MCPServerConfig) {
                binding.textServerName.text = server.name
                binding.textServerUrl.text = server.url

                val state = connectionStates[server.id] ?: ConnectionState.Disconnected
                val toolCount = server.tools.size

                binding.textConnectionStatus.text = when {
                    state is ConnectionState.Connecting -> "连接中..."
                    state is ConnectionState.Error -> "错误: ${state.message}"
                    toolCount > 0 -> "已保存 $toolCount 个工具"
                    else -> "未获取工具 (点击测试连接)"
                }
                binding.textConnectionStatus.setTextColor(
                    when (state) {
                        is ConnectionState.Connecting -> getColor(R.color.pixel_gold)
                        is ConnectionState.Error -> getColor(R.color.pixel_red)
                        else -> if (toolCount > 0) getColor(R.color.pixel_green) else getColor(R.color.pixel_gray)
                    }
                )

                // Expand/Collapse state
                val isExpanded = expandedItems.contains(server.id)
                binding.layoutToolsContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
                binding.iconExpand.rotation = if (isExpanded) 180f else 0f

                // Header click - toggle expand/collapse
                binding.layoutServerHeader.setOnClickListener {
                    if (expandedItems.contains(server.id)) {
                        expandedItems.remove(server.id)
                        binding.layoutToolsContainer.visibility = View.GONE
                        binding.iconExpand.animate().rotation(0f).setDuration(200).start()
                    } else {
                        expandedItems.add(server.id)
                        binding.layoutToolsContainer.visibility = View.VISIBLE
                        binding.iconExpand.animate().rotation(180f).setDuration(200).start()
                    }
                }

                binding.btnConnect.setOnClickListener {
                    lifecycleScope.launch {
                        testAndFetchTools(server)
                    }
                }
                binding.btnConnect.text = "连接"

                binding.btnDelete.setOnClickListener {
                    AlertDialog.Builder(this@MCPManagerActivity, R.style.PixelDialog)
                        .setTitle("删除服务器")
                        .setMessage("确定要删除 ${server.name} 吗？")
                        .setPositiveButton("删除") { _, _ ->
                            deleteServer(server.id)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }

                // Show tools from server config (persisted tools, not dependent on connection)
                binding.chipGroupTools.removeAllViews()
                if (server.tools.isNotEmpty()) {
                    server.tools.forEach { tool ->
                        val chip = Chip(this@MCPManagerActivity).apply {
                            text = tool.name
                            isCheckable = false
                            setOnClickListener {
                                showToolDetailDialog(tool)
                            }
                            setOnLongClickListener {
                                Snackbar.make(binding.root, tool.description, Snackbar.LENGTH_SHORT).show()
                                true
                            }
                        }
                        binding.chipGroupTools.addView(chip)
                    }
                }
                binding.chipGroupTools.visibility = if (server.tools.isNotEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    /**
     * Show detailed information about a tool in a dialog
     */
    private fun showToolDetailDialog(tool: MCPTool) {
        val inputSchemaStr = try {
            Gson().toJson(tool.inputSchema)
        } catch (e: Exception) {
            tool.inputSchema.toString()
        }

        val outputSchemaStr = try {
            Gson().toJson(tool.outputSchema)
        } catch (e: Exception) {
            tool.outputSchema.toString()
        }

        val dialogView = layoutInflater.inflate(R.layout.dialog_tool_detail, null)
        val textName = dialogView.findViewById<TextView>(R.id.textToolName)
        val textId = dialogView.findViewById<TextView>(R.id.textToolId)
        val textDesc = dialogView.findViewById<TextView>(R.id.textToolDescription)
        val textInputSchema = dialogView.findViewById<TextView>(R.id.textInputSchema)
        val textOutputSchema = dialogView.findViewById<TextView>(R.id.textOutputSchema)

        textName.text = tool.name
        textId.text = tool.id
        textDesc.text = tool.description
        textInputSchema.text = formatJson(inputSchemaStr)
        textOutputSchema.text = formatJson(outputSchemaStr)

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("工具详情")
            .setView(dialogView)
            .setPositiveButton("确定", null)
            .show()
    }

    /**
     * Format JSON string for better readability
     */
    private fun formatJson(jsonStr: String): String {
        return try {
            val jsonObject = Gson().fromJson(jsonStr, JsonObject::class.java)
            Gson().toJson(Gson().fromJson(jsonObject, JsonObject::class.java))
        } catch (e: Exception) {
            jsonStr
        }
    }
}
