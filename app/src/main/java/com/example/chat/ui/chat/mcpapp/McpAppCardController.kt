package com.example.chat.ui.chat.mcpapp

import android.webkit.WebView
import com.example.chat.R
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.adapter.MCPAppMessageViewHolder
import com.example.chat.ui.chat.mcpapp.host.McpAppRestorer
import com.example.chat.ui.chat.mcpapp.state.McpAppCardPrefs
import com.example.chat.ui.chat.mcpapp.view.McpAppActionBarView
import com.example.chat.ui.chat.mcpapp.view.McpAppBodyView
import com.example.chat.ui.chat.mcpapp.view.McpAppHeaderView
import com.example.chat.ui.chat.mcpapp.view.McpAppOverlayView

/**
 * MCP App 卡片业务控制器（Step 4 引入）
 *
 * 职责：把 ViewHolder.bind() 中 4 个 button listener 的重复拼装逻辑
 * **集中到一处**，让 ViewHolder 不再在 4 个分支里复制 9 行 `MCPAppFullscreenDialog.show(...)`。
 *
 * 设计：
 * - 每个 ViewHolder 持有一个 controller（懒加载，按 message 创建）
 * - controller 把 button click 翻译为业务意图（onFullscreenClick / onSplitClick / onCloseClick / onRetryClick / onCollapseClick）
 * - 业务细节仍然由 ViewHolder 执行（拼装 dialog 参数、销毁 WebView、状态转移等）
 *   → controller 只是个 "intent dispatcher"，不做完整业务编排
 *   → 完整业务编排（状态机 when(state) 化）留 Step 4b
 *
 * 收益：
 * - 4 个 btnFullscreen.setOnClickListener 重复 → 1 个
 * - 业务拼装位置集中（debug / 修改方便）
 */
class McpAppCardController(
    val message: ChatUiMessage,
    val header: McpAppHeaderView,
    val body: McpAppBodyView,
    val overlays: McpAppOverlayView,
    val actions: McpAppActionBarView,
    val restorer: McpAppRestorer,
    val prefs: McpAppCardPrefs,
    val mcpAppsRenderer: MCPAppsRenderer?,
    val mcpManager: MCPManager?,
    val onReload: ((String, String, String) -> Unit)?,
    val onTtlRenew: ((String) -> Unit)?,
    private val onFullscreenRequested: (() -> Unit)? = null,
    private val onSplitRequested: (() -> Unit)? = null,
    private val onCloseRequested: (() -> Unit)? = null,
    private val onRetryRequested: (() -> Unit)? = null,
    private val onCollapseRequested: (() -> Unit)? = null,
    private val onReconnectAfterCloseRequested: (() -> Unit)? = null,
    private val onReloadAfterExpiredRequested: (() -> Unit)? = null
) {

    /**
     * 全屏按钮点击（被 4 个分支共同调用，原本代码重复 4 次）
     */
    fun onFullscreenClick() {
        onFullscreenRequested?.invoke()
    }

    /**
     * 分屏按钮点击
     */
    fun onSplitClick() {
        onSplitRequested?.invoke()
    }

    /**
     * 关闭按钮点击（用户主动关闭）
     */
    fun onCloseClick() {
        onCloseRequested?.invoke()
    }

    /**
     * 重试按钮点击（错误状态）
     */
    fun onRetryClick() {
        onRetryRequested?.invoke()
    }

    /**
     * 折叠/展开按钮点击
     */
    fun onCollapseClick() {
        onCollapseRequested?.invoke()
    }

    /**
     * 已关闭蒙版上"重新连接"按钮点击（btnClose 图标变为刷新后）
     */
    fun onReconnectAfterCloseClick() {
        onReconnectAfterCloseRequested?.invoke()
    }

    /**
     * 已过期蒙版上"重新加载"按钮点击（btnClose 图标变为刷新后）
     */
    fun onReloadAfterExpiredClick() {
        onReloadAfterExpiredRequested?.invoke()
    }

    /**
     * 工厂方法：从 ViewHolder 创建 controller
     * 注：Step 4a 阶段暂不接入 — controller 作为"未来 intent 入口"框架保留。
     *     Step 4b 会把 ViewHolder 字段改为 internal 并接入此方法。
     *     当前 bind() 直接调用 ViewHolder.wireFullscreenButton() 等方法。
     */
    companion object {
        // 占位：Step 4b 启用
        @Suppress("unused")
        fun createStub(): McpAppCardController? = null
    }
}
