package com.example.chat.infra.localtool.tools

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.example.chat.infra.localtool.anno.DangerousOp
import com.example.chat.infra.localtool.anno.DangerousOperation
import com.example.chat.infra.localtool.anno.ToolParam
import com.example.chat.infra.localtool.security.SecurityValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Shell 命令执行工具
 * 通过 Shizuku 在 ADB 权限级别执行 Shell 命令
 *
 * 安全机制：
 * - 黑名单：永久禁止危险命令（rm -rf, reboot 等）
 * - 白名单：允许直接执行的安全命令前缀（input, am, pm 等）
 * - 非白名单命令：标记为 @DangerousOp，需用户授权后执行
 */
class ShellTool(private val context: Context) {

    companion object {
        private const val TAG = "ShellTool"
        private const val DEFAULT_TIMEOUT_MS = 10_000L
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1002
    }

    // ========== Shizuku 状态检查 ==========

    /**
     * 检查 Shizuku 是否可用且已授权
     */
    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder() && hasShizukuPermission()
        } catch (e: Exception) {
            Log.w(TAG, "Shizuku 不可用: ${e.message}")
            false
        }
    }

    private fun hasShizukuPermission(): Boolean {
        return try {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 请求 Shizuku 权限
     */
    fun requestShizukuPermission() {
        if (!Shizuku.isPreV11()) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        }
    }

    // ========== 通用命令执行 ==========

    /**
     * 执行 Shell 命令（通用入口）
     * - 黑名单命令直接拒绝
     * - 白名单命令直接执行
     * - 其他命令需要用户授权（通过 @DangerousOp 触发授权弹窗）
     *
     * 注意：白名单命令会在 ShellTool 内部 fast-path 直接执行，
     * 非白名单命令通过 ToolInvoker 的 DangerousOp 机制触发授权流程
     */
    @DangerousOp(DangerousOperation.EXECUTE_SHELL)
    suspend fun executeCommand(
        @ToolParam("command") command: String
    ): String = withContext(Dispatchers.IO) {
        val validation = SecurityValidator.validateShellCommand(command)
        if (!validation.isValid) {
            return@withContext "错误: ${validation.errorMessage}"
        }
        executeViaShizuku(validation.sanitizedData ?: command)
    }

    /**
     * 内部执行：白名单命令的 fast-path（跳过 DangerousOp 检查）
     */
    private suspend fun executeAllowedCommand(command: String): String = withContext(Dispatchers.IO) {
        val validation = SecurityValidator.validateShellCommand(command)
        if (!validation.isValid) {
            return@withContext "错误: ${validation.errorMessage}"
        }
        executeViaShizuku(validation.sanitizedData ?: command)
    }

    // ========== 便捷方法（白名单内，无需授权） ==========

    /**
     * 点击屏幕指定坐标
     */
    suspend fun tap(
        @ToolParam("x") x: Int,
        @ToolParam("y") y: Int
    ): String {
        return executeAllowedCommand("input tap $x $y")
    }

    /**
     * 长按屏幕指定坐标
     */
    suspend fun longPress(
        @ToolParam("x") x: Int,
        @ToolParam("y") y: Int,
        @ToolParam("duration", defaultValue = "1000") duration: Int
    ): String {
        // 长按通过 swipe 同一点实现
        return executeAllowedCommand("input swipe $x $y $x $y $duration")
    }

    /**
     * 滑动操作
     */
    suspend fun swipe(
        @ToolParam("x1") x1: Int,
        @ToolParam("y1") y1: Int,
        @ToolParam("x2") x2: Int,
        @ToolParam("y2") y2: Int,
        @ToolParam("duration", defaultValue = "300") duration: Int
    ): String {
        return executeAllowedCommand("input swipe $x1 $y1 $x2 $y2 $duration")
    }

    /**
     * 输入文本（需先点击输入框获取焦点）
     */
    suspend fun inputText(
        @ToolParam("text") text: String
    ): String {
        // 对特殊字符进行转义
        val escaped = text.replace(" ", "%s")
            .replace("\"", "\\\"")
            .replace("'", "\\'")
            .replace("&", "\\&")
            .replace("<", "\\<")
            .replace(">", "\\>")
            .replace("|", "\\|")
            .replace(";", "\\;")
        return executeAllowedCommand("input text $escaped")
    }

    /**
     * 发送按键事件
     * 常用 keyCode: BACK=4, HOME=3, ENTER=66, TAB=61, DEL=67
     */
    suspend fun keyEvent(
        @ToolParam("keyCode") keyCode: Int
    ): String {
        return executeAllowedCommand("input keyevent $keyCode")
    }

    /**
     * 通过 am start 启动 Activity
     */
    suspend fun startActivity(
        @ToolParam("component") component: String
    ): String {
        return executeAllowedCommand("am start -n $component")
    }

    // ========== Shizuku 执行引擎 ==========

    /**
     * 通过 Shizuku 执行 Shell 命令
     */
    private suspend fun executeViaShizuku(command: String): String = withContext(Dispatchers.IO) {
        if (!isShizukuAvailable()) {
            return@withContext "错误: Shizuku 不可用或未授权。请确保 Shizuku 已启动并已授权本应用。"
        }

        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = BufferedReader(InputStreamReader(process.inputStream))
                val stderr = BufferedReader(InputStreamReader(process.errorStream))

                val output = stdout.readText().trim()
                val error = stderr.readText().trim()
                val exitCode = process.waitFor()

                stdout.close()
                stderr.close()

                if (exitCode == 0) {
                    if (output.isEmpty()) "命令执行成功" else output
                } else {
                    "错误: 命令退出码 $exitCode${if (error.isNotEmpty()) "\n$error" else ""}"
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Shell 执行失败: ${e.message}", e)
            "错误: Shell 执行失败 - ${e.message}"
        }
    }
}
