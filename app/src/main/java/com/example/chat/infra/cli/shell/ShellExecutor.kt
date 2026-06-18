package com.example.chat.infra.cli.shell

import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.InputStream

/**
 * Shell 命令执行引擎。
 *
 * 关键修复：
 * 1. **argv 直传**：直接把 [ShellCommand.argv] 作为 `IShizukuService.newProcess` 的第一个参数，
 *    远端不会再走 `sh -c`，从根本上消除拼接注入。
 * 2. **stdout/stderr 并行读**：用 `async` 双协程并行 drain，避免管道写阻塞导致 `waitFor` 死锁。
 * 3. **输出大小上限**：限制返回到上层的字节数（默认 256KB），到达上限后继续 drain 但不再写入缓冲，
 *    避免 OOM 同时不让对端写阻塞。
 * 4. **finally 销毁远端进程**：超时/异常一律 `remote.destroy()`，杜绝 Shizuku 端孤儿子进程。
 * 5. **立即关闭 stdin**：避免某些命令等待标准输入而永不退出。
 */
class ShellExecutor(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
) {

    /**
     * 执行结果。
     * @property exitCode 退出码（0 = 成功）
     * @property stdout 标准输出（已按 [maxOutputBytes] 截断）
     * @property stderr 标准错误（已按 [maxOutputBytes] 截断）
     * @property truncated 是否发生过截断
     */
    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val truncated: Boolean,
    )

    /** Shizuku 不可用时抛出 */
    class ShizukuUnavailableException(message: String) : RuntimeException(message)

    /**
     * 执行命令。调用方需提前确保已通过 [ShellPolicy] 决策与 Shizuku 权限校验。
     *
     * @throws ShizukuUnavailableException Binder 不可用
     * @throws kotlinx.coroutines.TimeoutCancellationException 超时
     */
    suspend fun run(cmd: ShellCommand): Result = withContext(Dispatchers.IO) {
        val binder = Shizuku.getBinder()
            ?: throw ShizukuUnavailableException("Shizuku Binder 不可用")
        val service = IShizukuService.Stub.asInterface(binder)

        // ★ argv 直传，无 sh -c
        val remote = service.newProcess(cmd.argv.toTypedArray(), null, null)

        val stdoutStream = ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream)
        val stderrStream = ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream)

        // 立即关闭 stdin，避免命令等待输入
        runCatching {
            ParcelFileDescriptor.AutoCloseOutputStream(remote.outputStream).close()
        }

        try {
            withTimeout(timeoutMs) {
                coroutineScope {
                    val outDeferred = async { readCapped(stdoutStream, maxOutputBytes) }
                    val errDeferred = async { readCapped(stderrStream, maxOutputBytes) }

                    val outResult = outDeferred.await()
                    val errResult = errDeferred.await()
                    val exit = runInterruptible { remote.waitFor() }

                    Result(
                        exitCode = exit,
                        stdout = outResult.text,
                        stderr = errResult.text,
                        truncated = outResult.truncated || errResult.truncated,
                    )
                }
            }
        } catch (t: Throwable) {
            // 超时 / 取消 / 任何异常 → 强制销毁远端进程，杜绝孤儿
            runCatching { remote.destroy() }
                .onFailure { Log.w(TAG, "destroy remote process failed: ${it.message}") }
            throw t
        } finally {
            runCatching { stdoutStream.close() }
            runCatching { stderrStream.close() }
        }
    }

    /** 读取流，达到上限后继续 drain（避免对端阻塞）但不再缓冲 */
    private data class Capped(val text: String, val truncated: Boolean)

    private fun readCapped(input: InputStream, max: Int): Capped {
        val buf = ByteArray(8 * 1024)
        val sink = ByteArray(max)
        var written = 0
        var truncated = false
        while (true) {
            val n = try {
                input.read(buf)
            } catch (_: Exception) {
                break
            }
            if (n <= 0) break
            val canWrite = (max - written).coerceAtLeast(0)
            if (canWrite == 0) {
                truncated = true
                continue   // 继续 drain，但不再缓冲
            }
            val toCopy = minOf(n, canWrite)
            System.arraycopy(buf, 0, sink, written, toCopy)
            written += toCopy
            if (toCopy < n) truncated = true
        }
        return Capped(String(sink, 0, written, Charsets.UTF_8), truncated)
    }

    companion object {
        private const val TAG = "ShellExecutor"
        const val DEFAULT_TIMEOUT_MS = 10_000L
        const val DEFAULT_MAX_OUTPUT_BYTES = 256 * 1024
    }
}
