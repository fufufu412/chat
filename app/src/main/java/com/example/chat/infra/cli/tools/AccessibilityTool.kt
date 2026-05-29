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
     * 先点击指定坐标的输入框获取焦点，然后通过 ACTION_SET_TEXT 设置文本内容
     * 复合操作：点击 + 输入，无需手动分两步调用
     */
    @ToolMethod(title = "输入文本", description = "点击指定坐标的输入框并输入文本内容，自动处理焦点获取")
    suspend fun a11yInputText(
        @ToolParam("x", description = "输入框的横坐标(像素)") x: Int,
        @ToolParam("y", description = "输入框的纵坐标(像素)") y: Int,
        @ToolParam("text", description = "要输入的文本内容") text: String
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            // 第一步：点击输入框获取焦点
            val gestureResult = service.gestureClick(x, y)
            val clickSuccess = if (gestureResult) {
                Log.d(TAG, "手势点击输入框成功 ($x, $y)")
                true
            } else {
                // fallback: 节点树点击
                val clickResult = service.performClick(x, y)
                if (clickResult) {
                    Log.d(TAG, "节点点击输入框成功 ($x, $y)")
                    true
                } else {
                    false
                }
            }

            if (!clickSuccess) {
                return@withContext "点击输入框失败 ($x, $y)，该位置可能没有可交互元素"
            }

            // 第二步：等待焦点获取（短暂延迟）
            delay(150)

            // 第三步：输入文本
            val result = service.performSetText(text)
            if (result) {
                "文本输入成功: \"$text\" [无障碍]"
            } else {
                "点击成功但文本输入失败，输入框可能未获取焦点或不可编辑"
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
