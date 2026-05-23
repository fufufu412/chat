package com.example.chat.infra.service.accessibility

import android.graphics.Rect

/**
 * UI 元素数据类
 * 表示无障碍树中的一个有意义的节点
 */
data class UIElement(
    val index: Int,
    val className: String,
    val text: String?,
    val contentDescription: String?,
    val resourceId: String?,
    val bounds: Rect,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isScrollable: Boolean,
    val isEditable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isFocused: Boolean,
    val isEnabled: Boolean,
    val depth: Int = 0
) {
    /** 显示文本：优先 text，其次 contentDescription */
    val displayText: String
        get() = text?.takeIf { it.isNotBlank() }
            ?: contentDescription?.takeIf { it.isNotBlank() }
            ?: ""

    /** 元素中心点 */
    val centerX: Int get() = bounds.centerX()
    val centerY: Int get() = bounds.centerY()

    /** 是否可交互 */
    val isInteractive: Boolean
        get() = isClickable || isLongClickable || isEditable || isCheckable || isScrollable

    /** 短类名 */
    val shortClassName: String
        get() = className.substringAfterLast(".")

    /**
     * 格式化为 LLM 友好的字符串
     * 示例: [3] Button "搜索" (clickable) [400,100][680,160]
     */
    fun toFormattedString(): String {
        val sb = StringBuilder()
        sb.append("[$index] $shortClassName")

        if (displayText.isNotEmpty()) {
            val truncated = displayText.take(50)
            sb.append(" \"$truncated\"")
            if (displayText.length > 50) sb.append("...")
        }

        val attrs = mutableListOf<String>()
        if (isClickable) attrs.add("clickable")
        if (isEditable) attrs.add("editable")
        if (isScrollable) attrs.add("scrollable")
        if (isCheckable) attrs.add(if (isChecked) "checked" else "checkable")
        if (isLongClickable) attrs.add("long-clickable")
        if (!isEnabled) attrs.add("disabled")

        if (attrs.isNotEmpty()) {
            sb.append(" (${attrs.joinToString(", ")})")
        }

        sb.append(" tap(${centerX},${centerY})")

        // 假搜索框标注：可点击但不可编辑的搜索入口
        val isFakeInput = isClickable && !isEditable &&
            (contentDescription?.contains("搜索") == true ||
                resourceId?.contains("search", ignoreCase = true) == true)
        if (isFakeInput) sb.append(" [点击进入搜索页]")

        return sb.toString()
    }
}

/**
 * UI 树结构
 * 扁平化的元素列表 + 应用/Activity 信息
 */
data class UITree(
    val elements: List<UIElement>,
    val packageName: String,
    val activityName: String,
    val timestamp: Long = System.currentTimeMillis()
) {
    /** 根据索引获取元素 */
    fun getByIndex(index: Int): UIElement? = elements.getOrNull(index)

    /** 查找包含指定文本的元素 */
    fun findByText(text: String, ignoreCase: Boolean = true): List<UIElement> {
        return elements.filter { it.displayText.contains(text, ignoreCase) }
    }

    /** 查找指定资源 ID 的元素 */
    fun findByResourceId(resourceId: String): UIElement? {
        return elements.find { it.resourceId?.contains(resourceId) == true }
    }

    /** 所有可点击元素 */
    fun getClickableElements(): List<UIElement> {
        return elements.filter { it.isClickable && it.isEnabled }
    }

    /** 所有可编辑元素 */
    fun getEditableElements(): List<UIElement> {
        return elements.filter { it.isEditable && it.isEnabled }
    }

    /**
     * 格式化为 LLM prompt 文本
     * @param onlyInteractive true=只输出可交互和有文字的元素, false=输出全部
     */
    fun toFormattedString(onlyInteractive: Boolean = true): String {
        val sb = StringBuilder()
        sb.appendLine("=== 当前屏幕 UI 元素 ===")
        sb.appendLine("应用: $packageName")
        if (activityName.isNotBlank()) {
            sb.appendLine("页面: $activityName")
        }
        sb.appendLine("元素数: ${elements.size}")
        sb.appendLine()

        val targetElements = if (onlyInteractive) {
            elements.filter { it.isInteractive || it.displayText.isNotEmpty() }
        } else {
            elements
        }

        targetElements.forEach { sb.appendLine(it.toFormattedString()) }

        sb.appendLine()
        sb.appendLine("提示: tap(x,y) 为元素中心点坐标，可直接用于 tap 工具的 x、y 参数")

        // 检测假搜索框场景：有搜索入口但无可编辑输入框
        val hasSearchEntry = elements.any { e ->
            e.isClickable && !e.isEditable &&
                (e.contentDescription?.contains("搜索") == true ||
                    e.resourceId?.contains("search", ignoreCase = true) == true)
        }
        val hasEditableField = elements.any { it.isEditable }
        if (hasSearchEntry && !hasEditableField) {
            sb.appendLine("注意: 当前页面无直接可输入的搜索框，请先点击搜索入口再在新页面输入")
        }

        return sb.toString()
    }
}
