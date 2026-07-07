package com.example.chat.infra.cli.termux

import android.content.Context

/**
 * Termux 命令执行后端抽象。
 *
 * 当前有 2 个实现:
 * - [TermuxExecutor] 本体（RUN_COMMAND + PendingIntent 回调，默认）
 * - [SshTermuxBackend]（SSH 通道，支持多 worker 真并发，需用户装 openssh + sshd）
 *
 * 调用方（TermuxTool / ReactRunner）通过 [TermuxExecutor.executeSuspend] 统一入口，
 * 不感知底层后端。切换后端通过 config（termux.ssh.enabled）控制。
 */
interface TermuxBackend {

    /**
     * 同步或异步执行一条 bash 命令。
     *
     * @param command  完整 bash 命令（env vars 已由调用方拼装成 export 前缀或单独传入）
     * @param workDir  Termux 端工作目录
     * @param timeoutMs 超时上限（毫秒）
     * @param extraEnvVars 额外环境变量（通过 export 注入命令前缀）
     * @return 执行结果
     */
    suspend fun execute(
        appContext: Context,
        command: String,
        workDir: String,
        timeoutMs: Long,
        extraEnvVars: Map<String, String> = emptyMap(),
    ): TermuxExecutor.Outcome

    /**
     * 后端是否可用（Termux 已安装、权限已授予、SSH 可连通等）。
     * 返回 false 时 [TermuxExecutor] 降级使用其他后端。
     */
    suspend fun isAvailable(appContext: Context): Boolean

    /**
     * 释放后端持有的长连接（SSH 连接等）。App 关闭或 Termux 重启时调用。
     */
    fun disconnect()
}
