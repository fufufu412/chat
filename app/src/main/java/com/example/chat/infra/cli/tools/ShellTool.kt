package com.example.chat.infra.cli.tools

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.shell.Decision
import com.example.chat.infra.cli.shell.ShellCommand
import com.example.chat.infra.cli.shell.ShellExecutor
import com.example.chat.infra.cli.shell.ShellPolicy
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/**
 * Shell 命令执行工具。
 *
 * 通过 Shizuku 在 ADB 权限级别执行 Shell 命令。本类已退化为 facade，
 * 真实的策略 / 执行职责分散在 [ShellPolicy] / [ShellExecutor] 中。
 *
 * 关键安全特性：
 * - 所有命令最终走 argv 直传 [ShellExecutor.run]，**绕过 sh -c**，无字符串拼接注入
 * - 程序级硬禁止（rm/dd/reboot/su/...）+ 子命令枚举白名单
 * - 通用入口 [executeCommand] 拒绝任何 shell 元字符
 * - 非白名单命令通过 [ToolInvoker] 的 `whitelistMethod` 回调走授权弹窗
 *
 * 关键性能特性：
 * - stdout/stderr 并行读，避免管道死锁
 * - 输出限制 256KB，避免 OOM
 * - 异常/超时强制销毁远端进程
 *
 * 结构化设备操控（点击/滑动/输入/按键/启动页面）见 [DeviceControlTool]。
 */
@Tool(name = "ShellTool", category = "命令执行")
class ShellTool(private val context: Context) {

    companion object {
        private const val TAG = "ShellTool"
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1002
        private const val SHIZUKU_PERMISSION_TIMEOUT_MS = 60_000L
    }

    private val executor = ShellExecutor()

    // ========== 通用入口 ==========

    /**
     * 通用命令入口。
     * - 拒绝任何 shell 元字符
     * - argv 解析后交给 [ShellPolicy] 决策
     * - 非白名单 → ToolInvoker 通过 [isCommandWhitelistedForArgs] 触发授权弹窗
     */
    @ToolMethod(
        title = "执行命令",
        description = "通过 Shizuku 以 ADB 权限执行 Shell 命令。白名单命令(input/am/pm/wm 等只读子命令)直接执行，其他命令需要用户授权。命令参数不允许包含 ; & | \$ ` 等元字符。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_SHELL, whitelistMethod = "isCommandWhitelistedForArgs")
    suspend fun executeCommand(
        @ToolParam("command", description = "要执行的 Shell 命令") command: String
    ): String {
        val cmd = parseToShellCommand(command)
            ?: return "错误: 命令参数解析失败（可能含 ; & | \$ ` 等不允许的元字符或未闭合引号）"
        return runWithPolicy(cmd)
    }

    /**
     * 由 [com.example.chat.infra.cli.core.ToolInvoker] 通过反射调用：
     * 返回 true → 跳过授权弹窗直接执行；false → 弹窗授权。
     *
     * 这一钩子让 [ShellPolicy] 的 Allow / NeedAuth 决策能正确驱动 ToolInvoker 的授权流程。
     * Deny 路径不在这里处理（由 [runWithPolicy] 在执行前再判一次并返回明确错误）。
     */
    @Suppress("unused") // 反射调用
    fun isCommandWhitelistedForArgs(args: Map<String, Any?>): Boolean {
        val command = args["command"] as? String ?: return false
        val cmd = parseToShellCommand(command) ?: return false
        return ShellPolicy.decide(cmd) is Decision.Allow
    }

    // ========== 内部 ==========

    /** 通用入口的安全字符串解析；任何元字符直接拒绝 */
    private fun parseToShellCommand(command: String): ShellCommand? {
        val argv = ShellCommand.parseSimple(command) ?: return null
        // 拒绝元字符（再过一道，与 ShellPolicy 形成纵深防御）
        if (argv.any { it.any { c -> c in "`\$;&|<>\n\r" } }) return null
        return try {
            ShellCommand(argv)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "构造 ShellCommand 失败: ${e.message}")
            null
        }
    }

    /**
     * 执行核心：决策 → 权限校验 → ShellExecutor。
     */
    private suspend fun runWithPolicy(cmd: ShellCommand): String {
        when (val decision = ShellPolicy.decide(cmd)) {
            is Decision.Deny -> return "错误: ${decision.reason}"
            is Decision.NeedAuth -> {
                // 通用入口到达这里说明命令不在白名单，由 DangerousOp 流程弹窗授权
                Log.i(TAG, "命令需要授权: ${cmd.toDisplay()} -> ${decision.reason}")
            }
            is Decision.Allow -> Unit
        }

        if (!ensureShizukuPermission()) {
            return "错误: Shizuku 不可用或未授权。请确保 Shizuku 已启动并已授权本应用。"
        }

        return try {
            val result = executor.run(cmd)
            buildString {
                if (result.exitCode == 0) {
                    if (result.stdout.isEmpty()) append("命令执行成功")
                    else append(result.stdout.trim())
                } else {
                    append("错误: 退出码 ${result.exitCode}")
                    if (result.stderr.isNotEmpty()) {
                        append('\n').append(result.stderr.trim())
                    }
                }
                if (result.truncated) append("\n[输出已截断]")
            }
        } catch (e: TimeoutCancellationException) {
            "错误: 命令执行超时"
        } catch (e: ShellExecutor.ShizukuUnavailableException) {
            "错误: ${e.message}"
        } catch (e: Exception) {
            Log.e(TAG, "Shell 执行失败: ${e.message}", e)
            "错误: Shell 执行失败 - ${e.message}"
        }
    }

    /**
     * 确保 Shizuku 权限已授予。
     *
     * 修复要点：
     * - 先注册 listener 再 requestPermission，避免回调早于注册的竞态
     * - request 后立即检查一次权限状态，处理"已授权但不再回调"的边界
     * - 整体 withTimeout(60s)，避免用户拖延导致协程永久挂起
     */
    private suspend fun ensureShizukuPermission(): Boolean {
        if (!Shizuku.pingBinder()) {
            Log.w(TAG, "Shizuku binder 不可用")
            return false
        }
        if (Shizuku.isPreV11()) {
            Log.w(TAG, "Shizuku 版本过低（pre-v11）")
            return false
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            return true
        }
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            Log.w(TAG, "用户已选择'拒绝且不再询问'")
            return false
        }

        return try {
            withTimeout(SHIZUKU_PERMISSION_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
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
                    // 先注册再请求，处理竞态
                    Shizuku.addRequestPermissionResultListener(listener)
                    continuation.invokeOnCancellation {
                        Shizuku.removeRequestPermissionResultListener(listener)
                    }
                    Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
                    // 二次检查：处理"已授权但回调未触发"的边界
                    if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                        Shizuku.removeRequestPermissionResultListener(listener)
                        if (continuation.isActive) continuation.resume(true)
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "Shizuku 权限请求超时")
            false
        }
    }
}
