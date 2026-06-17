package com.example.chat.ui.chat.tools

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.example.chat.R
import com.example.chat.ui.chat.ChatUiState
import com.example.chat.ui.chat.ToolCallInfo
import com.example.chat.ui.common.ToastTop
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.gson.GsonBuilder

/**
 * 工具面板状态渲染委托。
 *
 * 单一职责：
 * - 渲染工具 chip 列表（toolsContainer / chipGroupTools）
 * - 渲染底部工具调用面板（toolCallsContainer / toolCallsList）
 * - 格式化工具参数 JSON
 * - 提供 toolsContainer 展开/收起的 fadeIn/fadeOut
 *
 * 不持有 ViewModel 或 Activity 引用，通过回调通知外部工具切换事件。
 */
class ToolPanelController(
    private val toolsContainer: View,
    private val chipGroupTools: ChipGroup,
    private val toolCallsContainer: View,
    private val toolCallsProgress: ProgressBar,
    private val toolCallsList: LinearLayout,
    private val inflater: LayoutInflater,
    private val onToggleTool: (String) -> Unit
) {

    companion object {
        // 复用 Gson 实例，避免 formatJsonConcise 每次创建新实例
        private val CONCISE_GSON = GsonBuilder().create()
    }

    /** 变化检测 hash：tools 列表未变时跳过 rebuild，减少流式输出期间的不必要分配 */
    private var lastToolsHash = 0

    /**
     * 更新工具 chip 列表 + toolsContainer 展开/收起。
     *
     * 在 Activity.updateUI 中调用。
     */
    fun update(state: ChatUiState) {
        // Tools panel 展开/收起
        if (state.isToolsExpanded) {
            toolsContainer.visibility = View.VISIBLE
            toolsContainer.alpha = 0f
            toolsContainer.animate().alpha(1f).setDuration(200).start()
        } else {
            toolsContainer.animate().alpha(0f).setDuration(150).withEndAction {
                toolsContainer.visibility = View.GONE
            }.start()
        }
        updateToolsChips(state)
    }

    /**
     * 更新底部工具调用面板。
     *
     * 灵动岛显示已统一由多任务堆叠系统驱动，
     * 此方法仅负责隐藏底部旧面板，不再直接操作灵动岛。
     */
    fun updateToolCallsPanel(state: ChatUiState) {
        // Always hide the bottom panel - we only show in the Live Island now
        toolCallsContainer.animate().alpha(0f).setDuration(150).withEndAction {
            toolCallsContainer.visibility = View.GONE
        }.start()
    }

    /**
     * 格式化 JSON 参数为简洁的 key: value 对。
     *
     * 在 updateToolCallView 中使用，将 {"key": "value", ...} 格式化为 "key: value, ..."
     */
    fun formatJsonConcise(json: String): String {
        return try {
            val parsed = CONCISE_GSON.fromJson(json, Map::class.java)
            parsed.entries.joinToString(", ") { "${it.key}: ${it.value}" }
        } catch (e: Exception) {
            json
        }
    }

    private fun updateToolsChips(state: ChatUiState) {
        // 变化检测：tools 列表未变时跳过重建，减少流式输出期间的不必要分配
        val currentHash = state.availableTools.map { it.tool.name to it.enabled }.hashCode()
        if (currentHash == lastToolsHash) return
        lastToolsHash = currentHash

        chipGroupTools.removeAllViews()

        if (state.availableTools.isEmpty()) {
            val emptyChip = Chip(chipGroupTools.context).apply {
                text = "无可用工具"
                isCheckable = false
                isClickable = false
            }
            chipGroupTools.addView(emptyChip)
            return
        }

        state.availableTools.forEach { toolWithEnabled ->
            val tool = toolWithEnabled.tool
            val chip = Chip(chipGroupTools.context).apply {
                text = tool.name
                isCheckable = true
                isChecked = state.enabledToolIds.contains(tool.name)
                setOnCheckedChangeListener { _, _ ->
                    onToggleTool(tool.name)
                }
                // Show description in tooltip
                setOnLongClickListener {
                    ToastTop.show(chipGroupTools, tool.description)
                    true
                }
            }
            chipGroupTools.addView(chip)
        }
    }

    private fun updateToolCallView(view: View, info: ToolCallInfo) {
        val textToolName = view.findViewById<TextView>(R.id.textToolName)
        val textToolArguments = view.findViewById<TextView>(R.id.textToolArguments)
        textToolName.text = info.name
        textToolArguments.text = formatJsonConcise(info.arguments)
    }
}
