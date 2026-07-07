package com.example.chat.ui.chat.mcpapp.view

import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import com.example.chat.R

/**
 * MCP App 卡片 Header 区域
 *
 * 职责：管理"标题栏"的展示与折叠按钮
 * - 整个 header 可见性
 * - 应用名称
 * - 折叠/展开按钮的图标、旋转角度与点击回调
 *
 * 持有视图：
 * - headerContainer（Chrome 风格 window dots + 标题 + 4 个按钮的横向 LinearLayout）
 * - textAppName
 * - btnCollapse
 */
class McpAppHeaderView(
    private val headerContainer: View,
    private val textAppName: TextView,
    private val btnCollapse: ImageButton
) {

    fun setVisible(visible: Boolean) {
        headerContainer.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun setTitle(text: String) {
        textAppName.text = text
    }

    fun setCollapsed(collapsed: Boolean) {
        updateCollapseButtonVisual(btnCollapse, collapsed)
    }

    fun setOnCollapseClick(action: (Boolean) -> Unit) {
        // 用 tag 记录当前 collapsed 状态（避免持可变状态）
        btnCollapse.setTag(R.id.tag_collapse_state, false)
        btnCollapse.setOnClickListener {
            val current = btnCollapse.getTag(R.id.tag_collapse_state) as? Boolean ?: false
            val newState = !current
            btnCollapse.setTag(R.id.tag_collapse_state, newState)
            updateCollapseButtonVisual(btnCollapse, newState)
            action(newState)
        }
    }

    private fun updateCollapseButtonVisual(btn: ImageButton, collapsed: Boolean) {
        if (collapsed) {
            btn.setImageResource(R.drawable.ic_expand_more)
            btn.rotation = 0f  // 朝下：点击展开
            btn.contentDescription = "展开"
        } else {
            btn.setImageResource(R.drawable.ic_expand_more)
            btn.rotation = 180f  // 朝上：点击收起
            btn.contentDescription = "收起"
        }
    }
}
