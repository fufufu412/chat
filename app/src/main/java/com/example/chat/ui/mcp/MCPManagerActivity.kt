package com.example.chat.ui.mcp

import android.os.Bundle
import android.view.MenuItem
import android.view.View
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
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import com.google.gson.JsonObject
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MCPManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMcpManagerBinding

    @Inject
    lateinit var mcpManager: MCPManager

    @Inject
    lateinit var secureStorage: SecureStorage

    private val serverAdapter = MCPServerAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMcpManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupUI()
        observeState()

        // Load saved servers
        loadServers()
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

            // 滚动时关闭滑开的项
            addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                    if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING) {
                        serverAdapter.closeCurrentSwiped()
                    }
                }
            })
        }

        binding.btnAddServer.setOnClickListener {
            showAddServerDialog()
        }

        // Hide Connect All and Disconnect All buttons - not needed in one-time connection model
        binding.btnConnectAll.visibility = View.GONE
        binding.btnDisconnectAll.visibility = View.GONE

        // 点击任意位置关闭滑开的编辑/删除按钮
        binding.coordinatorLayout.setOnTouchListener { _, event ->
            if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                if (serverAdapter.hasSwipedItem()) {
                    serverAdapter.closeCurrentSwiped()
                    true  // 消费事件，防止触发其他点击
                } else {
                    false
                }
            } else {
                false
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            mcpManager.servers.collectLatest { servers ->
                serverAdapter.submitList(servers)
            }
        }

        lifecycleScope.launch {
            mcpManager.connectionStates.collectLatest { states ->
                serverAdapter.updateConnectionStates(states)
            }
        }
    }

    private fun loadServers() {
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
    }

    private fun saveServers() {
        val servers = mcpManager.servers.value
        secureStorage.saveMCPServers(servers)
    }

    /**
     * 更新服务器连接状态并刷新缓存 TTL
     */
    private fun updateServerStatusWithTTL(serverId: String, success: Boolean) {
        val currentTime = System.currentTimeMillis()
        secureStorage.updateMCPServerStatus(
            serverId = serverId,
            success = success,
            time = currentTime
        )
    }

    private fun showAddServerDialog() {
        ModernDialogHelper.showMcpServerDialog(
            context = this,
            title = "添加 MCP 服务器",
            onConfirm = { name, url, transportType, token ->
                if (name.isNotBlank() && url.isNotBlank()) {
                    addServer(name, url, transportType, token)
                }
            }
        )
    }

    private fun showEditServerDialog(server: MCPServerConfig) {
        ModernDialogHelper.showMcpServerEditDialog(
            context = this,
            title = "编辑 MCP 服务器",
            server = server,
            onConfirm = { name, url, transportType, token ->
                if (name.isNotBlank() && url.isNotBlank()) {
                    updateServer(server.id, name, url, transportType, token)
                }
            }
        )
    }

    private fun addServer(name: String, url: String, transportType: TransportType = TransportType.HTTP_STREAMABLE, authToken: String? = null) {
        val server = MCPServerConfig(
            name = name,
            url = url,
            transportType = transportType,
            authToken = authToken,
            enabled = true,
            tools = emptyList()
        )
        mcpManager.addServer(server)
        saveServers()
    }

    private fun updateServer(serverId: String, name: String, url: String, transportType: TransportType, authToken: String?) {
        val currentServer = mcpManager.servers.value.find { it.id == serverId }
        if (currentServer != null) {
            // 检查 URL 或 transportType 是否变化，如果变化则重置连接状态
            val urlChanged = currentServer.url != url
            val transportChanged = currentServer.transportType != transportType
            val tokenChanged = currentServer.authToken != authToken

            val updatedServer = currentServer.copy(
                name = name,
                url = url,
                transportType = transportType,
                authToken = authToken,
                // 如果关键配置变化，重置连接状态和工具
                tools = if (urlChanged || transportChanged || tokenChanged) emptyList() else currentServer.tools,
                lastConnectSuccess = if (urlChanged || transportChanged || tokenChanged) true else currentServer.lastConnectSuccess,
                lastConnectTime = if (urlChanged || transportChanged || tokenChanged) null else currentServer.lastConnectTime
            )
            mcpManager.removeServer(serverId)
            mcpManager.addServer(updatedServer)
            saveServers()

            // 如果配置变化，清除工具缓存
            if (urlChanged || transportChanged || tokenChanged) {
                secureStorage.clearMCPTools(serverId)
            }
        }
    }

    /**
     * One-time connection to test and fetch tools from MCP server
     * 连接成功或失败时更新缓存状态并刷新 TTL
     */
    private suspend fun testAndFetchTools(server: MCPServerConfig) {
        mcpManager.updateConnectionState(server.id, ConnectionState.Connecting)

        val result = mcpManager.connectAndFetchTools(server.id)

        if (result.success) {
            val updatedServer = mcpManager.servers.value.find { it.id == server.id }
            if (updatedServer != null) {
                mcpManager.updateServerWithTools(server.id, updatedServer.tools)
                saveServers()
            }
            // 更新缓存状态并刷新 TTL
            updateServerStatusWithTTL(server.id, success = true)
            Snackbar.make(binding.root, "工具获取成功: ${result.toolCount} 个工具", Snackbar.LENGTH_SHORT).show()
        } else {
            mcpManager.updateConnectionState(server.id, ConnectionState.Error(result.message ?: "连接失败"))
            // 更新缓存状态并刷新 TTL（失败也要记录，避免频繁重试）
            updateServerStatusWithTTL(server.id, success = false)
            // 清除工具缓存
            secureStorage.clearMCPTools(server.id)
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
     * MCP Server adapter with swipe gesture support
     */
    inner class MCPServerAdapter : androidx.recyclerview.widget.RecyclerView.Adapter<MCPServerAdapter.ViewHolder>() {

        private var servers: List<MCPServerConfig> = emptyList()
        private var connectionStates: Map<String, ConnectionState> = emptyMap()
        private var currentSwipedHolder: ViewHolder? = null

        fun submitList(newServers: List<MCPServerConfig>) {
            servers = newServers
            notifyDataSetChanged()
        }

        fun updateConnectionStates(states: Map<String, ConnectionState>) {
            connectionStates = states
            notifyDataSetChanged()
        }

        fun closeCurrentSwiped() {
            currentSwipedHolder?.resetSwipe()
            currentSwipedHolder = null
        }

        fun hasSwipedItem(): Boolean = currentSwipedHolder != null

        fun setSwipedHolder(holder: ViewHolder) {
            if (currentSwipedHolder != null && currentSwipedHolder != holder) {
                currentSwipedHolder?.resetSwipe()
            }
            currentSwipedHolder = holder
        }

        fun clearSwipedHolder() {
            currentSwipedHolder = null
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

            private val swipeThreshold: Float
            private var isSwipedOpen = false
            private var currentServer: MCPServerConfig? = null

            init {
                val density = itemView.context.resources.displayMetrics.density
                swipeThreshold = 112f * density  // 56dp * 2 = 112dp for edit + delete buttons
            }

            fun bind(server: MCPServerConfig) {
                currentServer = server
                binding.textServerName.text = server.name
                binding.textServerUrl.text = server.url

                val state = connectionStates[server.id] ?: ConnectionState.Disconnected
                val toolCount = server.tools.size

                binding.textConnectionStatus.text = when {
                    state is ConnectionState.Connecting -> "连接中..."
                    state is ConnectionState.Error -> "错误: ${state.message}"
                    toolCount > 0 -> "已保存 $toolCount 个工具"
                    !server.lastConnectSuccess -> "连接失败"
                    else -> "未获取工具"
                }
                binding.textConnectionStatus.setTextColor(
                    when (state) {
                        is ConnectionState.Connecting -> getColor(R.color.pixel_gold)
                        is ConnectionState.Error -> getColor(R.color.pixel_red)
                        else -> when {
                            toolCount > 0 -> getColor(R.color.pixel_green)
                            !server.lastConnectSuccess -> getColor(R.color.pixel_red)
                            else -> getColor(R.color.pixel_gray)
                        }
                    }
                )

                resetSwipeInternal()
                setupSwipeGesture()

                // 编辑按钮
                binding.btnEdit.setOnClickListener {
                    resetSwipe()
                    showEditServerDialog(server)
                }

                // 删除按钮
                binding.btnDelete.setOnClickListener {
                    resetSwipe()
                    ModernDialogHelper.showConfirmDialog(
                        context = this@MCPManagerActivity,
                        title = "删除服务器",
                        message = "确定要删除 ${server.name} 吗？",
                        confirmText = "删除",
                        cancelText = "取消"
                    ) {
                        deleteServer(server.id)
                    }
                }

                // 连接按钮
                binding.btnConnect.setOnClickListener {
                    lifecycleScope.launch {
                        testAndFetchTools(server)
                    }
                }
            }

            private fun setupSwipeGesture() {
                var startX = 0f
                var lastX = 0f
                var isDragging = false

                binding.foregroundContent.setOnTouchListener { view, event ->
                    when (event.action) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            startX = event.rawX
                            lastX = event.rawX
                            isDragging = false
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            val deltaX = event.rawX - lastX
                            val newTranslation = binding.foregroundContent.translationX + deltaX

                            if (newTranslation <= 0 && newTranslation >= -swipeThreshold) {
                                binding.foregroundContent.translationX = newTranslation
                            }

                            if (Math.abs(event.rawX - startX) > 10) {
                                isDragging = true
                            }
                            lastX = event.rawX
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            val currentTranslation = binding.foregroundContent.translationX

                            when {
                                currentTranslation < -swipeThreshold / 4 -> {
                                    binding.foregroundContent.animate()
                                        .translationX(-swipeThreshold)
                                        .setDuration(150)
                                        .start()
                                    isSwipedOpen = true
                                    setSwipedHolder(this)
                                }
                                else -> {
                                    resetSwipe()
                                }
                            }

                            if (!isDragging) {
                                if (isSwipedOpen) {
                                    resetSwipe()
                                } else {
                                    currentServer?.let { server ->
                                        if (server.tools.isNotEmpty()) {
                                            showServerToolsDialog(server)
                                        }
                                    }
                                }
                                view.performClick()
                            }
                            true
                        }
                        android.view.MotionEvent.ACTION_CANCEL -> {
                            if (binding.foregroundContent.translationX < -swipeThreshold / 4) {
                                binding.foregroundContent.animate()
                                    .translationX(-swipeThreshold)
                                    .setDuration(150)
                                    .start()
                                isSwipedOpen = true
                                setSwipedHolder(this)
                            } else {
                                resetSwipe()
                            }
                            true
                        }
                        else -> false
                    }
                }
            }

            private fun resetSwipeInternal() {
                binding.foregroundContent.translationX = 0f
                isSwipedOpen = false
            }

            fun resetSwipe() {
                binding.foregroundContent.animate()
                    .translationX(0f)
                    .setDuration(150)
                    .start()
                isSwipedOpen = false
                clearSwipedHolder()
            }
        }
    }

    /**
     * 显示服务器工具列表弹窗
     */
    private fun showServerToolsDialog(server: MCPServerConfig) {
        ModernDialogHelper.showMcpToolsDialog(
            context = this,
            serverName = server.name,
            tools = server.tools,
            onToolClick = { tool ->
                showToolDetailDialog(tool)
            }
        )
    }

    /**
     * Show detailed information about a tool in a bottom sheet dialog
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

        ModernDialogHelper.showToolDetailDialog(
            context = this,
            toolName = tool.name,
            toolId = tool.id,
            toolDescription = tool.description,
            inputSchema = formatJson(inputSchemaStr),
            outputSchema = formatJson(outputSchemaStr)
        )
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
