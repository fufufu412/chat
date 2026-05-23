package com.example.chat.infra.localtool.tools

import android.content.Context
import android.util.Log
import com.example.chat.infra.service.accessibility.UITree
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * UI 树工具类
 * 通过无障碍服务获取当前屏幕的 UI 树结构化数据
 */
class UITreeTool(private val context: Context) {

    companion object {
        private const val TAG = "UITreeTool"
    }

    /**
     * 获取当前屏幕的 UI 树结构化数据
     * 通过无障碍服务获取精确的 UI 元素列表，包含元素索引、类型、文本、坐标、交互状态
     *
     * @return UI 树结构化数据，无障碍服务不可用时返回错误提示
     */
    suspend fun getUITree(): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "开始获取 UI 树")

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
}
