package com.example.chat.infra.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.chat.core.agent.infra.AgentStopSignal
import com.example.chat.core.agent.tool.PageContext
import com.example.chat.infra.cli.security.SecurityResult
import com.example.chat.infra.cli.security.UITreeSecurityFilter
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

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

    // 元素索引 → AccessibilityNodeInfo 引用映射（随 UI 树同步刷新）
    // 保留节点引用使得 tapByIndex 等操作可直接用 ACTION_CLICK，无需坐标
    private val elementIndexMap = mutableMapOf<Int, AccessibilityNodeInfo>()

    // 缓存失效节流：200ms 内只响应一次 CONTENT_CHANGED
    private var lastInvalidateTime: Long = 0
    private val INVALIDATE_DEBOUNCE = 200L

    // 从事件中缓存 activityName，避免每次 getWindows() IPC 调用
    @Volatile
    private var cachedActivityName: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this

        // 动态设置 flagRequestFilterKeyEvents，确保 onKeyEvent 回调生效
        // （XML 配置可能被系统缓存，动态设置更可靠）
        val info = serviceInfo
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = info

        Log.i(TAG, "UI 树无障碍服务已连接, flags=0x${Integer.toHexString(info.flags)}")
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        // 调试：记录所有按键事件，帮助排查误触发
        Log.d(TAG, "onKeyEvent: keyCode=${event.keyCode}, action=${event.action}, " +
                "device=${event.device?.name}, source=0x${Integer.toHexString(event.source)}")
        // 只处理音量下键按下事件，且仅在 Agent 执行中时拦截
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN) {
            if (AgentStopSignal.requestStop()) {
                Log.i(TAG, "音量下键触发 Agent 停止")
                return true // 消费事件，不触发系统音量调节
            }
        }
        return false // 不拦截，交给系统处理
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.let {
            when (it.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    // 窗口切换：立即清缓存，并更新 activityName
                    clearAllCache()
                    cachedActivityName = it.text?.firstOrNull()?.toString()
                        ?: it.className?.toString() ?: ""
                }
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                    // 内容变化：节流，200ms 内只清一次
                    val now = System.currentTimeMillis()
                    if (now - lastInvalidateTime >= INVALIDATE_DEBOUNCE) {
                        clearAllCache()
                        lastInvalidateTime = now
                    }
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "UI 树无障碍服务中断")
    }

    override fun onDestroy() {
        instance = null
        clearAllCache()
        super.onDestroy()
    }

    /**
     * 清除所有缓存：UI 树、节点引用
     */
    private fun clearAllCache() {
        cachedUITree = null
        clearNodeCache()
    }

    /**
     * 释放 elementIndexMap 中的节点引用
     */
    private fun clearNodeCache() {
        elementIndexMap.values.forEach { node ->
            try { node.recycle() } catch (_: Exception) {}
        }
        elementIndexMap.clear()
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

            // 五层安全防护：第一层(页面级) + 第二层(包名+上下文感知)
            val securityResult = UITreeSecurityFilter.checkPageSecurity(currentPackage, rootNode)
            if (securityResult.blocked) {
                Log.w(TAG, "安全拦截: ${securityResult.reason}")
                return null
            }

            // 获取屏幕尺寸，用于过滤屏幕外元素
            val screenSize = Point()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(screenSize)
            val screenBounds = Rect(0, 0, screenSize.x, screenSize.y)

            val elements = mutableListOf<UIElement>()
            // 与 elements 平行的节点引用列表，用于排序后构建 elementIndexMap
            val nodeRefs = mutableListOf<AccessibilityNodeInfo?>()
            val boundsIndexMap = HashMap<String, Int>(MAX_ELEMENTS) // boundsKey → elements 中的索引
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
                    val existingIdx = boundsIndexMap[boundsKey]
                    if (existingIdx != null) {
                        val existing = elements[existingIdx]
                        val existingInfo = (existing.displayText.length) +
                                (if (existing.isInteractive) 10 else 0)
                        val newInfo = ((filteredText?.length ?: 0) + (filteredDesc?.length ?: 0)) +
                                (if (isInteractive) 10 else 0)
                        if (newInfo > existingInfo) {
                            elements[existingIdx] = UIElement(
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
                            // 替换节点引用
                            nodeRefs[existingIdx]?.recycle()
                            nodeRefs[existingIdx] = AccessibilityNodeInfo.obtain(node)
                        }
                    } else {
                        boundsIndexMap[boundsKey] = elements.size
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
                        // 保存节点引用副本
                        nodeRefs.add(AccessibilityNodeInfo.obtain(node))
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

            // 按 Y 坐标排序，让顶部元素（如搜索栏）排在前面
            // 同时保持 elements 和 nodeRefs 的对应关系
            val sortedIndices = elements.indices.sortedWith(
                compareBy({ elements[it].bounds.top }, { elements[it].bounds.left })
            )
            val sortedElements = sortedIndices.map { elements[it] }.toMutableList()
            val sortedNodeRefs = sortedIndices.map { nodeRefs[it] }

            // 重写索引并构建 elementIndexMap
            clearNodeCache()
            for (i in sortedElements.indices) {
                sortedElements[i].index = i
                sortedNodeRefs[i]?.let { elementIndexMap[i] = it }
            }

            val uiTree = UITree(
                elements = sortedElements,
                packageName = currentPackage,
                activityName = cachedActivityName
            )

            cachedUITree = uiTree
            lastCacheTime = now

            Log.d(TAG, "UI 树解析完成: ${sortedElements.size} 个有效元素, ${elementIndexMap.size} 个节点引用")
            return uiTree

        } catch (e: Exception) {
            Log.e(TAG, "UI 树解析失败", e)
            return null
        } finally {
            rootNode.recycle()
        }
    }

    // 预生成缩进字符串，按 depth 索引取用，避免每次 repeat 分配
    private val indentCache = Array(32) { "  ".repeat(it) }
    private fun getIndent(depth: Int): String =
        if (depth < indentCache.size) indentCache[depth] else "  ".repeat(depth)

    /**
     * 将 AccessibilityNodeInfo 递归序列化为 XML 字符串（调试用）
     */
    @Suppress("DEPRECATION")
    private fun dumpNodeToXml(node: AccessibilityNodeInfo, depth: Int): String {
        val sb = StringBuilder()
        dumpNodeToXmlInternal(node, depth, sb)
        return sb.toString()
    }

    private fun dumpNodeToXmlInternal(node: AccessibilityNodeInfo, depth: Int, sb: StringBuilder) {
        val indent = getIndent(depth)

        val className = node.className?.toString()?.substringAfterLast(".") ?: "Unknown"
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        sb.append(indent).append('<').append(className)

        node.text?.let { sb.append(" text=\"").append(escapeXml(it.toString())).append('"') }
        node.contentDescription?.let { sb.append(" desc=\"").append(escapeXml(it.toString())).append('"') }
        node.viewIdResourceName?.let { sb.append(" id=\"").append(it).append('"') }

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
                    dumpNodeToXmlInternal(child, depth + 1, sb)
                } finally {
                    child.recycle()
                }
            }
            sb.append(indent).appendLine("</$className>")
        }
    }

    private fun escapeXml(text: String): String {
        return text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("\n", "&#10;")
    }

    // ========== 页面上下文（供 ToolRiskAssessor 风险评估） ==========

    /**
     * 获取轻量级页面上下文（不构建完整 UI 树）
     * 供 ToolRiskAssessor 在工具执行前快速评估风险
     */
    fun getPageContext(): PageContext? {
        val rootNode = rootInActiveWindow ?: return null
        try {
            val pkg = rootNode.packageName?.toString() ?: return null
            val texts = mutableListOf<String>()
            collectTextsShallow(rootNode, texts, maxDepth = 2, maxTexts = 20)
            return PageContext(pkg, cachedActivityName, texts)
        } finally {
            rootNode.recycle()
        }
    }

    private fun collectTextsShallow(
        node: AccessibilityNodeInfo,
        output: MutableList<String>,
        maxDepth: Int,
        maxTexts: Int,
        depth: Int = 0
    ) {
        if (depth > maxDepth || output.size >= maxTexts) return
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { output.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { output.add(it) }
        for (i in 0 until node.childCount) {
            if (output.size >= maxTexts) break
            val child = node.getChild(i) ?: continue
            try {
                collectTextsShallow(child, output, maxDepth, maxTexts, depth + 1)
            } finally {
                child.recycle()
            }
        }
    }

    // ========== 索引操作（优先节点 ACTION，降级到手势） ==========

    /**
     * 根据索引点击元素
     * 策略：节点 ACTION_CLICK → 父节点 ACTION_CLICK → 手势点击坐标
     */
    fun tapByIndex(index: Int): Boolean {
        val node = elementIndexMap[index]
        if (node == null) {
            Log.w(TAG, "tapByIndex: 索引 $index 不存在")
            return false
        }
        return try {
            // 优先直接点击节点
            if (node.isClickable) {
                val result = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                Log.d(TAG, "tapByIndex($index) ACTION_CLICK: $result")
                if (result) return true
            }

            // 向上查找可点击父节点
            var parent = node.parent
            var depth = 0
            while (parent != null && depth < 5) {
                if (parent.isClickable) {
                    val result = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    parent.recycle()
                    Log.d(TAG, "tapByIndex($index) 父节点 ACTION_CLICK: $result")
                    if (result) return true
                    break
                }
                val temp = parent.parent
                parent.recycle()
                parent = temp
                depth++
            }
            parent?.recycle()

            // 最后降级到手势点击坐标
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val dispatched = dispatchGesture(
                GestureDescription.Builder().addStroke(
                    GestureDescription.StrokeDescription(
                        Path().apply { moveTo(bounds.centerX().toFloat(), bounds.centerY().toFloat()) },
                        0, 50
                    )
                ).build(), null, null
            )
            Log.d(TAG, "tapByIndex($index) 手势降级: $dispatched")
            dispatched
        } catch (e: Exception) {
            Log.e(TAG, "tapByIndex($index) 失败", e)
            false
        }
    }

    /**
     * 根据索引长按元素
     */
    fun longPressByIndex(index: Int, duration: Long = 1000): Boolean {
        val node = elementIndexMap[index]
        if (node == null) {
            Log.w(TAG, "longPressByIndex: 索引 $index 不存在")
            return false
        }
        return try {
            if (node.isLongClickable) {
                val result = node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                Log.d(TAG, "longPressByIndex($index) ACTION_LONG_CLICK: $result")
                if (result) return true
            }
            // 降级到手势长按
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val dispatched = dispatchGesture(
                GestureDescription.Builder().addStroke(
                    GestureDescription.StrokeDescription(
                        Path().apply { moveTo(bounds.centerX().toFloat(), bounds.centerY().toFloat()) },
                        0, duration
                    )
                ).build(), null, null
            )
            Log.d(TAG, "longPressByIndex($index) 手势降级: $dispatched")
            dispatched
        } catch (e: Exception) {
            Log.e(TAG, "longPressByIndex($index) 失败", e)
            false
        }
    }

    /**
     * 根据索引向元素输入文本
     * 先聚焦节点，可选清除已有文本，然后 ACTION_SET_TEXT
     */
    fun inputTextByIndex(index: Int, text: String, clear: Boolean = false): Boolean {
        val node = elementIndexMap[index]
        if (node == null) {
            Log.w(TAG, "inputTextByIndex: 索引 $index 不存在")
            return false
        }
        return try {
            // 聚焦
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

            // 清除已有文本
            if (clear) {
                val selectArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, node.text?.length ?: 0)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectArgs)
            }

            // 设置文本
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val result = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Log.d(TAG, "inputTextByIndex($index) ACTION_SET_TEXT: $result")
            result
        } catch (e: Exception) {
            Log.e(TAG, "inputTextByIndex($index) 失败", e)
            false
        }
    }

    /**
     * 根据索引滚动元素
     */
    fun scrollByIndex(index: Int, forward: Boolean = true): Boolean {
        val node = elementIndexMap[index]
        if (node == null) {
            Log.w(TAG, "scrollByIndex: 索引 $index 不存在")
            return false
        }
        val action = if (forward)
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return try {
            val result = node.performAction(action)
            Log.d(TAG, "scrollByIndex($index, forward=$forward): $result")
            result
        } catch (e: Exception) {
            Log.e(TAG, "scrollByIndex($index) 失败", e)
            false
        }
    }

    /**
     * 通过坐标在 elementIndexMap 中查找最匹配的节点索引
     * 找到包含该坐标的、面积最小的（最精确的）元素
     */
    fun findIndexByCoordinate(x: Int, y: Int): Int? {
        var bestIndex: Int? = null
        var bestArea = Int.MAX_VALUE
        for ((index, node) in elementIndexMap) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.contains(x, y)) {
                val area = bounds.width() * bounds.height()
                if (area < bestArea) {
                    bestArea = area
                    bestIndex = index
                }
            }
        }
        return bestIndex
    }

    // ========== 手势操作 (dispatchGesture API 24+) ==========

    /**
     * 通过 dispatchGesture 执行点击手势
     * 比 performClick 更通用：不依赖节点 isClickable 属性，直接在屏幕坐标模拟触摸
     */
    suspend fun gestureClick(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAndWait(gesture)
    }

    /**
     * 通过 dispatchGesture 执行长按手势
     */
    suspend fun gestureLongPress(x: Int, y: Int, durationMs: Long = 1000): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAndWait(gesture)
    }

    /**
     * 通过 dispatchGesture 执行滑动手势
     */
    suspend fun gestureSwipe(
        x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300
    ): Boolean {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAndWait(gesture)
    }

    /**
     * 通过无障碍 ACTION_SET_TEXT 设置焦点节点的文本
     * @return true 设置成功
     */
    fun performSetText(text: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        try {
            val focusedNode = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return false
            try {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                return focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } finally {
                focusedNode.recycle()
            }
        } finally {
            rootNode.recycle()
        }
    }

    /**
     * 挂起等待手势执行完成（带超时保护）
     */
    private suspend fun dispatchGestureAndWait(gesture: GestureDescription): Boolean {
        // 超时保护：防止回调不触发导致协程永久挂起
        return withTimeoutOrNull(5000L) {
            suspendCancellableCoroutine { cont ->
                val callback = object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }
                val dispatched = dispatchGesture(gesture, callback, null)
                if (!dispatched && cont.isActive) {
                    Log.w(TAG, "dispatchGesture 返回 false，手势未被接受")
                    cont.resume(false)
                }
            }
        } ?: run {
            Log.w(TAG, "dispatchGestureAndWait 超时（5s），手势回调未触发")
            false
        }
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

    // ========== 全局动作 ==========

    /**
     * 执行全局系统动作（back/home/recent 等）
     * @param action 动作名称
     * @return true 执行成功
     */
    fun doGlobalAction(action: String): Boolean {
        val actionId = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recent", "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quicksettings", "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lockscreen", "lock_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    GLOBAL_ACTION_LOCK_SCREEN
                } else {
                    Log.w(TAG, "lockScreen 需要 API 28+")
                    return false
                }
            }
            else -> {
                Log.w(TAG, "未知的全局动作: $action")
                return false
            }
        }
        val result = performGlobalAction(actionId)
        Log.d(TAG, "全局动作: $action -> $result")
        return result
    }

    // ========== 按文本查找并点击 ==========

    /**
     * 查找包含指定文本的可点击节点并执行点击
     * @param text 要搜索的文本
     * @param index 匹配到多个时选择第几个（0-based）
     * @return 描述结果的字符串：成功返回元素信息，失败返回原因
     */
    fun findAndClickByText(text: String, index: Int = 0): String {
        val rootNode = rootInActiveWindow ?: return "失败: 无法获取当前窗口"
        try {
            val nodes = rootNode.findAccessibilityNodeInfosByText(text)
            if (nodes.isNullOrEmpty()) {
                return "未找到包含\"$text\"的元素"
            }

            // 收集可点击节点（自身可点击或向上找可点击的父节点）
            val clickableNodes = mutableListOf<AccessibilityNodeInfo>()
            val nodesToRecycle = mutableListOf<AccessibilityNodeInfo>()
            try {
                for (node in nodes) {
                    val clickable = findClickableParent(node)
                    if (clickable != null) {
                        clickableNodes.add(clickable)
                        if (clickable !== node) nodesToRecycle.add(clickable)
                    }
                }

                if (clickableNodes.isEmpty()) {
                    return "找到 ${nodes.size} 个包含\"$text\"的元素，但都不可点击"
                }

                if (index >= clickableNodes.size) {
                    return "找到 ${clickableNodes.size} 个可点击元素，但 index=$index 超出范围"
                }

                val target = clickableNodes[index]
                val bounds = Rect()
                target.getBoundsInScreen(bounds)
                val className = target.className?.toString()?.substringAfterLast(".") ?: ""
                val nodeText = target.text?.toString() ?: target.contentDescription?.toString() ?: ""

                val result = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                Log.d(TAG, "clickByText: \"$text\" index=$index -> $className \"$nodeText\" bounds=$bounds, result=$result")

                return if (result) {
                    "点击成功: $className \"$nodeText\" tap(${bounds.centerX()},${bounds.centerY()}) [共${clickableNodes.size}个匹配]"
                } else {
                    "点击失败: $className \"$nodeText\" tap(${bounds.centerX()},${bounds.centerY()})"
                }
            } finally {
                nodes.forEach { it.recycle() }
                nodesToRecycle.forEach { it.recycle() }
            }
        } finally {
            rootNode.recycle()
        }
    }

    /**
     * 向上查找最近的可点击父节点
     */
    private fun findClickableParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable) return node
        var current = node.parent ?: return null
        repeat(5) { // 最多向上 5 层
            if (current.isClickable) return current
            val parent = current.parent
            if (parent == null) {
                current.recycle()
                return null
            }
            current.recycle()
            current = parent
        }
        current.recycle()
        return null
    }

    // ========== 按文本搜索节点 ==========

    /**
     * 搜索包含指定文本的节点是否存在
     * @return 找到的节点信息字符串，null 表示未找到
     */
    fun findElementByText(text: String): String? {
        val rootNode = rootInActiveWindow ?: return null
        try {
            val nodes = rootNode.findAccessibilityNodeInfosByText(text)
            if (nodes.isNullOrEmpty()) return null
            try {
                val node = nodes.first()
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val className = node.className?.toString()?.substringAfterLast(".") ?: ""
                val nodeText = node.text?.toString() ?: ""
                val nodeDesc = node.contentDescription?.toString() ?: ""
                val attrs = mutableListOf<String>()
                if (node.isClickable) attrs.add("clickable")
                if (node.isEditable) attrs.add("editable")
                if (node.isScrollable) attrs.add("scrollable")
                return "$className \"${nodeText.ifEmpty { nodeDesc }}\" tap(${bounds.centerX()},${bounds.centerY()}) ${if (attrs.isNotEmpty()) "(${attrs.joinToString()})" else ""} [共${nodes.size}个匹配]"
            } finally {
                nodes.forEach { it.recycle() }
            }
        } finally {
            rootNode.recycle()
        }
    }

    // ========== 滚动查找 ==========

    /**
     * 在可滚动区域中查找包含指定文本的节点
     * @return 描述结果的字符串
     */
    fun scrollAndFind(text: String, forward: Boolean, maxScrolls: Int): String {
        // 先在当前页面搜索
        val existing = findElementByText(text)
        if (existing != null) return "已找到: $existing"

        val rootNode = rootInActiveWindow ?: return "失败: 无法获取当前窗口"
        try {
            // 找到可滚动节点
            val scrollable = findScrollableNode(rootNode)
                ?: return "未找到可滚动区域"

            try {
                val scrollAction = if (forward)
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD

                for (i in 1..maxScrolls) {
                    val scrolled = scrollable.performAction(scrollAction)
                    if (!scrolled) {
                        return "滚动到底，未找到包含\"$text\"的元素（已滚动${i-1}次）"
                    }
                    // 等待内容加载
                    Thread.sleep(500)

                    val found = findElementByText(text)
                    if (found != null) {
                        return "滚动${i}次后找到: $found"
                    }
                }
                return "滚动${maxScrolls}次后仍未找到包含\"$text\"的元素"
            } finally {
                scrollable.recycle()
            }
        } finally {
            rootNode.recycle()
        }
    }

    /**
     * 递归查找第一个可滚动的节点
     */
    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findScrollableNode(child)
            child.recycle()
            if (result != null) return result
        }
        return null
    }

    // ========== 页面信息 ==========

    /**
     * 获取当前页面基本信息（不需要解析完整 UI 树）
     */
    fun getPageInfo(): String {
        val rootNode = rootInActiveWindow ?: return "无法获取当前窗口（可能是锁屏或无障碍服务未连接）"
        try {
            val packageName = rootNode.packageName?.toString() ?: "unknown"
            val activityName = cachedActivityName

            // 快速统计：可交互元素数、editable 数
            var clickableCount = 0
            var editableCount = 0
            var scrollableCount = 0
            fun countNode(n: AccessibilityNodeInfo) {
                if (n.isClickable) clickableCount++
                if (n.isEditable) editableCount++
                if (n.isScrollable) scrollableCount++
                for (i in 0 until n.childCount) {
                    val child = n.getChild(i) ?: continue
                    try { countNode(child) } finally { child.recycle() }
                }
            }
            countNode(rootNode)

            return buildString {
                appendLine("包名: $packageName")
                appendLine("页面: $activityName")
                appendLine("可点击: $clickableCount, 可编辑: $editableCount, 可滚动: $scrollableCount")
            }.trim()
        } finally {
            rootNode.recycle()
        }
    }
}
