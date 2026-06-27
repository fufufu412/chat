package com.example.chat.infra.cli.termux

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.io.IOException
import java.security.Security
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException as KtTimeoutException

/**
 * Termux 命令执行后端 — SSH 通道（并发安全版）。
 *
 * 设计要点：
 * - 连接管理（connect / disconnect / stale 检查）受 [connMutex] 保护，消除竞态
 * - 命令执行允许并行：同一 SSHClient 上可同时开多个 Session（SSH channel multiplexing）
 * - 异常恢复只标记 stale，不误杀共享连接；下次 [ensureConnected] 时才重连
 * - [isAvailable] 独立探测，不污染共享连接
 *
 * 日志关键词:统一前缀 `[ssh]`，方便 logcat 过滤:
 *   adb logcat -s SshTermuxBackend:D | grep '\[ssh\]'
 */
class SshTermuxBackend(
    private val prefs: PreferencesStorage,
    private val config: AgentConfigLoader,
    private val sshdManager: SshdManager,
) : TermuxBackend {

    companion object {
        private const val TAG = "SshTermuxBackend"
        private const val DEFAULT_PORT = 8022
        private const val DEFAULT_USER = "root"
        /** stale 阈值范围(秒),clamp 防止用户填离谱值 */
        private const val STALE_SECONDS_MIN = 60
        private const val STALE_SECONDS_MAX = 3600

        /**
         * 读取 prefs 算出的 stale 阈值(毫秒)。
         * 每次 [ensureConnected] 时实时读取,改了 Settings 不用重启就生效。
         */
        private fun staleThresholdMs(prefs: PreferencesStorage): Long {
            val seconds = prefs.termuxSshStaleSeconds
                .coerceIn(STALE_SECONDS_MIN, STALE_SECONDS_MAX)
            return seconds.toLong() * 1000L
        }
    }

    private val sshConfig: AgentConfigLoader.TermuxSshConfig
        get() = config.termuxSsh

    // ── 连接状态 ──

    /** 共享 SSH 连接。null 表示未建连或已断开 */
    private val clientRef = AtomicReference<SSHClient?>(null)

    /**
     * 最近一次成功执行命令的时间戳。0 表示从没成功过(必须重连)。
     * 仅在 connMutex 内写入，但允许在 connMutex 外读取（stale 快路径）。
     * 外部读取可能读到过时值，但这只是让 stale 检查更保守（更容易重连），
     * 不会导致安全问题 — 保守重连只是多一次 TCP 连接，不会误杀他人。
     */
    private val lastSuccessAtMs = AtomicLong(0)

    /**
     * 连接被标记为 stale（需要重连）。
     * execSession 异常 / 超时时置 true，不调 disconnect()，避免误杀并行协程。
     * [ensureConnected] 在 connMutex 内检查此标记，决定是否重连。
     */
    private val connectionStale = AtomicBoolean(false)

    /**
     * 连接管理 Mutex：保护 connect / disconnect / stale 检查 / 重连。
     *
     * 关键设计：命令执行 **不持此锁**，允许多个协程并行在同一 SSHClient 上
     * 开多个 Session（SSH channel multiplexing）。只有连接管理操作需要串行化。
     */
    private val connMutex = Mutex()

    init {
        // 强制替换 Android 系统内置的旧版 BC provider。
        // Android 自带 BC 版本太旧(无 X25519/Ed25519),Termux sshd 协商时会抛
        // NoSuchAlgorithmException。先移除旧的"BC",再插入新版 1.78+ 同名 provider。
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)  // "BC"
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        Log.d(TAG, "[ssh] BC provider replaced with v1.78+")
    }

    // ─── TermuxBackend ───

    override suspend fun isAvailable(appContext: Context): Boolean =
        withContext(Dispatchers.IO) {
            Log.d(TAG, "[ssh] isAvailable: termuxInstalled=${TermuxExecutor.isTermuxInstalled(appContext)} enabled=${sshConfig.enabled}")
            if (!TermuxExecutor.isTermuxInstalled(appContext)) return@withContext false
            if (!sshConfig.enabled) return@withContext false
            // 独立探测：不走 ensureConnected()，不污染共享 clientRef。
            // isAvailable 是"能不能用"的快路径探测，不应影响正在执行的并行命令。
            try {
                val probe = buildNewClient(appContext)
                probe.close()
                Log.d(TAG, "[ssh] isAvailable: OK")
                true
            } catch (e: Exception) {
                Log.w(TAG, "[ssh] isAvailable: FAIL — ${e.message}")
                false
            }
        }

    override suspend fun execute(
        appContext: Context,
        command: String,
        workDir: String,
        timeoutMs: Long,
        extraEnvVars: Map<String, String>,
    ): TermuxExecutor.Outcome = withContext(Dispatchers.IO) {
        Log.d(TAG, "[ssh] execute START: cmd=${command.take(120)} workDir=$workDir timeout=${timeoutMs}ms")
        try {
            val cli = ensureConnected(appContext)
            val fullCommand = wrapCommand(command, workDir, extraEnvVars)
            Log.d(TAG, "[ssh] execute: connected, exec command len=${fullCommand.length}")
            return@withContext withTimeout(timeoutMs) {
                val outcome = execSession(cli, fullCommand, timeoutMs)
                Log.d(TAG, "[ssh] execute DONE: exit=${outcome.exitCode} stdout=${outcome.stdout.length}B stderr=${outcome.stderr.length}B")
                outcome
            }
        } catch (_: KtTimeoutException) {
            Log.w(TAG, "[ssh] execute TIMEOUT: ${timeoutMs}ms, cmd=${command.take(80)}")
            // 只标记 stale，不 disconnect — 其他并行协程可能还在用这个连接
            markStale()
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1, timedOut = true,
                errmsg = "SSH 执行超时(${timeoutMs}ms)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: SshUnavailableException) {
            // sshd 自启也救不回来,抛给 runOnTermux 触发 RUN_COMMAND 降级
            Log.w(TAG, "[ssh] execute: sshd 不可用,抛给上层降级 — ${e.message}")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "[ssh] execute ERROR: ${e.javaClass.simpleName}: ${e.message}", e)
            // 只标记 stale，不 disconnect — 避免级联故障
            markStale()
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1,
                errmsg = "SSH 错误: ${e.message}")
        }
    }

    /**
     * 标记"SSH 后端不可用,需要降级"。
     * 由 [TermuxTool.runOnTermux] 的 catch 块捕获,降级到 RUN_COMMAND 后端。
     */
    class SshUnavailableException(message: String) : IOException(message)

    /**
     * 标记连接为 stale。下次 [ensureConnected] 时会重连。
     * 线程安全，不持 connMutex — 只是置一个 AtomicBoolean。
     */
    private fun markStale() {
        val wasStale = connectionStale.getAndSet(true)
        if (!wasStale) {
            Log.d(TAG, "[ssh] markStale: 连接标记为 stale，下次 ensureConnected 将重连")
        }
    }

    /**
     * 确保共享连接就绪。受 connMutex 保护，消除并发竞态。无递归。
     *
     * 流程（全在 connMutex 内执行，其他协程等待）：
     * 1. 快路径：现有连接健康 + 非 stale → 直接返回
     * 2. 慢路径 A：连接 stale / 不存在 → 直接建连尝试
     * 3. 慢路径 B：直接建连失败 → 尝试拉起 sshd 再建连一次
     * 4. 慢路径 C：仍失败 → 抛 SshUnavailableException 触发降级
     */
    private suspend fun ensureConnected(appContext: Context): SSHClient =
        connMutex.withLock {
            // ── 快路径：现有连接健康，直接复用 ──
            val existing = clientRef.get()
            if (existing != null && existing.isConnected && existing.isAuthenticated) {
                val isStale = connectionStale.get()
                val threshold = staleThresholdMs(prefs)
                val lastSuccess = lastSuccessAtMs.get()
                val ageMs = if (lastSuccess == 0L) Long.MAX_VALUE
                    else System.currentTimeMillis() - lastSuccess

                if (!isStale && lastSuccess != 0L && ageMs < threshold) {
                    Log.d(TAG, "[ssh] ensureConnected: reuse existing (age=${ageMs}ms < ${threshold}ms, stale=false)")
                    return@withLock existing
                }
                Log.d(TAG, "[ssh] ensureConnected: stale (stale=$isStale, age=${ageMs}ms > ${threshold}ms), reconnect")
            } else if (existing != null) {
                Log.d(TAG, "[ssh] ensureConnected: old client not connected/authenticated, reconnect")
            }

            // ── 慢路径 A：关闭旧连接，直接建连 ──
            closeClientRef()
            connectionStale.set(false)

            val firstAttempt = tryConnect(appContext)
            if (firstAttempt != null) {
                Log.d(TAG, "[ssh] ensureConnected: 直接建连成功")
                return@withLock firstAttempt
            }

            // ── 慢路径 B：直接建连失败，尝试拉起 sshd 后重试 ──
            Log.w(TAG, "[ssh] ensureConnected: 直接建连失败,尝试自启 sshd")
            val started = runCatching { sshdManager.ensureSshdRunning(appContext) }
                .getOrDefault(false)
            if (!started) {
                Log.w(TAG, "[ssh] ensureConnected: sshd 自启失败,抛 SshUnavailableException")
                sshdManager.recordFailure(SshdManager.FailureReason.OTHER, "sshd 自启失败")
                throw SshUnavailableException("sshd 启动失败")
            }

            val secondAttempt = tryConnect(appContext)
            if (secondAttempt != null) {
                Log.d(TAG, "[ssh] ensureConnected: sshd 自启后建连成功")
                return@withLock secondAttempt
            }

            // ── 慢路径 C：sshd 启动后仍连不上 → 降级 ──
            Log.w(TAG, "[ssh] ensureConnected: sshd 已启动但连接仍失败,抛 SshUnavailableException")
            sshdManager.recordFailure(SshdManager.FailureReason.OTHER, "sshd 启动后连接仍失败")
            throw SshUnavailableException("sshd 启动后连接仍失败")
        }

    /**
     * 尝试建连。成功则存入 clientRef 并返回 client；失败返回 null（不抛异常）。
     * 必须在 connMutex 内调用。
     */
    private fun tryConnect(appContext: Context): SSHClient? {
        return try {
            val client = buildNewClient(appContext)
            clientRef.set(client)
            lastSuccessAtMs.set(System.currentTimeMillis())
            client
        } catch (e: Exception) {
            // 区分认证失败：如果第一次尝试就认证失败，没必要再试
            if (e.javaClass.simpleName.contains("UserAuth") ||
                e.javaClass.simpleName.contains("Auth")
            ) {
                Log.w(TAG, "[ssh] tryConnect: 认证失败 — ${e.javaClass.simpleName}: ${e.message}")
                sshdManager.recordFailure(SshdManager.FailureReason.AUTH_FAILED, "SSH 认证失败: ${e.message}")
            } else {
                Log.w(TAG, "[ssh] tryConnect: 建连失败 — ${e.javaClass.simpleName}: ${e.message}")
            }
            null
        }
    }

    override fun disconnect() {
        Log.d(TAG, "[ssh] disconnect")
        // disconnect 是 TermuxBackend 接口定义的非 suspend 函数。
        // connMutex 是 suspend Mutex，无法在非 suspend 上下文调用 withLock。
        // 但 disconnect 只在 App 关闭时调用（非并发场景），直接操作即可。
        // 如果此时有 execute 在跑，它们会在下次 ensureConnected 时发现 stale 并重连。
        connectionStale.set(true)
        closeClientRef()
    }

    // ─── 连接构建 ───

    /**
     * 构建一个新的 SSHClient 并完成 TCP + 认证。
     * 不修改 clientRef，调用方负责把结果存入 clientRef。
     */
    private fun buildNewClient(appContext: Context): SSHClient {
        val cfg = sshConfig
        Log.d(TAG, "[ssh] buildNewClient: host=${cfg.host}:${cfg.port} user=${cfg.user} keyFile=${cfg.keyFile}")

        val client = SSHClient()
        try {
            client.addHostKeyVerifier(PromiscuousVerifier())
            val host = cfg.host.ifBlank { "127.0.0.1" }
            val port = cfg.port.takeIf { it > 0 } ?: DEFAULT_PORT
            Log.d(TAG, "[ssh] buildNewClient: TCP connecting to $host:$port ...")
            client.connect(host, port)
            Log.d(TAG, "[ssh] buildNewClient: TCP OK, authenticating ...")

            val keyFile = resolveKeyFile(appContext, cfg.keyFile)
            Log.d(TAG, "[ssh] buildNewClient: keyFile=${keyFile.absolutePath} exists=${keyFile.exists()} size=${if (keyFile.exists()) keyFile.length() else 0}")
            if (keyFile.exists()) {
                val raw = keyFile.readText()
                val cleaned = cleanSshKey(raw)
                if (cleaned != raw) {
                    keyFile.writeText(cleaned)
                    Log.d(TAG, "[ssh] keyFile cleaned (${raw.length}→${cleaned.length}B)")
                }
                val kp: KeyProvider = client.loadKeys(keyFile.absolutePath)
                client.authPublickey(cfg.user.ifBlank { DEFAULT_USER }, kp)
                Log.d(TAG, "[ssh] buildNewClient: auth publickey OK")
            } else {
                Log.d(TAG, "[ssh] buildNewClient: no key, trying password auth user=${cfg.user}")
                client.authPassword(cfg.user.ifBlank { DEFAULT_USER }, cfg.password)
                Log.d(TAG, "[ssh] buildNewClient: auth password OK")
            }
            Log.d(TAG, "[ssh] buildNewClient: DONE host=$host:$port")
            return client
        } catch (e: Exception) {
            Log.e(TAG, "[ssh] buildNewClient FAIL: ${e.javaClass.simpleName}: ${e.message}", e)
            try { client.close() } catch (_: Exception) {}
            throw e
        }
    }

    private fun resolveKeyFile(appContext: Context, path: String): File {
        val p = path.trim().ifBlank { ".ssh/id_ed25519" }
        val resolved = if (p.startsWith("/")) File(p) else File(appContext.filesDir, p)
        Log.d(TAG, "[ssh] resolveKeyFile: path=$p → ${resolved.absolutePath}")
        return resolved
    }

    /**
     * 安全关闭 clientRef 里的 SSHClient 并置 null。
     * 必须在 connMutex 内调用，或在不影响并行协程的上下文中调用（如 disconnect()）。
     */
    private fun closeClientRef() {
        clientRef.getAndSet(null)?.let { old ->
            try { old.close() } catch (_: Exception) {}
        }
    }

    // ─── Session Exec ───

    /**
     * 在共享 SSHClient 上开一个新 Session 执行命令。
     *
     * 并发安全：多个协程可同时调此方法，各自开独立 Session（SSH channel multiplexing）。
     * Session 互不干扰 — 一个 Session 异常不会影响其他 Session，也不会断开底层连接。
     */
    private fun execSession(
        client: SSHClient,
        command: String,
        timeoutMs: Long,
    ): TermuxExecutor.Outcome {
        Log.d(TAG, "[ssh] execSession START: cmd=${command.take(200)} timeout=${timeoutMs}ms")
        return try {
            val session = client.startSession()
            session.use { sess ->
                val cmd = sess.exec(command)
                Log.d(TAG, "[ssh] execSession: waiting join(${timeoutMs}ms) ...")
                cmd.join(timeoutMs, TimeUnit.MILLISECONDS)
                val exitCode = cmd.exitStatus ?: -1
                Log.d(TAG, "[ssh] execSession: join done exit=$exitCode")
                val stdout = cmd.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val stderr = cmd.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                Log.d(TAG, "[ssh] execSession DONE: stdout=${stdout.length}B stderr=${stderr.length}B exit=$exitCode")
                // 成功执行命令 → 连接确认为健康，更新时间戳
                lastSuccessAtMs.set(System.currentTimeMillis())
                TermuxExecutor.Outcome(
                    stdout = stdout,
                    stderr = stderr,
                    exitCode = exitCode,
                    timedOut = false,
                    errmsg = null,
                )
            }
        } catch (e: Exception) {
            // 执行失败（IOException / sshj 异常）→ 只标记 stale，不 disconnect
            // 下次 ensureConnected() 在 connMutex 内检查 stale 标记并重连
            // 当前不关闭连接，避免级联故障杀掉并行协程的 Session
            Log.w(TAG, "[ssh] execSession 异常,标记连接为 stale: ${e.javaClass.simpleName}: ${e.message}")
            markStale()
            throw e
        }
    }

    // ─── 命令包装 ───

    private fun wrapCommand(
        command: String,
        workDir: String,
        extraEnvVars: Map<String, String>,
    ): String = buildString {
        if (extraEnvVars.isNotEmpty()) {
            extraEnvVars.entries.joinTo(this, separator = "; ", postfix = "; ") { (k, v) ->
                "export ${k}='${v.replace("'", "'\\''")}'"
            }
        }
        if (workDir.isNotBlank() && workDir != ".") {
            append("cd '${workDir.replace("'", "'\\''")}' && ")
        }
        append(command)
    }

    private fun SSHClient.closeQuietly() {
        try { close() } catch (_: Exception) {}
    }

    /**
     * 清洗 SSH 私钥文本:保留 header/footer,body 部分只保留合法 base64 字符。
     * 修复 Android EditText 粘贴时引入的空格/软换行/不可见字符导致的 sshj 解码失败。
     */
    private fun cleanSshKey(raw: String): String {
        val lines = raw.replace("\r\n", "\n").replace("\r", "\n").lines()
        val headerIdx = lines.indexOfFirst { it.trimStart().startsWith("-----BEGIN ") }
        val footerIdx = lines.indexOfFirst { it.trimStart().startsWith("-----END ") }
        if (headerIdx < 0 || footerIdx < 0 || footerIdx <= headerIdx) {
            Log.w(TAG, "[ssh] cleanSshKey: invalid key format, returning raw")
            return raw
        }
        val header = lines[headerIdx].trim()
        val footer = lines[footerIdx].trim()
        // body:header 和 footer 之间的所有行,只取 [A-Za-z0-9+/=]
        val base64Chars = lines.subList(headerIdx + 1, footerIdx)
            .joinToString("") { it.filter { c -> c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '=' } }
        // 每 70 字符折行(标准 PEM 格式)
        val wrappedBody = base64Chars.chunked(70).joinToString("\n")
        return "$header\n$wrappedBody\n$footer\n"
    }
}
