package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.security.UITreeSecurityFilter
import com.example.chat.infra.service.accessibility.UITree
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 无障碍工具（合并 UI 树获取 + 手势操控）
 * 通过 AccessibilityService 提供：
 * 1. UI 树获取（getUITree）— 屏幕感知
 * 2. 手势操控（a11yTap/a11yLongPress/a11ySwipe/a11yInputText）— 设备交互
 */
@Tool(name = "AccessibilityTool", category = "无障碍操控")
class AccessibilityTool(private val context: Context) {

    companion object {
        private const val TAG = "AccessibilityTool"
    }

    // ========== UI 树获取 ==========

    /**
     * 获取当前屏幕的 UI 树结构化数据
     * 通过无障碍服务获取精确的 UI 元素列表，包含元素索引、类型、文本、坐标、交互状态
     *
     * @return UI 树结构化数据，无障碍服务不可用时返回错误提示
     */
    @ToolMethod(title = "获取 UI 树", description = "获取当前屏幕的 UI 树结构化数据，包含元素索引、类型、文本、坐标、交互状态等。坐标格式 tap(x,y) 可直接用于 tap 工具", category = "屏幕感知")
    suspend fun getUITree(): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "开始获取 UI 树")

            // 先检查安全拦截
            val blockReason = withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance() ?: return@withContext null
                val rootNode = service.rootInActiveWindow ?: return@withContext null
                try {
                    val pkg = rootNode.packageName?.toString() ?: ""
                    val secResult = UITreeSecurityFilter.checkPageSecurity(pkg, rootNode)
                    if (secResult.blocked) secResult.reason else null
                } finally {
                    rootNode.recycle()
                }
            }

            if (blockReason != null) {
                Log.w(TAG, "安全拦截: $blockReason")
                return@withContext "安全拦截: 当前页面敏感，禁止分析。原因: $blockReason。请勿尝试绕过此限制。"
            }

            val uiTree = tryGetUITree()
            if (uiTree != null) {
                Log.i(TAG, "使用 UI 树模式，${uiTree.elements.size} 个元素")
                val formatted = uiTree.toFormattedString(onlyInteractive = false)

                Log.d(TAG, "===== 格式化 UI 树开始 =====")
                formatted.chunked(3000).forEach { chunk ->
                    Log.d(TAG, chunk)
                }
                Log.d(TAG, "===== 格式化 UI 树结束 (${formatted.length} chars) =====")

                return@withContext formatted
            }

            return@withContext "错误: 无障碍服务未启用或 UI 树为空，请使用 analyzeScreenshot 进行视觉分析"

        } catch (e: Exception) {
            Log.e(TAG, "获取 UI 树失败", e)
            "错误: 获取 UI 树失败 - ${e.message}"
        }
    }

    /**
     * 尝试获取 UI 树（主线程调用）
     */
    private suspend fun tryGetUITree(): UITree? {
        return try {
            withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance()
                if (service == null) {
                    Log.d(TAG, "无障碍服务未启用，跳过 UI 树")
                    return@withContext null
                }
                val uiTree = service.getUITree(forceRefresh = true)
                if (uiTree == null || uiTree.elements.isEmpty()) {
                    Log.w(TAG, "UI 树为空（可能是敏感应用/锁屏/系统界面）")
                    return@withContext null
                }
                uiTree
            }
        } catch (e: Exception) {
            Log.w(TAG, "获取 UI 树失败", e)
            null
        }
    }

    // ========== 手势操控 ==========

    /**
     * 无障碍点击指定坐标
     * 优先使用 dispatchGesture 手势点击，fallback 到节点树 performClick
     */
    @ToolMethod(title = "点击屏幕", description = "通过无障碍服务点击屏幕指定坐标，比 shell tap 更可靠，能触发真实的 UI 点击事件")
    suspend fun a11yTap(
        @ToolParam("x", description = "点击位置的横坐标(像素)") x: Int,
        @ToolParam("y", description = "点击位置的纵坐标(像素)") y: Int
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            // 优先: dispatchGesture 手势点击
            val gestureResult = service.gestureClick(x, y)
            if (gestureResult) {
                Log.d(TAG, "手势点击成功 ($x, $y)")
                return@withContext "点击成功 ($x, $y) [无障碍手势]"
            }

            // fallback: 节点树点击
            val clickResult = service.performClick(x, y)
            if (clickResult) {
                Log.d(TAG, "节点点击成功 ($x, $y)")
                return@withContext "点击成功 ($x, $y) [无障碍节点]"
            }

            "点击未命中 ($x, $y)，该位置可能没有可交互元素"
        } catch (e: Exception) {
            Log.e(TAG, "无障碍点击失败", e)
            "错误: 无障碍点击失败 - ${e.message}"
        }
    }

    /**
     * 无障碍长按指定坐标
     */
    @ToolMethod(title = "长按屏幕", description = "通过无障碍服务长按屏幕指定坐标")
    suspend fun a11yLongPress(
        @ToolParam("x", description = "点击位置的横坐标(像素)") x: Int,
        @ToolParam("y", description = "点击位置的纵坐标(像素)") y: Int,
        @ToolParam("duration", defaultValue = "1000", description = "持续时间(毫秒)") duration: Int
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            val result = service.gestureLongPress(x, y, duration.toLong())
            if (result) {
                "长按成功 ($x, $y) ${duration}ms [无障碍手势]"
            } else {
                "长按失败 ($x, $y)"
            }
        } catch (e: Exception) {
            Log.e(TAG, "无障碍长按失败", e)
            "错误: 无障碍长按失败 - ${e.message}"
        }
    }

    /**
     * 无障碍滑动操作
     */
    @ToolMethod(title = "滑动屏幕", description = "通过无障碍服务执行滑动手势")
    suspend fun a11ySwipe(
        @ToolParam("x1", description = "起始点横坐标(像素)") x1: Int,
        @ToolParam("y1", description = "起始点纵坐标(像素)") y1: Int,
        @ToolParam("x2", description = "终止点横坐标(像素)") x2: Int,
        @ToolParam("y2", description = "终止点纵坐标(像素)") y2: Int,
        @ToolParam("duration", defaultValue = "300", description = "持续时间(毫秒)") duration: Int
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            val result = service.gestureSwipe(x1, y1, x2, y2, duration.toLong())
            if (result) {
                "滑动成功 ($x1,$y1) → ($x2,$y2) ${duration}ms [无障碍手势]"
            } else {
                "滑动失败 ($x1,$y1) → ($x2,$y2)"
            }
        } catch (e: Exception) {
            Log.e(TAG, "无障碍滑动失败", e)
            "错误: 无障碍滑动失败 - ${e.message}"
        }
    }

    /**
     * 无障碍输入文本
     * 通过 ACTION_SET_TEXT 直接设置焦点节点的文本，无需清空操作
     * 使用前需先通过 a11yTap 点击输入框获取焦点
     */
    @ToolMethod(title = "输入文本", description = "通过无障碍服务在当前聚焦的输入框中设置文本内容")
    suspend fun a11yInputText(
        @ToolParam("text", description = "要输入的文本内容") text: String
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            val result = service.performSetText(text)
            if (result) {
                "文本输入成功 [无障碍]"
            } else {
                "文本输入失败，可能当前没有获取焦点的输入框"
            }
        } catch (e: Exception) {
            Log.e(TAG, "无障碍输入文本失败", e)
            "错误: 无障碍输入文本失败 - ${e.message}"
        }
    }

    // ========== 全局系统动作 ==========

    /**
     * 执行全局系统动作
     * 通过 AccessibilityService.performGlobalAction() 执行，比 keyEvent 更可靠
     * 支持：back(返回), home(主页), recent(最近任务), notifications(通知栏), quickSettings(快捷设置), lockScreen(锁屏)
     */
    @ToolMethod(title = "执行系统动作", description = "通过无障碍服务执行全局系统操作，支持: back(返回), home(主页), recent(最近任务), notifications(通知栏), quickSettings(快捷设置), lockScreen(锁屏)")
    suspend fun globalAction(
        @ToolParam("action", description = "系统动作名称: back/home/recent/notifications/quickSettings/lockScreen") action: String
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            val result = service.doGlobalAction(action)
            if (result) {
                "$action 执行成功 [无障碍]"
            } else {
                "$action 执行失败，不支持的动作或系统拒绝"
            }
        } catch (e: Exception) {
            Log.e(TAG, "全局动作失败", e)
            "错误: 全局动作失败 - ${e.message}"
        }
    }

    // ========== 按文本点击 ==========

    /**
     * 按文本查找并点击元素
     * 通过无障碍服务搜索包含指定文本的可点击节点，直接执行 ACTION_CLICK
     * 无需坐标，比 getUITree + a11yTap 更高效
     *
     * @param text 要搜索的文本（模糊匹配）
     * @param index 匹配到多个可点击元素时选择第几个（0-based，默认0即第一个）
     */
    @ToolMethod(title = "按文本点击", description = "查找包含指定文本的元素并点击，支持模糊匹配，自动查找父级可点击节点")
    suspend fun clickByText(
        @ToolParam("text", description = "要查找的文本") text: String,
        @ToolParam("index", defaultValue = "0", description = "匹配到多个元素时选择第几个(从0开始)") index: Int
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            service.findAndClickByText(text, index)
        } catch (e: Exception) {
            Log.e(TAG, "clickByText 失败", e)
            "错误: clickByText 失败 - ${e.message}"
        }
    }

    // ========== 等待元素出现 ==========

    /**
     * 等待包含指定文本的元素出现
     * 自动轮询，避免 Agent 手动多次调用 getUITree 浪费步骤
     *
     * @param text 要等待的文本
     * @param timeout 超时时间（毫秒），默认 5000
     * @return 元素信息或超时提示
     */
    @ToolMethod(title = "等待元素出现", description = "等待包含指定文本的元素出现在屏幕上，每300ms轮询一次")
    suspend fun waitForElement(
        @ToolParam("text", description = "要查找的文本") text: String,
        @ToolParam("timeout", defaultValue = "5000", description = "等待超时时间(毫秒)，最大15000") timeout: Int
    ): String {
        val service = UITreeAccessibilityService.getInstance()
            ?: return "错误: 无障碍服务未启用"

        val startTime = System.currentTimeMillis()
        val timeoutMs = timeout.toLong().coerceIn(1000, 15000)

        while (System.currentTimeMillis() - startTime < timeoutMs) {
            val result = withContext(Dispatchers.Main) {
                service.findElementByText(text)
            }
            if (result != null) {
                val elapsed = System.currentTimeMillis() - startTime
                return "找到元素 (${elapsed}ms): $result"
            }
            delay(300)
        }

        return "超时 (${timeoutMs}ms): 未找到包含\"$text\"的元素"
    }

    // ========== 滚动查找 ==========

    /**
     * 在可滚动区域中滚动查找包含指定文本的元素
     * 自动执行「搜索 → 滚动 → 再搜索」循环，避免 Agent 手动多步操作
     *
     * @param text 要查找的文本
     * @param direction 滚动方向：down(向下)/up(向上)，默认 down
     * @param maxScrolls 最大滚动次数，默认 5
     */
    @ToolMethod(title = "滚动查找", description = "在可滚动区域中滚动查找包含指定文本的元素")
    suspend fun scrollToFind(
        @ToolParam("text", description = "要查找的文本") text: String,
        @ToolParam("direction", defaultValue = "down", description = "滚动方向: down(向下)/up(向上)") direction: String,
        @ToolParam("maxScrolls", defaultValue = "5", description = "最大滚动次数，最大15") maxScrolls: Int
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            val forward = direction.lowercase() != "up"
            val scrollLimit = maxScrolls.coerceIn(1, 15)
            service.scrollAndFind(text, forward, scrollLimit)
        } catch (e: Exception) {
            Log.e(TAG, "scrollToFind 失败", e)
            "错误: scrollToFind 失败 - ${e.message}"
        }
    }

    // ========== 当前页面信息 ==========

    /**
     * 获取当前页面基本信息（包名、Activity、元素统计）
     * 比 getUITree 更轻量，用于快速了解当前处于哪个应用的哪个页面
     */
    @ToolMethod(title = "获取页面信息", description = "获取当前页面的包名、Activity名称和可交互元素数量，比 getUITree 更轻量", category = "屏幕感知")
    suspend fun getCurrentPageInfo(): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            service.getPageInfo()
        } catch (e: Exception) {
            Log.e(TAG, "获取页面信息失败", e)
            "错误: 获取页面信息失败 - ${e.message}"
        }
    }
}
