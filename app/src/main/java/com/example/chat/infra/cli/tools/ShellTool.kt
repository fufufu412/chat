package com.example.chat.infra.cli.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.anno.ToolParam
import com.example.chat.infra.cli.security.SecurityValidator
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.coroutines.resume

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
     * 优先使用无障碍服务点击（更可靠），失败时 fallback 到 shell input tap
     */
    suspend fun tap(
        @ToolParam("x") x: Int,
        @ToolParam("y") y: Int
    ): String {
        // 优先尝试无障碍服务点击
        val service = UITreeAccessibilityService.getInstance()
        if (service != null) {
            try {
                val clicked = withContext(Dispatchers.Main) {
                    service.performClick(x, y)
                }
                if (clicked) {
                    return "点击成功 ($x, $y) [无障碍]"
                }
                Log.d(TAG, "无障碍点击未命中 ($x, $y)，fallback 到 shell")
            } catch (e: Exception) {
                Log.w(TAG, "无障碍点击异常，fallback 到 shell", e)
            }
        }
        // fallback: shell input tap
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
     * 自动先清空输入框已有内容（Ctrl+A 全选 + Delete），再输入新文本
     * 纯 ASCII 文本使用 input text 命令，含中文等非 ASCII 字符时使用剪贴板粘贴方式
     */
    suspend fun inputText(
        @ToolParam("text") text: String
    ): String {
        // 先清空输入框：Ctrl+A 全选 + Delete
        executeAllowedCommand("input keycombination 113 29")
        kotlinx.coroutines.delay(50)
        executeAllowedCommand("input keyevent 67")
        kotlinx.coroutines.delay(50)

        val isAsciiOnly = text.all { it.code in 0..127 }
        if (isAsciiOnly) {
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

        // 非 ASCII 文本（中文等）：通过剪贴板粘贴
        return inputTextViaClipboard(text)
    }

    /**
     * 通过剪贴板粘贴方式输入文本
     * 1. 将文本写入系统剪贴板
     * 2. 通过 Shizuku 执行 input keyevent 279 (KEYCODE_PASTE) 模拟粘贴
     */
    private suspend fun inputTextViaClipboard(text: String): String = withContext(Dispatchers.IO) {
        try {
            // ClipboardManager 需要在主线程操作
            suspendCancellableCoroutine<Unit> { continuation ->
                Handler(Looper.getMainLooper()).post {
                    try {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("input", text)
                        clipboard.setPrimaryClip(clip)
                        continuation.resume(Unit)
                    } catch (e: Exception) {
                        Log.e(TAG, "设置剪贴板失败", e)
                        continuation.resume(Unit)
                    }
                }
            }

            // 短暂等待剪贴板同步
            kotlinx.coroutines.delay(100)

            // 模拟粘贴操作
            executeAllowedCommand("input keyevent 279")
        } catch (e: Exception) {
            Log.e(TAG, "剪贴板输入失败", e)
            "错误: 剪贴板输入失败 - ${e.message}"
        }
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

    // ========== Shizuku 权限管理 ==========

    /**
     * 确保 Shizuku 权限已授予
     * 如果 binder 存活但未授权，主动请求权限并挂起等待结果
     */
    private suspend fun ensureShizukuPermission(): Boolean {
        if (!Shizuku.pingBinder()) {
            Log.w(TAG, "Shizuku binder 不可用，请确保 Shizuku 已启动")
            return false
        }

        if (Shizuku.isPreV11()) {
            Log.w(TAG, "Shizuku 版本过低（pre-v11），不支持")
            return false
        }

        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            return true
        }

        if (Shizuku.shouldShowRequestPermissionRationale()) {
            Log.w(TAG, "用户已选择'拒绝且不再询问'，无法请求权限")
            return false
        }

        // 挂起等待权限结果
        return suspendCancellableCoroutine { continuation ->
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (continuation.isActive) {
                            continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)

            continuation.invokeOnCancellation {
                Shizuku.removeRequestPermissionResultListener(listener)
            }
        }
    }

    // ========== Shizuku 执行引擎 ==========

    /**
     * 通过 Shizuku 执行 Shell 命令
     * 使用 IShizukuService.newProcess() 创建远程进程
     */
    private suspend fun executeViaShizuku(command: String): String = withContext(Dispatchers.IO) {
        if (!ensureShizukuPermission()) {
            return@withContext "错误: Shizuku 不可用或未授权。请确保 Shizuku 已启动并已授权本应用。"
        }

        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                val binder = Shizuku.getBinder()
                    ?: return@withTimeout "错误: Shizuku Binder 不可用"
                val service = IShizukuService.Stub.asInterface(binder)
                val remoteProcess = service.newProcess(
                    arrayOf("sh", "-c", command), null, null
                )

                val stdout = BufferedReader(InputStreamReader(
                    ParcelFileDescriptor.AutoCloseInputStream(remoteProcess.inputStream)
                ))
                val stderr = BufferedReader(InputStreamReader(
                    ParcelFileDescriptor.AutoCloseInputStream(remoteProcess.errorStream)
                ))

                val output = stdout.readText().trim()
                val error = stderr.readText().trim()
                val exitCode = remoteProcess.waitFor()

                stdout.close()
                stderr.close()

                if (exitCode == 0) {
                    output.ifEmpty { "命令执行成功" }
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
