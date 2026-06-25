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
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.io.IOException
import java.security.Security
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException as KtTimeoutException

/**
 * Termux 命令执行后端 — SSH 通道。
 *
 * 日志关键词:统一前缀 `[ssh]`，方便 logcat 过滤:
 *   adb logcat -s SshTermuxBackend:D | grep '\[ssh\]'
 */
class SshTermuxBackend(
    private val prefs: PreferencesStorage,
    private val config: AgentConfigLoader,
) : TermuxBackend {

    companion object {
        private const val TAG = "SshTermuxBackend"
        private const val DEFAULT_PORT = 8022
        private const val DEFAULT_USER = "root"
    }

    private val sshConfig: AgentConfigLoader.TermuxSshConfig
        get() = config.termuxSsh

    private val clientRef = AtomicReference<SSHClient?>(null)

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
            try {
                val cli = connect(appContext)
                cli.close()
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
            val cli = connect(appContext)
            val fullCommand = wrapCommand(command, workDir, extraEnvVars)
            Log.d(TAG, "[ssh] execute: connected, exec command len=${fullCommand.length}")
            return@withContext withTimeout(timeoutMs) {
                val outcome = execSession(cli, fullCommand, timeoutMs)
                Log.d(TAG, "[ssh] execute DONE: exit=${outcome.exitCode} stdout=${outcome.stdout.length}B stderr=${outcome.stderr.length}B")
                outcome
            }
        } catch (_: KtTimeoutException) {
            Log.w(TAG, "[ssh] execute TIMEOUT: ${timeoutMs}ms, cmd=${command.take(80)}")
            disconnect()
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1, timedOut = true,
                errmsg = "SSH 执行超时(${timeoutMs}ms)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "[ssh] execute IO_ERROR: ${e.message}", e)
            disconnect()
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1,
                errmsg = "SSH 连接断开: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "[ssh] execute ERROR: ${e.javaClass.simpleName}: ${e.message}", e)
            TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = -1,
                errmsg = "SSH 错误: ${e.message}")
        }
    }

    override fun disconnect() {
        Log.d(TAG, "[ssh] disconnect")
        clientRef.getAndSet(null)?.let { old ->
            try { old.close() } catch (_: Exception) {}
        }
    }

    // ─── 连接 ───

    private fun connect(appContext: Context): SSHClient {
        clientRef.get()?.let { cli ->
            if (cli.isConnected && cli.isAuthenticated) {
                Log.d(TAG, "[ssh] connect: reuse existing")
                return cli
            }
            Log.d(TAG, "[ssh] connect: stale (connected=${cli.isConnected} auth=${cli.isAuthenticated}), reconnect")
            disconnect()
        }
        val cfg = sshConfig
        Log.d(TAG, "[ssh] connect: host=${cfg.host}:${cfg.port} user=${cfg.user} keyFile=${cfg.keyFile}")

        val client = SSHClient()
        try {
            client.addHostKeyVerifier(PromiscuousVerifier())
            val host = cfg.host.ifBlank { "127.0.0.1" }
            val port = cfg.port.takeIf { it > 0 } ?: DEFAULT_PORT
            Log.d(TAG, "[ssh] connect: TCP connecting to $host:$port ...")
            client.connect(host, port)
            Log.d(TAG, "[ssh] connect: TCP OK, authenticating ...")

            val keyFile = resolveKeyFile(appContext, cfg.keyFile)
            Log.d(TAG, "[ssh] connect: keyFile=${keyFile.absolutePath} exists=${keyFile.exists()} size=${if (keyFile.exists()) keyFile.length() else 0}")
            if (keyFile.exists()) {
                // 规范化密钥(去掉行尾空白等,修复 sshj 解码 "Illegal base64 character 20" 错误)
                val raw = keyFile.readText()
                val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
                    .lineSequence().joinToString("\n") { it.trimEnd() }.trimEnd().plus("\n")
                if (normalized != raw) {
                    keyFile.writeText(normalized)
                    Log.d(TAG, "[ssh] keyFile normalized (${raw.length}→${normalized.length}B)")
                }
                val kp: KeyProvider = client.loadKeys(keyFile.absolutePath)
                client.authPublickey(cfg.user.ifBlank { DEFAULT_USER }, kp)
                Log.d(TAG, "[ssh] connect: auth publickey OK")
            } else {
                Log.d(TAG, "[ssh] connect: no key, trying password auth user=${cfg.user}")
                client.authPassword(cfg.user.ifBlank { DEFAULT_USER }, cfg.password)
                Log.d(TAG, "[ssh] connect: auth password OK")
            }
            Log.d(TAG, "[ssh] connect: DONE host=$host:$port")
            val old = clientRef.getAndSet(client)
            old?.closeQuietly()
            return client
        } catch (e: Exception) {
            Log.e(TAG, "[ssh] connect FAIL: ${e.javaClass.simpleName}: ${e.message}", e)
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

    // ─── Session Exec ───

    private fun execSession(
        client: SSHClient,
        command: String,
        timeoutMs: Long,
    ): TermuxExecutor.Outcome {
        Log.d(TAG, "[ssh] execSession START: cmd=${command.take(200)} timeout=${timeoutMs}ms")
        val session = client.startSession()
        return session.use { sess ->
            val cmd = sess.exec(command)
            Log.d(TAG, "[ssh] execSession: waiting join(${timeoutMs}ms) ...")
            cmd.join(timeoutMs, TimeUnit.MILLISECONDS)
            val exitCode = cmd.exitStatus ?: -1
            Log.d(TAG, "[ssh] execSession: join done exit=$exitCode")
            val stdout = cmd.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val stderr = cmd.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            Log.d(TAG, "[ssh] execSession DONE: stdout=${stdout.length}B stderr=${stderr.length}B exit=$exitCode")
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
