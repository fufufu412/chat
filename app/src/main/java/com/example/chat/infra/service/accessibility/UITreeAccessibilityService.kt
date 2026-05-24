package com.example.chat.infra.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Point
import android.graphics.Rect
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.chat.infra.cli.security.UITreeSecurityFilter

class UITreeAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "UITreeA11yService"
        private const val MAX_ELEMENTS = 300

        @Volatile
        private var instance: UITreeAccessibilityService? = null

        fun getInstance(): UITreeAccessibilityService? = instance

        fun isServiceEnabled(): Boolean = instance != null
    }

    // UI 树缓存（UI 变化时清除）
    private var cachedUITree: UITree? = null
    private var lastCacheTime: Long = 0
    private val CACHE_TTL = 500L // 500ms 缓存有效期

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "UI 树无障碍服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 监听 UI 变化，清除缓存
        event?.let {
            when (it.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                    cachedUITree = null
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "UI 树无障碍服务中断")
    }

    override fun onDestroy() {
        instance = null
        cachedUITree = null
        super.onDestroy()
    }

    /**
     * 获取结构化 UI 树
     * @param forceRefresh 是否强制刷新（忽略缓存）
     * @return UITree 或 null（锁屏/系统界面）
     * @throws SecurityException 敏感应用拦截
     */
    @Suppress("DEPRECATION")
    fun getUITree(forceRefresh: Boolean = false): UITree? {
        // 检查缓存
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedUITree != null && now - lastCacheTime < CACHE_TTL) {
            return cachedUITree
        }

        val rootNode = rootInActiveWindow ?: return null

        try {
            val currentPackage = rootNode.packageName?.toString() ?: ""

            // 安全拦截：敏感应用
            if (UITreeSecurityFilter.isSensitiveApp(currentPackage)) {
                Log.w(TAG, "敏感应用拦截: $currentPackage")
                return null
            }

            // 获取屏幕尺寸，用于过滤屏幕外元素
            val screenSize = Point()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(screenSize)
            val screenBounds = Rect(0, 0, screenSize.x, screenSize.y)

            val elements = mutableListOf<UIElement>()
            val seenBounds = mutableSetOf<String>()
            var indexCounter = 0

            fun parseNode(node: AccessibilityNodeInfo, depth: Int) {
                if (indexCounter >= MAX_ELEMENTS) return

                val bounds = Rect()
                node.getBoundsInScreen(bounds)

                if (bounds.width() <= 0 || bounds.height() <= 0) {
                    for (i in 0 until node.childCount) {
                        if (indexCounter >= MAX_ELEMENTS) break
                        val child = node.getChild(i) ?: continue
                        try {
                            parseNode(child, depth + 1)
                        } finally {
                            child.recycle()
                        }
                    }
                    return
                }

                // 过滤屏幕外元素（如 ViewPager 非激活页面）
                if (!Rect.intersects(screenBounds, bounds)) {
                    return
                }

                // 裁剪到屏幕范围，确保中心点落在可见区域
                bounds.intersect(screenBounds)

                val className = node.className?.toString() ?: ""
                val rawText = node.text?.toString()
                val rawDesc = node.contentDescription?.toString()
                val shortName = className.substringAfterLast(".")

                val filteredText = UITreeSecurityFilter.filterNodeText(rawText, shortName, node.isPassword)
                val filteredDesc = UITreeSecurityFilter.filterNodeText(rawDesc, shortName, false)

                val hasText = !filteredText.isNullOrBlank()
                val hasDesc = !filteredDesc.isNullOrBlank()
                val isInteractive = node.isClickable || node.isLongClickable ||
                        node.isEditable || node.isCheckable || node.isScrollable

                if (hasText || hasDesc || isInteractive) {
                    // 同坐标去重：保留文本最丰富的元素
                    val boundsKey = "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"
                    if (boundsKey in seenBounds) {
                        val existing = elements.find {
                            it.bounds.left == bounds.left && it.bounds.top == bounds.top &&
                                    it.bounds.right == bounds.right && it.bounds.bottom == bounds.bottom
                        }
                        if (existing != null) {
                            val existingInfo = (existing.displayText.length) +
                                    (if (existing.isInteractive) 10 else 0)
                            val newInfo = ((filteredText?.length ?: 0) + (filteredDesc?.length ?: 0)) +
                                    (if (isInteractive) 10 else 0)
                            if (newInfo > existingInfo) {
                                val idx = elements.indexOf(existing)
                                elements[idx] = UIElement(
                                    index = existing.index,
                                    className = className,
                                    text = filteredText ?: existing.text,
                                    contentDescription = filteredDesc ?: existing.contentDescription,
                                    resourceId = node.viewIdResourceName ?: existing.resourceId,
                                    bounds = bounds,
                                    isClickable = node.isClickable || existing.isClickable,
                                    isLongClickable = node.isLongClickable || existing.isLongClickable,
                                    isScrollable = node.isScrollable || existing.isScrollable,
                                    isEditable = node.isEditable || existing.isEditable,
                                    isCheckable = node.isCheckable || existing.isCheckable,
                                    isChecked = node.isChecked || existing.isChecked,
                                    isFocused = node.isFocused || existing.isFocused,
                                    isEnabled = existing.isEnabled,
                                    depth = existing.depth
                                )
                            }
                        }
                    } else {
                        seenBounds.add(boundsKey)
                        elements.add(
                            UIElement(
                                index = indexCounter++,
                                className = className,
                                text = filteredText,
                                contentDescription = filteredDesc,
                                resourceId = node.viewIdResourceName,
                                bounds = bounds,
                                isClickable = node.isClickable,
                                isLongClickable = node.isLongClickable,
                                isScrollable = node.isScrollable,
                                isEditable = node.isEditable,
                                isCheckable = node.isCheckable,
                                isChecked = node.isChecked,
                                isFocused = node.isFocused,
                                isEnabled = node.isEnabled,
                                depth = depth
                            )
                        )
                    }
                }

                for (i in 0 until node.childCount) {
                    if (indexCounter >= MAX_ELEMENTS) break
                    val child = node.getChild(i) ?: continue
                    try {
                        parseNode(child, depth + 1)
                    } finally {
                        child.recycle()
                    }
                }
            }

            parseNode(rootNode, 0)

            // 按 Y 坐标排序，让顶部元素（如搜索栏）排在前面，并重新分配索引
            elements.sortWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            val sortedElements = elements.mapIndexed { idx, elem ->
                elem.copy(index = idx)
            }

            val activityName = try {
                windows.firstOrNull { it.isActive }?.title?.toString() ?: ""
            } catch (e: Exception) {
                ""
            }

            val uiTree = UITree(
                elements = sortedElements,
                packageName = currentPackage,
                activityName = activityName
            )

            cachedUITree = uiTree
            lastCacheTime = now

            Log.d(TAG, "UI 树解析完成: ${elements.size} 个有效元素")
            return uiTree

        } catch (e: Exception) {
            Log.e(TAG, "UI 树解析失败", e)
            return null
        } finally {
            rootNode.recycle()
        }
    }

    /**
     * 将 AccessibilityNodeInfo 递归序列化为 XML 字符串（调试用）
     */
    @Suppress("DEPRECATION")
    private fun dumpNodeToXml(node: AccessibilityNodeInfo, depth: Int): String {
        val indent = "  ".repeat(depth)
        val sb = StringBuilder()

        val className = node.className?.toString()?.substringAfterLast(".") ?: "Unknown"
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        sb.append("$indent<$className")

        node.text?.let { sb.append(" text=\"${escapeXml(it.toString())}\"") }
        node.contentDescription?.let { sb.append(" desc=\"${escapeXml(it.toString())}\"") }
        node.viewIdResourceName?.let { sb.append(" id=\"$it\"") }

        sb.append(" bounds=\"[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]\"")

        val attrs = mutableListOf<String>()
        if (node.isClickable) attrs.add("C")
        if (node.isLongClickable) attrs.add("LC")
        if (node.isScrollable) attrs.add("S")
        if (node.isEditable) attrs.add("E")
        if (node.isCheckable) attrs.add("K")
        if (node.isChecked) attrs.add("k")
        if (node.isFocused) attrs.add("F")
        if (!node.isEnabled) attrs.add("!en")
        if (node.isPassword) attrs.add("pwd")
        if (attrs.isNotEmpty()) {
            sb.append(" flags=\"${attrs.joinToString("")}\"")
        }

        if (node.childCount == 0) {
            sb.appendLine(" />")
        } else {
            sb.appendLine(">")
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try {
                    sb.append(dumpNodeToXml(child, depth + 1))
                } finally {
                    child.recycle()
                }
            }
            sb.appendLine("$indent</$className>")
        }

        return sb.toString()
    }

    private fun escapeXml(text: String): String {
        return text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("\n", "&#10;")
    }

    /**
     * 通过无障碍服务点击指定坐标处的元素
     * 重新遍历节点树，找到包含目标坐标的最深层可点击节点，执行 ACTION_CLICK
     * @return true 点击成功，false 未找到可点击节点或点击失败
     */
    fun performClick(x: Int, y: Int): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        try {
            return findAndClickNode(rootNode, x, y)
        } finally {
            rootNode.recycle()
        }
    }

    /**
     * 递归查找包含坐标的最深层可点击节点并点击
     */
    private fun findAndClickNode(node: AccessibilityNodeInfo, x: Int, y: Int): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        if (!bounds.contains(x, y)) return false

        // 先尝试子节点（更深层 = 更精确）
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                if (findAndClickNode(child, x, y)) return true
            } finally {
                child.recycle()
            }
        }

        // 子节点都没命中，尝试点击当前节点
        if (node.isClickable) {
            val result = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Log.d(TAG, "无障碍点击: ($x, $y) -> ${node.className}, result=$result")
            return result
        }

        return false
    }

    /**
     * 获取格式化的 UI 树文本（供 LLM 使用）
     */
    fun getFormattedUITree(forceRefresh: Boolean = false): String? {
        val uiTree = getUITree(forceRefresh) ?: return null
        return uiTree.toFormattedString(onlyInteractive = false)
    }

    /**
     * 获取精简版 UI 树文本（只含可交互和有文字的元素，适合作为补充上下文）
     */
    fun getCondensedUITree(forceRefresh: Boolean = false): String? {
        val uiTree = getUITree(forceRefresh) ?: return null
        return uiTree.toFormattedString(onlyInteractive = true)
    }
}
