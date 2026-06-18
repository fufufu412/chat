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
 * Shell 命令执行工具（重构版）。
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
 */
@Tool(name = "ShellTool", category = "设备操控")
class ShellTool(private val context: Context) {

    companion object {
        private const val TAG = "ShellTool"
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1002
        private const val SHIZUKU_PERMISSION_TIMEOUT_MS = 60_000L

        // 强校验组件名格式：包名/[.]ActivityName
        private val COMPONENT_REGEX = Regex("""^[a-zA-Z][\w.]*\/\.?[\w.\$]+$""")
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

    // ========== 便捷方法（参数已结构化，argv 直接构造） ==========

    @ToolMethod(title = "点击屏幕", description = "通过 Shizuku 点击屏幕指定坐标位置")
    suspend fun tap(
        @ToolParam("x", description = "点击位置的横坐标(像素)") x: Int,
        @ToolParam("y", description = "点击位置的纵坐标(像素)") y: Int
    ): String = runWithPolicy(
        ShellCommand(listOf("input", "tap", x.toString(), y.toString()))
    )

    @ToolMethod(title = "长按屏幕", description = "通过 Shizuku 长按屏幕指定坐标位置")
    suspend fun longPress(
        @ToolParam("x", description = "点击位置的横坐标(像素)") x: Int,
        @ToolParam("y", description = "点击位置的纵坐标(像素)") y: Int,
        @ToolParam("duration", defaultValue = "1000", description = "持续时间(毫秒)") duration: Int
    ): String = runWithPolicy(
        ShellCommand(
            listOf(
                "input", "swipe",
                x.toString(), y.toString(), x.toString(), y.toString(),
                duration.toString()
            )
        )
    )

    @ToolMethod(title = "滑动屏幕", description = "通过 Shizuku 执行滑动手势")
    suspend fun swipe(
        @ToolParam("x1", description = "起始点横坐标(像素)") x1: Int,
        @ToolParam("y1", description = "起始点纵坐标(像素)") y1: Int,
        @ToolParam("x2", description = "终止点横坐标(像素)") x2: Int,
        @ToolParam("y2", description = "终止点纵坐标(像素)") y2: Int,
        @ToolParam("duration", defaultValue = "300", description = "持续时间(毫秒)") duration: Int
    ): String = runWithPolicy(
        ShellCommand(
            listOf(
                "input", "swipe",
                x1.toString(), y1.toString(), x2.toString(), y2.toString(),
                duration.toString()
            )
        )
    )

    /**
     * 输入文本。
     *
     * 重构要点：
     * - argv 直传 `input text <整段>`，无需任何 shell 转义
     * - 中文等非 ASCII 同样走 argv 路径（Android `input text` 在多数 ROM 上支持 UTF-8）
     * - 不再使用剪贴板路径，避免敏感数据泄漏到系统剪贴板
     * - 先清空再输入，仍然分两次 IPC（input 命令本身不支持组合）
     */
    @ToolMethod(title = "输入文本", description = "在当前聚焦的输入框中输入文本")
    suspend fun inputText(
        @ToolParam("text", description = "要输入的文本内容") text: String
    ): String {
        // 清空：Ctrl+A 全选 + Delete
        runWithPolicy(ShellCommand(listOf("input", "keycombination", "113", "29")))
        kotlinx.coroutines.delay(50)
        runWithPolicy(ShellCommand(listOf("input", "keyevent", "67")))
        kotlinx.coroutines.delay(50)

        // 直接 argv 传整段文本作为单参；不做 shell 转义（远端不再走 sh）
        return runWithPolicy(ShellCommand(listOf("input", "text", text)))
    }

    @ToolMethod(
        title = "发送按键",
        description = "发送 Android 按键事件。常用键值: BACK=4, HOME=3, ENTER=66, TAB=61, DEL=67, VOLUME_UP=24, VOLUME_DOWN=25"
    )
    suspend fun keyEvent(
        @ToolParam("keyCode", description = "Android KeyEvent 键值") keyCode: Int
    ): String = runWithPolicy(
        ShellCommand(listOf("input", "keyevent", keyCode.toString()))
    )

    @ToolMethod(title = "启动页面", description = "通过 am start 启动指定的 Activity")
    suspend fun startActivity(
        @ToolParam("component", description = "组件名，格式: 包名/Activity全名") component: String
    ): String {
        if (!COMPONENT_REGEX.matches(component)) {
            return "错误: component 格式不合法，应为 包名/.类名 或 包名/全限定类名"
        }
        return runWithPolicy(ShellCommand(listOf("am", "start", "-n", component)))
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
     *
     * NeedAuth 在便捷方法路径上不应出现（便捷方法的 argv 完全可控）；
     * 若意外出现，返回明确错误而不是默默执行。
     */
    private suspend fun runWithPolicy(cmd: ShellCommand): String {
        when (val decision = ShellPolicy.decide(cmd)) {
            is Decision.Deny -> return "错误: ${decision.reason}"
            is Decision.NeedAuth -> {
                // 便捷方法到达这里属于编程错误：argv 由我们构造但未通过白名单
                Log.w(TAG, "命令未通过白名单: ${cmd.toDisplay()} -> ${decision.reason}")
                return "错误: 该命令需要授权（${decision.reason}），请使用通用入口 executeCommand 触发授权流程"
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
