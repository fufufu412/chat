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
import com.example.chat.infra.cli.termux.TermuxConstants.WARMUP_COMMAND
import com.example.chat.infra.cli.termux.TermuxConstants.WARMUP_MARKER
import com.example.chat.infra.cli.termux.TermuxConstants.WARMUP_TIMEOUT_MS
import com.example.chat.infra.cli.termux.TermuxConstants.PREFS_READY_STATE
import com.example.chat.infra.cli.termux.TermuxConstants.KEY_READY_STATE
import com.example.chat.infra.cli.termux.TermuxConstants.KEY_READY_STATE_AT
import com.example.chat.infra.cli.termux.TermuxConstants.READY_TTL_MS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import androidx.core.content.edit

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

    // Termux 进程就绪状态。UNKNOWN 首次自动探测；READY 命中后短期免探测；
    // COLD 表示探测失败，需要用户手动开一次 Termux。
    private val readyState = AtomicReference(ReadyState.UNKNOWN)

    // 并发探测共享：去锁化版本。第一个 caller 触发探测并把 CompletableDeferred
    // 放在这里；后续 caller 拿同一个 deferred 复用结果。探测完成后清掉。
    // 用 AtomicReference 而不是 Mutex，避免并发 caller 在 3s 探测窗口排队等锁。
    private val readyProbe = AtomicReference<CompletableDeferred<ReadyState>?>(null)

    // 本进程生命周期内是否已完成过至少一次真实探测。
    // 用于避免无条件信任持久化 READY：Termux 被杀后持久化状态可能仍是 READY，
    // 必须真实跑一次 WARMUP_COMMAND 才能确认。
    private val hasDoneRealProbeThisProcess = AtomicBoolean(false)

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

    // ========== 就绪检查（修复 Termux 未启动时死等） ==========

    enum class ReadyState { UNKNOWN, READY, COLD }

    /**
     * 探测 Termux 进程是否就绪。流程：
     *
     * 1. 内存已 READY 且本进程已完成至少一次真实探测 → 直接返回
     * 2. 读 SharedPreferences 的持久化状态作为提示，不再无条件信任
     * 3. 已经有 caller 在探测 → await 同一个 CompletableDeferred
     * 4. 自己抢到探测权 → 跑 doProbe，把结果广播给所有等待者
     *
     * 关键点：探测全程不持锁。并发 caller 共享一次探测，避免"3 条命令各等 3s"
     * 的尾延迟。Termux 被杀后，持久化 READY 不会误导调用方。
     */
    suspend fun ensureReady(appContext: Context): ReadyState {
        // 1) 内存快路径：只有本进程已完成至少一次真实探测才信任。
        //    若 Termux 在 App 运行期间被杀，下次调用会落入真实探测或 COLD 恢复路径。
        if (readyState.get() == ReadyState.READY && hasDoneRealProbeThisProcess.get()) {
            return ReadyState.READY
        }

        // 2) 持久化状态只作为提示，不再无条件信任。
        //    - READY：可能是 Termux 被杀前的 stale 状态，当作 UNKNOWN 强制重探测。
        //    - COLD：给用户一次重试机会（可能用户已手动打开 Termux）。
        val persisted = loadPersistedReadyState(appContext)
        if (persisted == ReadyState.COLD) {
            // 持久化的 COLD 仍要重试一次（可能在拉 Termux UI 后切回来了）。
            // 但并发 caller 不要重复跑探测，落入"共享 deferred"路径。
        }

        // 3) 已有 caller 探测中
        val inFlight = readyProbe.get()
        if (inFlight != null) return inFlight.await()

        // 4) 抢探测权
        val newDeferred = CompletableDeferred<ReadyState>()
        if (!readyProbe.compareAndSet(null, newDeferred)) {
            return readyProbe.get()!!.await()
        }

        return try {
            val result = doProbe(appContext)
            if (result == ReadyState.READY) {
                hasDoneRealProbeThisProcess.set(true)
            }
            newDeferred.complete(result)
            result
        } catch (e: Exception) {
            newDeferred.complete(ReadyState.COLD)
            ReadyState.COLD
        } finally {
            readyProbe.set(null)
        }
    }

    /**
     * 实际探测：发 WARMUP_COMMAND，3s 短超时。把 READY/COLD 状态都持久化。
     * 安装/权限缺失时直接置 COLD，不浪费一次探测。
     */
    private suspend fun doProbe(appContext: Context): ReadyState {
        if (!isTermuxInstalled(appContext) || !hasRunCommandPermission(appContext)) {
            readyState.set(ReadyState.COLD)
            persistReadyState(appContext, ReadyState.COLD)
            return ReadyState.COLD
        }
        Log.d(TAG, "Termux 未标记为就绪，发起预热探测")
        val outcome = try {
            execute(appContext, WARMUP_COMMAND, TERMUX_HOME, WARMUP_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "预热探测异常: ${e.message}")
            null
        }
        val ready = outcome != null &&
            !outcome.timedOut &&
            outcome.exitCode == 0 &&
            outcome.stdout.contains(WARMUP_MARKER)
        val state = if (ready) ReadyState.READY else ReadyState.COLD
        readyState.set(state)
        persistReadyState(appContext, state)
        Log.d(TAG, "Termux 预热结果: $ready (timedOut=${outcome?.timedOut}, exit=${outcome?.exitCode})")
        return state
    }

    private fun loadPersistedReadyState(appContext: Context): ReadyState {
        val prefs = try {
            appContext.getSharedPreferences(PREFS_READY_STATE, Context.MODE_PRIVATE)
        } catch (e: Exception) {
            return ReadyState.UNKNOWN
        }
        val saved = prefs.getString(KEY_READY_STATE, null) ?: return ReadyState.UNKNOWN
        val savedAt = prefs.getLong(KEY_READY_STATE_AT, 0L)
        val state = runCatching { ReadyState.valueOf(saved) }.getOrNull() ?: return ReadyState.UNKNOWN
        // 超出 TTL 一律当作 UNKNOWN，强制重探测。Termux 进程可能被系统杀掉，
        // 不能无限信任过期的 READY 标记。
        return if (System.currentTimeMillis() - savedAt > READY_TTL_MS) {
            ReadyState.UNKNOWN
        } else {
            state
        }
    }

    private fun persistReadyState(appContext: Context, state: ReadyState) {
        try {
            appContext.getSharedPreferences(PREFS_READY_STATE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_READY_STATE, state.name)
                .putLong(KEY_READY_STATE_AT, System.currentTimeMillis())
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "持久化 ReadyState 失败（忽略）: ${e.message}")
        }
    }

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
            resetReadyState(appContext)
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
            resetReadyState(appContext)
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
    /**
     * 阶段 2.1 S0-1 修复：用 trap 模式替代 `{ ...; }` 嵌入
     *
     * 旧模式（line 297-303 之前）：
     *   mkdir -p PID_DIR && echo $$ > pid; { 用户命令; }; rc=$?; rm -f pid; exit $rc
     *
     * 风险：用户命令含未 escape 的 `'` 或 `;` 可逃逸出 `{...}` 块，污染后续命令
     * （虽然已经过 shellEscape，但分层防御不足）
     *
     * 新模式（trap-based）：
     *   mkdir -p PID_DIR && trap 'rm -f pid' EXIT && echo $$ > pid && 用户命令; exit
     *
     * 改进：
     * - 用户命令独立在前，不再嵌入 `{}` 块
     * - trap EXIT 在子 shell 退出时（无论正常或异常）清理 pid 文件
     * - 不再把用户命令与 PID 追踪逻辑穿插
     */
    private fun wrapWithPidTracking(command: String, pidFile: String): String {
        val escapedPidFile = "'" + pidFile.replace("'", "'\\''") + "'"
        val escapedDir = "'" + PID_DIR.replace("'", "'\\''") + "'"
        return buildString {
            append("mkdir -p ").append(escapedDir)
            append(" && trap 'rm -f ").append(escapedPidFile).append("' EXIT")
            append(" && echo \$\$ > ").append(escapedPidFile)
            append(" && ").append(command)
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
        appContext.startForegroundService(serviceIntent)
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

    /**
     * 给调用方在 ensureReady=COLD 时展示的明确错误。
     * 避免用户看到"超时 3000ms"这种含糊不清的提示。
     */
    fun buildTermuxNotReadyMessage(): String = buildString {
        appendLine("错误: Termux 进程未就绪")
        appendLine()
        appendLine("可能原因：")
        appendLine("1. Termux 从未在本机启动过")
        appendLine("2. Termux 首次初始化（bootstrap）未完成")
        appendLine("3. RunCommandService 被电池优化杀掉")
        appendLine()
        appendLine("修复步骤：")
        appendLine("1. 手动打开 Termux 一次，等 \"$ \" 提示符出现")
        appendLine("2. 回到本应用重试")
    }

    /**
     * 单元测试/手动调试使用：把就绪状态重置为 UNKNOWN 强制重探测。
     * 同时清掉 SharedPreferences 里的持久化状态，避免 stale READY 干扰。
     */
    fun resetReadyState(appContext: Context? = null) {
        readyState.set(ReadyState.UNKNOWN)
        readyProbe.set(null)
        hasDoneRealProbeThisProcess.set(false)
        if (appContext != null) {
            try {
                appContext.getSharedPreferences(PREFS_READY_STATE, Context.MODE_PRIVATE)
                    .edit {
                        remove(KEY_READY_STATE)
                            .remove(KEY_READY_STATE_AT)
                    }
            } catch (e: Exception) {
                Log.w(TAG, "清 ReadyState 持久化失败（忽略）: ${e.message}")
            }
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
