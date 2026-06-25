package com.example.chat.infra.cli.termux

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException as KtTimeoutException

/**
 * Termux 命令执行后端 — SSH 通道。
 *
 * 架构:
 *   Android 端                Termux 端 (sshd)
 *      │                           │
 *      ├─ ssh connect ────────────► [sshd:8022]
 *      ├─ ssh session.exec(cmd) ──► [bash worker]
 *      ├─ read stdout/stderr ◄─────┤
 *      └─ get exitStatus ◄─────────┤
 *
 * SSHD 支持 true concurrency:每个 Session.exec() 在 termux 端独立 fork 一个 bash
 * 子进程,因此 N 个并发 execute() 即 N 个并发 SSH session,N 个独立 worker。
 *
 * 连接管理:
 *   - 延迟连接:首次 execute() 时建立 TCP + SSH session
 *   - 复用:一台设备只维持一个 SSHClient,每次 execute() 开一个 Session
 *   - 自动重连:IO 异常或连接断开后下次 execute() 自动重新握手
 *   - 线程安全:所有 SSH 操作在 IO dispatcher 上;AtomicReference 保护 client 字段
 *
 * 前提:用户需在 Termux 端执行:
 *   pkg install openssh
 *   sshd  # 或设置 termux-boot 自启
 *
 * 开关:termux.ssh.enabled=true 时生效;默认 false 走 RUN_COMMAND。
 */
class SshTermuxBackend(
    private val prefs: PreferencesStorage,
    private val config: AgentConfigLoader,
) : TermuxBackend {

    companion object {
        private const val TAG = "SshTermuxBackend"
        /** sshd 默认端口 */
        private const val DEFAULT_PORT = 8022
        /** 默认 Termux sshd 用户名(root) */
        private const val DEFAULT_USER = "root"
    }

    /** 动态配置:每次 execute 时从 config snapshot 实时读取 */
    private val sshConfig: AgentConfigLoader.TermuxSshConfig
        get() = config.termuxSsh

    /** 单连接(AtomicReference + CAS,在 IO 线程上读写,无线程竞争问题) */
    private val clientRef = AtomicReference<SSHClient?>(null)

    // ─── TermuxBackend ───

    override suspend fun isAvailable(appContext: Context): Boolean =
        withContext(Dispatchers.IO) {
            if (!TermuxExecutor.isTermuxInstalled(appContext)) return@withContext false
            if (!sshConfig.enabled) return@withContext false
            // 如果能连通则 ok
            try {
                val cli = connect(appContext)
                cli.close()
                true
            } catch (e: Exception) {
                Log.w(TAG, "SSH 连通性检查失败: ${e.message}")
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
        val startNs = System.nanoTime()
        try {
            val cli = connect(appContext)
            val fullCommand = wrapCommand(command, workDir, extraEnvVars)
            return@withContext withTimeout(timeoutMs) {
                execSession(cli, fullCommand, timeoutMs)
            }
        } catch (_: KtTimeoutException) {
            Log.w(TAG, "SSH exec 超时: ${timeoutMs}ms, cmd=${command.take(80)}")
            disconnect()
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1, timedOut = true,
                errmsg = "SSH 执行超时(${timeoutMs}ms)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "SSH IO 异常,断开连接: ${e.message}")
            disconnect()
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1,
                errmsg = "SSH 连接断开: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "SSH exec 错误", e)
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1,
                errmsg = "SSH 错误: ${e.message}")
        }
    }

    override fun disconnect() {
        clientRef.getAndSet(null)?.let { old ->
            try { old.close() } catch (_: Exception) {}
        }
    }

    // ─── 连接 ───

    private fun connect(appContext: Context): SSHClient {
        clientRef.get()?.let { cli ->
            if (cli.isConnected && cli.isAuthenticated) return cli
            // 断开 → 重建
            disconnect()
        }
        val cfg = sshConfig
        val client = SSHClient()
        try {
            // host key verification:首次连接接受任意 key(与本机 127.0.0.1 通信风险低)
            client.addHostKeyVerifier(PromiscuousVerifier())
            client.connect(cfg.host.ifBlank { "127.0.0.1" }, cfg.port.takeIf { it > 0 } ?: DEFAULT_PORT)

            // auth: publickey(优先) 或 password
            val keyFile = resolveKeyFile(appContext, cfg.keyFile)
            if (keyFile.exists()) {
                val kp: KeyProvider = client.loadKeys(keyFile.absolutePath)
                client.authPublickey(cfg.user.ifBlank { DEFAULT_USER }, kp)
            } else {
                // fallback:试 password(默认空 password 在 Termux sshd 常见)
                client.authPassword(cfg.user.ifBlank { DEFAULT_USER }, cfg.password)
            }
            Log.d(TAG, "SSH 已连接 ${cfg.host}:${cfg.port} user=${cfg.user} key=${keyFile.exists()}")
            val old = clientRef.getAndSet(client)
            old?.closeQuietly()
            return client
        } catch (e: Exception) {
            try { client.close() } catch (_: Exception) {}
            throw e
        }
    }

    private fun resolveKeyFile(appContext: Context, path: String): File {
        val p = path.trim().ifBlank { ".ssh/id_ed25519" }
        return if (p.startsWith("/")) File(p) else File(appContext.filesDir, p)
    }

    // ─── Session Exec ───

    /**
     * 在一个 SSH session 上 exec 命令,同步读取 stdout/stderr。
     * 整个操作在 IO 线程上同步执行,返回 Outcome。
     */
    private fun execSession(
        client: SSHClient,
        command: String,
        timeoutMs: Long,
    ): TermuxExecutor.Outcome {
        val session = client.startSession()
        return session.use { sess ->
            val cmd = sess.exec(command)
            // sshj Command I/O 支持 join 等待完成
            cmd.join(timeoutMs, TimeUnit.MILLISECONDS)
            val exitCode = cmd.exitStatus ?: -1
            // sshj 的 Command.get stdout/stderr 是 Stream<Streams>,需转换成 String
            val stdout = cmd.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val stderr = cmd.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            TermuxExecutor.Outcome(
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                timedOut = false,
                errmsg = null,
            )
        }
    }

    // ─── 命令包装 ───

    /**
     * 与 TermuxExecutor 类似:注入 export env vars,切换 workDir,保持兼容性。
     */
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
}
