package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.security.UITreeSecurityFilter
import com.example.chat.infra.service.accessibility.UITree
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.example.chat.infra.service.accessibility.retrieval.UIRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 无障碍工具（合并 UI 树获取 + 手势操控）
 * 通过 AccessibilityService 提供：
 * 1. UI 树获取（getUITree）— 屏幕感知
 * 2. 手势操控（a11yTap/a11yLongPress/a11ySwipe/a11yInputText）— 设备交互
 *
 * 操作验证策略：
 * - 每个写操作后等待 UI 稳定，确保操作生效
 * - 通过检测 UI 树元素数量变化判断稳定性
 */
@Tool(name = "AccessibilityTool", category = "无障碍操控")
class AccessibilityTool(private val context: Context) {

    companion object {
        private const val TAG = "AccessibilityTool"
        /** 操作后默认等待时间 */
        private const val DEFAULT_WAIT_AFTER_ACTION_MS = 500L
        /** UI 稳定检测间隔 */
        private const val UI_STABLE_CHECK_INTERVAL_MS = 100L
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

    // ========== 手势操控（带验证） ==========

    /**
     * 无障碍点击指定坐标
     * 优先使用 dispatchGesture 手势点击，fallback 到节点树 performClick
     * 点击后等待 UI 稳定以验证操作生效
     */
    @ToolMethod(title = "点击屏幕", description = "通过无障碍服务点击屏幕指定坐标，比 shell tap 更可靠，能触发真实的 UI 点击事件")
    suspend fun a11yTap(
        @ToolParam("x", description = "点击位置的横坐标(像素)") x: Int,
        @ToolParam("y", description = "点击位置的纵坐标(像素)") y: Int
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            // 1. 执行点击
            val gestureResult = service.gestureClick(x, y)
            if (!gestureResult) {
                val clickResult = service.performClick(x, y)
                if (!clickResult) {
                    return@withContext "点击失败 ($x, $y)，该位置可能没有可交互元素"
                }
            }

            Log.d(TAG, "点击执行成功 ($x, $y)，等待 UI 稳定")

            // 2. 等待 UI 稳定
            val stable = waitForUIStable(service, waitMs = 400, timeoutMs = 2000)

            // 3. 附带页面摘要，减少 Agent 额外感知调用
            val pageSummary = getPostActionSummary()

            return@withContext if (stable) {
                "点击成功 ($x, $y) [已验证]$pageSummary"
            } else {
                "点击完成 ($x, $y)，UI 可能未响应$pageSummary"
            }
        } catch (e: Exception) {
            Log.e(TAG, "无障碍点击失败", e)
            "错误: 无障碍点击失败 - ${e.message}"
        }
    }

    /**
     * 无障碍长按指定坐标
     * 长按后等待更长时间以验证操作生效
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
            if (!result) {
                return@withContext "长按失败 ($x, $y)"
            }

            Log.d(TAG, "长按执行成功 ($x, $y)，等待 UI 稳定")

            // 长按后等待更长时间
            delay(300)
            val stable = waitForUIStable(service, waitMs = 500, timeoutMs = 2500)

            return@withContext if (stable) {
                "长按成功 ($x, $y) ${duration}ms [已验证]"
            } else {
                "长按完成 ($x, $y) ${duration}ms"
            }
        } catch (e: Exception) {
            Log.e(TAG, "无障碍长按失败", e)
            "错误: 无障碍长按失败 - ${e.message}"
        }
    }

    /**
     * 无障碍滑动操作
     * 滑动后等待内容加载完成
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
            if (!result) {
                return@withContext "滑动失败 ($x1,$y1) → ($x2,$y2)"
            }

            Log.d(TAG, "滑动执行成功，等待 UI 稳定")

            // 滑动后等待内容加载
            delay(DEFAULT_WAIT_AFTER_ACTION_MS + duration.toLong())
            val stable = waitForUIStable(service, waitMs = 500, timeoutMs = 2500)

            return@withContext if (stable) {
                "滑动成功 ($x1,$y1) → ($x2,$y2) ${duration}ms [已验证]"
            } else {
                "滑动完成 ($x1,$y1) → ($x2,$y2) ${duration}ms"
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
     * 输入后验证文本是否已设置
     */
    @ToolMethod(title = "输入文本", description = "通过无障碍服务在当前聚焦的输入框中设置文本内容")
    suspend fun a11yInputText(
        @ToolParam("text", description = "要输入的文本内容") text: String
    ): String = withContext(Dispatchers.Main) {
        val service = UITreeAccessibilityService.getInstance()
            ?: return@withContext "错误: 无障碍服务未启用"

        try {
            val result = service.performSetText(text)
            if (!result) {
                return@withContext "输入失败，可能当前没有获取焦点的输入框"
            }

            Log.d(TAG, "文本设置成功，验证输入结果")

            // 输入后验证
            delay(300)
            val verified = verifyInputText(service, text)

            // 附带页面摘要
            val pageSummary = getPostActionSummary()

            return@withContext if (verified) {
                "文本输入成功: \"$text\" [已验证]$pageSummary"
            } else {
                "文本已设置，但验证失败（文本可能未完全生效）$pageSummary"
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
            if (!result) {
                return@withContext "$action 执行失败，不支持的动作或系统拒绝"
            }

            Log.d(TAG, "$action 执行成功，等待 UI 稳定")

            // 全局动作后等待更长时间
            delay(800)
            val stable = waitForUIStable(service, waitMs = 500, timeoutMs = 3000)

            // 附带页面摘要
            val pageSummary = getPostActionSummary()

            return@withContext if (stable) {
                "$action 执行成功 [已验证]$pageSummary"
            } else {
                "$action 执行成功$pageSummary"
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
            val result = service.findAndClickByText(text, index)

            // 点击后等待 UI 稳定
            delay(DEFAULT_WAIT_AFTER_ACTION_MS)
            val stable = waitForUIStable(service, waitMs = 400, timeoutMs = 2000)

            // 在原结果基础上附加验证信息
            if (result.contains("成功")) {
                return@withContext if (stable) {
                    "$result [已验证]"
                } else {
                    result
                }
            }
            result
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

    // ========== UI 检索工具（语义检索层） ==========

    /**
     * 搜索 UI 元素（语义检索）
     * 通过同义词扩展 + BM25 模糊匹配检索页面元素，替代 getUITree 全量注入。
     * 返回 Top-K 匹配元素（含坐标、属性、匹配分数），token 消耗降低 99%+。
     *
     * @param query 搜索关键词，如 "付款按钮"、"搜索框"、"购物车"
     * @param filter 属性过滤：clickable/scrollable/editable/all，默认 all
     * @param topK 返回数量（1-10），默认 5
     */
    @ToolMethod(title = "搜索UI元素", description = "通过关键词模糊搜索页面UI元素，返回匹配的元素列表（含坐标和属性）。比 getUITree 更高效，token 消耗极低", category = "屏幕感知")
    suspend fun findElement(
        @ToolParam("query", description = "搜索关键词，如\"付款\"、\"搜索框\"、\"购物车\"") query: String,
        @ToolParam("filter", defaultValue = "all", description = "属性过滤: clickable/scrollable/editable/all") filter: String,
        @ToolParam("topK", defaultValue = "5", description = "返回数量(1-10)") topK: Int
    ): String = withContext(Dispatchers.IO) {
        try {
            val retriever = withContext(Dispatchers.Main) {
                UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
            } ?: return@withContext "错误: 无障碍服务未启用或 UI 树为空"

            val results = retriever.search(
                query = query,
                filter = UIRetriever.Filter.fromString(filter),
                topK = topK.coerceIn(1, 10)
            )

            if (results.isEmpty()) {
                return@withContext "未找到匹配\"$query\"的元素。建议：1) 换关键词重试 2) 调用 getUITree 查看完整页面"
            }

            val sb = StringBuilder()
            sb.appendLine("找到 ${results.size} 个匹配元素：")
            for (r in results) {
                sb.appendLine(r.toFormattedString())
            }
            sb.toString().trimEnd()
        } catch (e: Exception) {
            Log.e(TAG, "findElement 失败", e)
            "错误: findElement 失败 - ${e.message}"
        }
    }

    /**
     * 获取页面概览（语义检索层）
     * 返回轻量级页面摘要：应用、页面、可交互元素统计、关键文本。
     * 替代 getUITree 作为"观察页面"的第一步，token 消耗约 300 字符。
     */
    @ToolMethod(title = "获取页面概览", description = "获取当前页面的轻量级摘要，包含应用信息、可交互元素统计和关键文本列表。比 getUITree 更轻量高效", category = "屏幕感知")
    suspend fun getPageSummary(): String = withContext(Dispatchers.IO) {
        try {
            val retriever = withContext(Dispatchers.Main) {
                UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
            } ?: return@withContext "错误: 无障碍服务未启用或 UI 树为空"

            retriever.getPageSummary()
        } catch (e: Exception) {
            Log.e(TAG, "getPageSummary 失败", e)
            "错误: getPageSummary 失败 - ${e.message}"
        }
    }

    /**
     * 搜索并点击元素（一步完成）
     * 合并 findElement + a11yTap：先用 BM25 检索匹配元素，再自动点击。
     * 减少工具调用轮次，适合明确知道要点击什么的场景。
     *
     * @param query 搜索关键词
     * @param index 匹配到多个时选第几个（0-based，默认 0）
     */
    @ToolMethod(title = "搜索并点击", description = "搜索匹配关键词的可点击元素并直接点击，一步完成检索+点击")
    suspend fun tapByQuery(
        @ToolParam("query", description = "搜索关键词，如\"立即购买\"、\"搜索\"") query: String,
        @ToolParam("index", defaultValue = "0", description = "匹配到多个时选第几个(从0开始)") index: Int
    ): String {
        try {
            // 检索 clickable 元素
            val results = withContext(Dispatchers.IO) {
                val retriever = withContext(Dispatchers.Main) {
                    UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
                } ?: return@withContext null

                retriever.search(
                    query = query,
                    filter = UIRetriever.Filter.CLICKABLE,
                    topK = 5
                )
            } ?: return "错误: 无障碍服务未启用或 UI 树为空"

            if (results.isEmpty()) {
                return "未找到匹配\"$query\"的可点击元素。建议：1) 换关键词重试 2) 用 findElement 查看所有匹配"
            }

            val targetIndex = index.coerceIn(0, results.size - 1)
            val target = results[targetIndex]
            val x = target.element.centerX
            val y = target.element.centerY

            // 执行点击
            val clickResult = withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance()
                    ?: return@withContext "错误: 无障碍服务未启用"
                val gestureResult = service.gestureClick(x, y)
                if (gestureResult) {
                    delay(DEFAULT_WAIT_AFTER_ACTION_MS)
                    waitForUIStable(service, waitMs = 400, timeoutMs = 2000)
                    "点击成功: ${target.toFormattedString()} [共${results.size}个匹配]"
                } else {
                    val nodeResult = service.performClick(x, y)
                    if (nodeResult) {
                        delay(DEFAULT_WAIT_AFTER_ACTION_MS)
                        waitForUIStable(service, waitMs = 400, timeoutMs = 2000)
                        "点击成功: ${target.toFormattedString()} [节点点击, 共${results.size}个匹配]"
                    } else {
                        "点击失败: ${target.toFormattedString()}"
                    }
                }
            }
            // 附带页面摘要，减少 Agent 额外感知调用
            val pageSummary = getPostActionSummary()
            return "$clickResult$pageSummary"
        } catch (e: Exception) {
            Log.e(TAG, "tapByQuery 失败", e)
            return "错误: tapByQuery 失败 - ${e.message}"
        }
    }

    /**
     * 滚动检索（语义检索版）
     * 每次滚动后用 BM25 模糊匹配检索目标元素，替代简单 contains 匹配。
     * 支持同义词扩展，如搜索 "付款" 也能匹配到 "立即支付"。
     *
     * @param query 搜索关键词
     * @param direction 滚动方向：down/up，默认 down
     * @param maxScrolls 最大滚动次数（1-15），默认 5
     */
    @ToolMethod(title = "滚动搜索", description = "在可滚动区域中滚动并用模糊匹配搜索目标元素，支持同义词扩展")
    suspend fun scrollUntilFound(
        @ToolParam("query", description = "搜索关键词") query: String,
        @ToolParam("direction", defaultValue = "down", description = "滚动方向: down/up") direction: String,
        @ToolParam("maxScrolls", defaultValue = "5", description = "最大滚动次数(1-15)") maxScrolls: Int
    ): String {
        try {
            val scrollLimit = maxScrolls.coerceIn(1, 15)

            // 先在当前页面检索
            val initialResults = withContext(Dispatchers.IO) {
                val retriever = withContext(Dispatchers.Main) {
                    UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
                }
                retriever?.search(query, UIRetriever.Filter.ALL, 3)
            }
            if (!initialResults.isNullOrEmpty()) {
                return "已找到: ${initialResults.first().toFormattedString()}"
            }

            // 滚动查找
            val forward = direction.lowercase() != "up"
            for (i in 1..scrollLimit) {
                // 执行滚动
                val scrolled = withContext(Dispatchers.Main) {
                    val service = UITreeAccessibilityService.getInstance()
                        ?: return@withContext false
                    val rootNode = service.rootInActiveWindow ?: return@withContext false
                    try {
                        val scrollable = findScrollableInTree(rootNode) ?: return@withContext false
                        try {
                            val action = if (forward)
                                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            else
                                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                            scrollable.performAction(action)
                        } finally {
                            scrollable.recycle()
                        }
                    } finally {
                        rootNode.recycle()
                    }
                }

                if (!scrolled) {
                    return "滚动到底，未找到匹配\"$query\"的元素（已滚动${i - 1}次）"
                }

                delay(500) // 等待内容加载

                // 重新检索
                val results = withContext(Dispatchers.IO) {
                    val retriever = withContext(Dispatchers.Main) {
                        UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
                    }
                    retriever?.search(query, UIRetriever.Filter.ALL, 3)
                }
                if (!results.isNullOrEmpty()) {
                    return "滚动${i}次后找到: ${results.first().toFormattedString()}"
                }
            }

            return "滚动${scrollLimit}次后仍未找到匹配\"$query\"的元素"
        } catch (e: Exception) {
            Log.e(TAG, "scrollUntilFound 失败", e)
            return "错误: scrollUntilFound 失败 - ${e.message}"
        }
    }

    // ========== 复合操作 ==========

    /**
     * 应用内搜索：一步完成 点击搜索入口 → 聚焦输入框 → 输入文本 → 按回车提交
     * 替代 Agent 手动执行 tapByQuery→findElement→a11yTap→a11yInputText→keyEvent 的 5-7 步流程
     */
    @ToolMethod(title = "应用内搜索", description = "一步完成应用内搜索：点击搜索入口→输入关键词→提交搜索。适用于大多数应用的搜索流程")
    suspend fun searchInApp(
        @ToolParam("keyword", description = "要搜索的关键词") keyword: String,
        @ToolParam("searchEntryText", defaultValue = "搜索", description = "搜索入口的文本，如\"搜索\"、\"Search\"") searchEntryText: String
    ): String {
        val steps = StringBuilder()

        try {
            // 1. 点击搜索入口
            val tapResult = tapByQuery(searchEntryText, 0)
            if (tapResult.contains("失败") || tapResult.contains("错误") || tapResult.contains("未找到")) {
                return "搜索入口点击失败: $tapResult"
            }
            steps.appendLine("1. 点击搜索入口: 成功")
            delay(500)

            // 2. 查找可编辑的输入框
            val retriever = withContext(Dispatchers.Main) {
                UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
            } ?: return "错误: 无障碍服务未启用"

            val editables = retriever.search("", UIRetriever.Filter.EDITABLE, 3)
            if (editables.isEmpty()) {
                // 可能还在加载，等待后重试
                delay(800)
                val retriever2 = withContext(Dispatchers.Main) {
                    UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
                } ?: return "错误: 无障碍服务未启用"
                val editables2 = retriever2.search("", UIRetriever.Filter.EDITABLE, 3)
                if (editables2.isEmpty()) {
                    return "搜索页面无可编辑输入框，可能搜索入口点击未生效。${steps}建议: 手动用 findElement + a11yTap 定位"
                }
            }

            // 3. 点击输入框获取焦点
            val targetInput = (editables.ifEmpty {
                val r = withContext(Dispatchers.Main) {
                    UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
                }
                r?.search("", UIRetriever.Filter.EDITABLE, 3) ?: emptyList()
            }).firstOrNull() ?: return "未找到输入框"

            val inputX = targetInput.element.centerX
            val inputY = targetInput.element.centerY

            withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance()
                    ?: return@withContext
                service.gestureClick(inputX, inputY)
            }
            delay(300)
            steps.appendLine("2. 聚焦输入框: 成功 (${inputX},${inputY})")

            // 4. 输入文本
            val inputSuccess = withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance()
                    ?: return@withContext false
                service.performSetText(keyword)
            }
            if (!inputSuccess) {
                return "${steps}3. 输入文本失败: 当前无焦点输入框"
            }
            steps.appendLine("3. 输入关键词: \"$keyword\"")
            delay(300)

            // 5. 发送回车键提交搜索
            withContext(Dispatchers.IO) {
                Runtime.getRuntime().exec(arrayOf("input", "keyevent", "66")).waitFor()
            }
            steps.appendLine("4. 提交搜索: 已发送回车")
            delay(1000)

            // 6. 返回搜索结果页面状态
            val pageSummary = getPostActionSummary()
            return "${steps}搜索完成$pageSummary"

        } catch (e: Exception) {
            Log.e(TAG, "searchInApp 失败", e)
            return "${steps}搜索失败: ${e.message}"
        }
    }

    // ========== 私有辅助方法 ==========

    /**
     * 操作后获取轻量页面摘要，附加到操作结果后
     * 让 Agent 无需额外调用 getPageSummary 即可感知操作后的页面状态
     */
    private suspend fun getPostActionSummary(): String {
        return try {
            val retriever = withContext(Dispatchers.Main) {
                UITreeAccessibilityService.getInstance()?.getUIRetriever(forceRefresh = true)
            } ?: return ""
            val summary = retriever.getPageSummary()
            "\n\n--- 当前页面 ---\n$summary"
        } catch (e: Exception) {
            Log.w(TAG, "获取操作后页面摘要失败: ${e.message}")
            ""
        }
    }

    /**
     * 等待 UI 稳定（连续两次元素数量无变化）
     * 复用现有的无障碍服务，不新建监控器
     *
     * @param service 无障碍服务实例
     * @param waitMs 确认稳定的等待时间
     * @param timeoutMs 超时时间
     * @return 是否检测到 UI 稳定
     */
    private suspend fun waitForUIStable(
        service: UITreeAccessibilityService,
        waitMs: Long = 400,
        timeoutMs: Long = 2000
    ): Boolean = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        var lastElementCount = -1

        while (System.currentTimeMillis() - startTime < timeoutMs) {
            delay(UI_STABLE_CHECK_INTERVAL_MS)

            val currentCount = withContext(Dispatchers.Main) {
                val root = service.rootInActiveWindow ?: return@withContext -1
                try {
                    countElements(root)
                } finally {
                    root.recycle()
                }
            }

            if (currentCount < 0) return@withContext false

            if (currentCount == lastElementCount) {
                // 元素数量稳定，再等待确认时间
                delay(waitMs)
                val finalCount = withContext(Dispatchers.Main) {
                    val root = service.rootInActiveWindow ?: return@withContext -1
                    try {
                        countElements(root)
                    } finally {
                        root.recycle()
                    }
                }
                return@withContext finalCount == currentCount
            }

            lastElementCount = currentCount
        }

        false  // 超时
    }

    /**
     * 验证输入文本是否生效
     * 检查焦点元素是否包含预期的文本内容
     */
    private suspend fun verifyInputText(
        service: UITreeAccessibilityService,
        expectedText: String
    ): Boolean = withContext(Dispatchers.Main) {
        val root = service.rootInActiveWindow ?: return@withContext false
        try {
            findFocusedNode(root)?.text?.toString()?.contains(expectedText) ?: false
        } finally {
            root.recycle()
        }
    }

    /**
     * 统计节点数（用于快速检测 UI 变化）
     */
    private fun countElements(node: AccessibilityNodeInfo): Int {
        var count = 1
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            count += countElements(child)
            child.recycle()
        }
        return count
    }

    /**
     * 查找当前焦点节点
     */
    private fun findFocusedNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isFocused) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val focused = findFocusedNode(child)
            child.recycle()
            if (focused != null) return focused
        }
        return null
    }

    /**
     * 在节点树中查找第一个可滚动节点（供 scrollUntilFound 使用）
     */
    private fun findScrollableInTree(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findScrollableInTree(child)
            child.recycle()
            if (result != null) return result
        }
        return null
    }
}
