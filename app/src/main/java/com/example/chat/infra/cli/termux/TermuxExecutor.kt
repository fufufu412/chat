package com.example.chat.infra.cli.termux

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_ARGUMENTS
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_BACKGROUND
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_PATH
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_WORKDIR
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_BASH
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_HOME
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_PKG
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_SERVICE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Termux 命令执行器（单例）。
 *
 * 与旧实现的差异：
 * - 完成检测：PendingIntent 回调（毫秒级），不再轮询 /sdcard 文件
 * - 状态：所有可变状态 per-call 隔离，无线程污染
 * - 资源：超时后下发 kill，避免 Termux 端进程泄漏
 * - 同步：脚本与 .env 按内容哈希缓存，未变化跳过传输
 *
 * 单例的合理性：BroadcastReceiver 的回调入口必须是进程级唯一，
 * 跟着 [TermuxResultReceiver.dispatchResult] 走全局派发是最简单的实现。
 */
object TermuxExecutor {

    private const val TAG = "TermuxExecutor"

    /** Termux 端 PID 文件目录，仅供超时杀进程使用，避开 sdcard */
    private const val PID_DIR = "$TERMUX_HOME/.cache/chatapp"

    /** 命令执行的原始结果，由 Receiver 解析并派发 */
    data class RawResult(
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val errmsg: String?,
    )

    /** App 内部传给 [com.example.chat.infra.cli.tools.TermuxTool] 的最终结果 */
    data class Outcome(
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val timedOut: Boolean = false,
        val errmsg: String? = null,
    )

    // requestId → 等待回调的 deferred
    private val pending = ConcurrentHashMap<String, CompletableDeferred<RawResult>>()

    // termux 内的脚本绝对路径 → sha256，命中则跳过重传
    private val scriptHashCache = ConcurrentHashMap<String, String>()

    // .env 内容的 sha256（一份就够，整文件级别）
    private val envHashCache = AtomicReference<String?>(null)

    // ========== 结果派发（被 Receiver 调用） ==========

    fun dispatchResult(requestId: String, result: RawResult) {
        val deferred = pending.remove(requestId)
        if (deferred == null) {
            // 调用方已超时取消或进程被重建，丢弃即可
            Log.d(TAG, "回调到达但 requestId=$requestId 已无等待者，丢弃")
            return
        }
        deferred.complete(result)
    }

    // ========== 主执行入口 ==========

    /**
     * 执行一条 bash 命令，挂起直到 Termux 回调或超时。
     *
     * @param command   完整 bash 命令（调用方负责拼装 export / 引号转义）
     * @param workDir   Termux 端工作目录
     * @param timeoutMs 超时上限
     */
    suspend fun execute(
        appContext: Context,
        command: String,
        workDir: String,
        timeoutMs: Long,
    ): Outcome {
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<RawResult>()
        pending[requestId] = deferred

        // 包装命令以便超时后能精确杀掉这次执行的进程组
        val pidFile = "$PID_DIR/pid_$requestId"
        val wrapped = wrapWithPidTracking(command, pidFile)

        try {
            sendIntent(appContext, wrapped, workDir, requestId, withCallback = true)
        } catch (e: Exception) {
            pending.remove(requestId)
            Log.e(TAG, "下发 Termux 命令失败", e)
            return Outcome(
                stdout = "",
                stderr = "",
                exitCode = -1,
                errmsg = "启动 Termux 服务失败: ${e.message}",
            )
        }

        return try {
            val raw = withTimeout(timeoutMs) { deferred.await() }
            Outcome(
                stdout = raw.stdout,
                stderr = raw.stderr,
                exitCode = raw.exitCode,
                errmsg = raw.errmsg,
            )
        } catch (_: TimeoutCancellationException) {
            pending.remove(requestId)
            Log.w(TAG, "Termux 执行超时: ${timeoutMs}ms, requestId=$requestId")
            // 兜底：fire-and-forget 杀掉 Termux 端残留进程，避免资源泄漏
            runCatching { sendKillRequest(appContext, pidFile) }
                .onFailure { Log.w(TAG, "下发 kill 命令失败（忽略）: ${it.message}") }
            Outcome(
                stdout = "",
                stderr = "",
                exitCode = -1,
                timedOut = true,
                errmsg = "执行超时（${timeoutMs}ms）",
            )
        }
    }

    /**
     * 把用户命令外包一层 PID 追踪：
     *
     *   mkdir -p PID_DIR
     *   echo $$ > pid_file
     *   { 用户命令; }; rc=$?
     *   rm -f pid_file
     *   exit $rc
     *
     * 注意分组用 `{ ...; }` 而非子 shell `( ... )`，这样 $$ 仍是当前 bash 的 PID，
     * 杀这个 PID 即可终止整次执行。
     */
    private fun wrapWithPidTracking(command: String, pidFile: String): String {
        // 简单的单引号 escape：与 TermuxTool.shellEscape 同步
        val escapedPidFile = "'" + pidFile.replace("'", "'\\''") + "'"
        val escapedDir = "'" + PID_DIR.replace("'", "'\\''") + "'"
        return buildString {
            append("mkdir -p ").append(escapedDir).append(" && ")
            append("echo \$\$ > ").append(escapedPidFile).append("; ")
            append("{ ").append(command).append("; }; rc=\$?; ")
            append("rm -f ").append(escapedPidFile).append("; ")
            append("exit \$rc")
        }
    }

    /**
     * 下发一条不期待回调的 kill 命令。
     * SIGTERM 给 1 秒时间善后，再 SIGKILL 兜底；最后清理 pid 文件。
     */
    private fun sendKillRequest(appContext: Context, pidFile: String) {
        val escaped = "'" + pidFile.replace("'", "'\\''") + "'"
        val killCmd = buildString {
            append("if [ -f ").append(escaped).append(" ]; then ")
            append("PID=\$(cat ").append(escaped).append(" 2>/dev/null); ")
            append("[ -n \"\$PID\" ] && kill -TERM \"\$PID\" 2>/dev/null; ")
            append("sleep 1; ")
            append("[ -n \"\$PID\" ] && kill -KILL \"\$PID\" 2>/dev/null; ")
            append("rm -f ").append(escaped).append("; ")
            append("fi")
        }
        sendIntent(appContext, killCmd, TERMUX_HOME, requestId = null, withCallback = false)
    }

    // ========== Intent 构造与下发 ==========

    private fun sendIntent(
        appContext: Context,
        command: String,
        workDir: String,
        requestId: String?,
        withCallback: Boolean,
    ) {
        val pendingIntent = if (withCallback && requestId != null) {
            // PendingIntent 必须 mutable，Termux 才能在回调时往 Bundle 里塞结果
            val callbackIntent = Intent(appContext, TermuxResultReceiver::class.java).apply {
                putExtra(TermuxResultReceiver.EXTRA_REQUEST_ID, requestId)
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            // requestId 的 hashCode 作 PendingIntent 的 requestCode，避免不同请求互相覆盖
            PendingIntent.getBroadcast(
                appContext,
                requestId.hashCode(),
                callbackIntent,
                flags,
            )
        } else null

        val serviceIntent = Intent().apply {
            component = ComponentName(TERMUX_PKG, TERMUX_SERVICE)
            action = "com.termux.RUN_COMMAND"
            putExtra(EXTRA_PATH, TERMUX_BASH)
            putExtra(EXTRA_ARGUMENTS, arrayOf("-c", command))
            putExtra(EXTRA_WORKDIR, workDir.ifBlank { TERMUX_HOME })
            putExtra(EXTRA_BACKGROUND, true)
            if (pendingIntent != null) {
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
            }
        }
        // Termux RunCommandService 在 Android 8+ 自身会立即 startForeground，
        // 我们用前台启动以兼容更严格的设备策略。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.startForegroundService(serviceIntent)
        } else {
            appContext.startService(serviceIntent)
        }
        Log.d(TAG, "已下发 Termux 命令, requestId=${requestId ?: "<fire-forget>"}, cmdLen=${command.length}")
    }

    // ========== 安装 / 权限检查 ==========

    fun isTermuxInstalled(appContext: Context): Boolean = try {
        appContext.packageManager.getPackageInfo(TERMUX_PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    fun hasRunCommandPermission(appContext: Context): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            "com.termux.permission.RUN_COMMAND"
        ) == PackageManager.PERMISSION_GRANTED

    // ========== 缓存查询/更新（供调用方决定是否重传） ==========

    /** 若内容未变化返回 true（无需重传） */
    fun isScriptUpToDate(termuxPath: String, contentBytes: ByteArray): Boolean {
        val hash = sha256(contentBytes)
        return scriptHashCache[termuxPath] == hash
    }

    fun markScriptSynced(termuxPath: String, contentBytes: ByteArray) {
        scriptHashCache[termuxPath] = sha256(contentBytes)
    }

    fun isEnvUpToDate(content: String): Boolean = envHashCache.get() == sha256(content.toByteArray())

    fun markEnvSynced(content: String) {
        envHashCache.set(sha256(content.toByteArray()))
    }

    /** 单元测试或环境重置时使用 */
    fun clearCaches() {
        scriptHashCache.clear()
        envHashCache.set(null)
    }

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
