package com.example.chat.infra.cli.termux

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Termux 端 sshd 生命周期管理。
 *
 * 背景:脚本执行默认走 SSH 后端([SshTermuxBackend]),但 Termux 的 sshd 不会自启,
 * 用户每次关掉 Termux 之后 sshd 进程就没了,下次再用就会 Connection refused。
 * 本类负责在两个时机拉起 sshd:
 *  1. App 启动期(由 [TermuxInitializer] 调用,best effort)
 *  2. SSH 连接失败时(由 [SshTermuxBackend] 调用,带重试)
 *
 * 失败容错:任何 sshd 启动失败都不抛异常,只 log warn + 返回 false。
 * 上层据此决定是否降级到 RUN_COMMAND 后端。
 *
 * ## 优化
 *  - Opt 1:`isSshdInstalled()` 用 `which sshd` 探测 + 内存缓存,避免每次发无效命令
 *  - Opt 2:启动时用 `-E` 把 sshd stderr 写日志文件,方便排查
 *  - Opt 3:[SshFailureStats] 四类失败计数,给后续 UI 引导留口子
 */
@Singleton
class SshdManager @Inject constructor(
    private val config: AgentConfigLoader,
    private val prefs: PreferencesStorage,
) {

    companion object {
        private const val TAG = "SshdManager"
        /** pgrep 命令超时,1s 足够 */
        private const val PROBE_TIMEOUT_MS = 1_000L
        /** sshd 启动后等待时间,给它机会 bind 端口 */
        private const val START_WAIT_MS = 1_500L
        /** sshd 启动命令超时,过长会让用户等 */
        private const val START_TIMEOUT_MS = 3_000L
        /** sshd 日志路径(Opt 2):sshd 启动失败时这里能看到原因 */
        private const val SSHD_LOG = "~/.chatapp_sshd.log"
        /** SharedPreferences key(只持久化两个关键计数) */
        private const val PREFS_NAME = "sshd_stats"
        private const val KEY_NOT_INSTALLED = "stats_not_installed"
        private const val KEY_START_FAIL = "stats_start_fail"
    }

    // ── Opt 1: sshd 安装状态缓存 ──
    // null = 未探测, true = 已装, false = 未装
    // 安装状态在整个进程生命周期内不变,内存缓存即可
    private val sshdInstalled = AtomicReference<Boolean?>(null)

    // ── Opt 3: 失败埋点(只 notInstalled + startFail 持久化) ──
    private val statsNotInstalled = AtomicLong(loadPersistedCount(KEY_NOT_INSTALLED))
    private val statsNotRunning = AtomicLong(0)         // 内存,每次启动 App 都重置即可
    private val statsAuthFailed = AtomicLong(0)         // 同上
    private val statsOther = AtomicLong(0)              // 同上
    private val statsStartOk = AtomicLong(0)
    private val statsStartFail = AtomicLong(loadPersistedCount(KEY_START_FAIL))

    // 最近一次失败的明细（内存，仅当前进程有效；重置统计时清空）
    private val lastFailureReason = AtomicReference<FailureReason?>(null)
    private val lastFailureDetail = AtomicReference<String?>(null)
    private val lastFailureAt = AtomicLong(0L)

    private fun loadPersistedCount(key: String): Long = try {
        prefs.sharedPreferences(PREFS_NAME).getLong(key, 0L)
    } catch (e: Exception) {
        Log.w(TAG, "loadPersistedCount($key) 失败: ${e.message}")
        0L
    }

    private fun persistCount(key: String, value: Long) {
        try {
            prefs.sharedPreferences(PREFS_NAME).edit().putLong(key, value).apply()
        } catch (e: Exception) {
            Log.w(TAG, "persistCount($key=$value) 失败: ${e.message}")
        }
    }

    /**
     * 最佳努力:确保 sshd 在跑。已跑则直接 true,没跑就尝试启动。
     *
     * @return true 表示 sshd 在跑(本来就跑 / 启动成功),false 表示启动失败
     */
    suspend fun ensureSshdRunning(appContext: Context): Boolean = withContext(Dispatchers.IO) {
        if (!TermuxExecutor.isTermuxInstalled(appContext)) {
            Log.d(TAG, "Termux 未安装,跳过 sshd 自启")
            return@withContext false
        }

        // 先确保 Termux 进程本身已就绪;若 Termux 刚被清理/杀掉,发命令只会超时。
        if (TermuxExecutor.ensureReady(appContext) != TermuxExecutor.ReadyState.READY) {
            Log.w(TAG, "Termux 未就绪,无法启动 sshd")
            recordFailure(FailureReason.OTHER)
            return@withContext false
        }

        // Opt 1:先 short-circuit 未装场景
        if (!isSshdInstalled(appContext)) {
            Log.w(TAG, "sshd 未安装,请提示用户在 Termux 执行: pkg install openssh")
            recordFailure(FailureReason.NOT_INSTALLED)
            return@withContext false
        }
        // 1) 探测:已经在跑就省事
        if (isSshdRunning(appContext)) {
            Log.d(TAG, "sshd 已在运行")
            return@withContext true
        }
        // 2) 尝试启动
        Log.i(TAG, "sshd 未运行,尝试启动")
        recordFailure(FailureReason.NOT_RUNNING)
        val started = tryStartSshd(appContext)
        recordStartResult(started)
        started
    }

    /**
     * 仅探测:不尝试启动,只检查当前是否在跑。
     */
    suspend fun isSshdRunning(appContext: Context): Boolean = withContext(Dispatchers.IO) {
        if (!TermuxExecutor.isTermuxInstalled(appContext)) return@withContext false
        if (TermuxExecutor.ensureReady(appContext) != TermuxExecutor.ReadyState.READY) {
            Log.d(TAG, "isSshdRunning: Termux 未就绪,直接返回 false")
            return@withContext false
        }
        // pgrep -x:精确匹配进程名,排除 grep 自身
        val outcome = TermuxExecutor.execute(
            appContext = appContext,
            command = "pgrep -x sshd >/dev/null 2>&1 && echo OK || echo NO",
            workDir = TermuxConstants.TERMUX_HOME,
            timeoutMs = PROBE_TIMEOUT_MS,
        )
        val running = outcome.stdout.contains("OK") &&
            outcome.exitCode == 0 &&
            !outcome.timedOut
        Log.d(TAG, "sshd 探测: running=$running (stdout=${outcome.stdout.take(50)} exit=${outcome.exitCode})")
        running
    }

    /**
     * Opt 1:探测 sshd 是否已安装(`which sshd`)。
     * 内存缓存,整个进程生命周期内不再重复探测。
     */
    suspend fun isSshdInstalled(appContext: Context): Boolean = withContext(Dispatchers.IO) {
        sshdInstalled.get()?.let { return@withContext it }
        if (!TermuxExecutor.isTermuxInstalled(appContext)) {
            sshdInstalled.set(false)
            return@withContext false
        }
        if (TermuxExecutor.ensureReady(appContext) != TermuxExecutor.ReadyState.READY) {
            Log.d(TAG, "isSshdInstalled: Termux 未就绪,直接返回 false")
            sshdInstalled.set(false)
            return@withContext false
        }
        // which 找不到时 exit=1 + stdout 空,加上 notFound 兜底
        val outcome = TermuxExecutor.execute(
            appContext = appContext,
            command = "command -v sshd >/dev/null 2>&1 && echo INSTALLED || echo MISSING",
            workDir = TermuxConstants.TERMUX_HOME,
            timeoutMs = PROBE_TIMEOUT_MS,
        )
        val installed = outcome.stdout.contains("INSTALLED") &&
            outcome.exitCode == 0 &&
            !outcome.timedOut
        sshdInstalled.set(installed)
        Log.d(TAG, "sshd 安装探测: installed=$installed (stdout=${outcome.stdout.take(50)})")
        installed
    }

    /**
     * 尝试启动 sshd,启动后等一会再探测。
     *
     * Opt 2:用 `sshd -E <log>` 把 sshd 的诊断输出写文件,
     * 启动失败时用户能 `cat ~/.chatapp_sshd.log` 看原因
     * (典型:no hostkeys available → 没 ssh-keygen;missing privilege separation → 权限问题)。
     */
    private suspend fun tryStartSshd(appContext: Context): Boolean {
        // 1) 确保 hostkey 存在(sshd 启动硬性条件)
        //    $PREFIX/etc/ssh/ssh_host_*_key 是 Termux openssh 装好后默认就有的
        //    但用户可能误删,这里做一次"缺则生成"的兜底
        val hostKeyCmd = """
            for t in rsa ecdsa ed25519; do
                f="${'$'}PREFIX/etc/ssh/ssh_host_${'$'}{t}_key"
                [ ! -f "${'$'}f" ] && ssh-keygen -q -N "" -t "${'$'}t" -f "${'$'}f" >/dev/null 2>&1
            done
            true
        """.trimIndent()
        TermuxExecutor.execute(
            appContext = appContext,
            command = hostKeyCmd,
            workDir = TermuxConstants.TERMUX_HOME,
            timeoutMs = START_TIMEOUT_MS,
        )

        // 2) 启动 sshd,带日志
        //    - -E:显式指定 log file(不靠 syslog,Termux 没 syslogd)
        //    - nohup:不被 SIGHUP 杀
        //    - & disown:脱离父 shell job 表
        //    - 启动可能立刻失败(没装 / 无 hostkey),所以启动后必须再探测
        val startCmd = "nohup sshd -E $SSHD_LOG </dev/null >/dev/null 2>&1 & disown; sleep 0.2; echo started"
        val outcome = TermuxExecutor.execute(
            appContext = appContext,
            command = startCmd,
            workDir = TermuxConstants.TERMUX_HOME,
            timeoutMs = START_TIMEOUT_MS,
        )
        Log.d(TAG, "sshd 启动命令结果: exit=${outcome.exitCode} stdout=${outcome.stdout.take(50)}")
        // 给 sshd 时间 bind 端口
        delay(START_WAIT_MS)
        val running = isSshdRunning(appContext)
        if (running) {
            Log.i(TAG, "sshd 启动成功")
        } else {
            Log.w(TAG, "sshd 启动后仍未运行,可检查日志: $SSHD_LOG")
        }
        return running
    }

    // ── Opt 3: 失败埋点 ──

    enum class FailureReason { NOT_INSTALLED, NOT_RUNNING, AUTH_FAILED, OTHER }

    /**
     * 记录一次 SSH 失败原因。线程安全。
     * NOT_INSTALLED 和 START_FAIL 立即落盘(给 Settings UI 跨重启显示),
     * 其它只记内存(每次启动重置即可,无需持久化)。
     */
    fun recordFailure(reason: FailureReason) {
        recordFailure(reason, defaultFailureDetail(reason))
    }

    /**
     * 记录一次 SSH 失败原因，并附带详细说明（如异常信息、日志路径等）。
     */
    fun recordFailure(reason: FailureReason, detail: String) {
        when (reason) {
            FailureReason.NOT_INSTALLED -> {
                val v = statsNotInstalled.incrementAndGet()
                persistCount(KEY_NOT_INSTALLED, v)
            }
            FailureReason.NOT_RUNNING -> statsNotRunning.incrementAndGet()
            FailureReason.AUTH_FAILED -> statsAuthFailed.incrementAndGet()
            FailureReason.OTHER -> statsOther.incrementAndGet()
        }
        lastFailureReason.set(reason)
        lastFailureDetail.set(detail)
        lastFailureAt.set(System.currentTimeMillis())
    }

    private fun defaultFailureDetail(reason: FailureReason): String = when (reason) {
        FailureReason.NOT_INSTALLED -> "sshd 未安装，请在 Termux 执行：pkg install openssh && sshd"
        FailureReason.NOT_RUNNING -> "sshd 进程未运行，已尝试自动启动"
        FailureReason.AUTH_FAILED -> "SSH 认证失败，请检查密钥或 Termux 端 ~/.ssh/authorized_keys"
        FailureReason.OTHER -> "Termux 未就绪或 SSH 探测异常"
    }

    /**
     * 自启结果的埋点(由 [ensureSshdRunning] 内部调用)。
     * startFail 落盘,startOk 不落(OK 计数只反映当前 session)。
     */
    internal fun recordStartResult(ok: Boolean) {
        if (ok) {
            statsStartOk.incrementAndGet()
        } else {
            val v = statsStartFail.incrementAndGet()
            persistCount(KEY_START_FAIL, v)
        }
    }

    /**
     * 获取当前失败统计(快照)。供 Settings UI 引导判断用。
     */
    fun getStats(): SshFailureStats = SshFailureStats(
        notInstalled = statsNotInstalled.get(),
        notRunning = statsNotRunning.get(),
        authFailed = statsAuthFailed.get(),
        other = statsOther.get(),
        startOk = statsStartOk.get(),
        startFail = statsStartFail.get(),
        lastFailureReason = lastFailureReason.get(),
        lastFailureDetail = lastFailureDetail.get(),
        lastFailureAt = lastFailureAt.get(),
    )

    /**
     * 清空所有计数(包括持久化的)。
     * 用于 Settings "重置统计"按钮 — 用户装好 sshd 后,清掉旧数据。
     */
    fun resetStats() {
        statsNotInstalled.set(0)
        statsNotRunning.set(0)
        statsAuthFailed.set(0)
        statsOther.set(0)
        statsStartOk.set(0)
        statsStartFail.set(0)
        lastFailureReason.set(null)
        lastFailureDetail.set(null)
        lastFailureAt.set(0L)
        persistCount(KEY_NOT_INSTALLED, 0L)
        persistCount(KEY_START_FAIL, 0L)
        Log.i(TAG, "SshFailureStats 已重置")
    }

    data class SshFailureStats(
        val notInstalled: Long,
        val notRunning: Long,
        val authFailed: Long,
        val other: Long,
        val startOk: Long,
        val startFail: Long,
        val lastFailureReason: FailureReason?,
        val lastFailureDetail: String?,
        val lastFailureAt: Long,
    ) {
        /**
         * 是否值得给用户一次性引导:
         *  - sshd 多次未装(说明用户根本没装)
         *  - 自启多次失败(说明环境有更深的问题)
         */
        fun shouldShowInstallGuide(): Boolean = notInstalled >= 1 || startFail >= 3
    }
}
