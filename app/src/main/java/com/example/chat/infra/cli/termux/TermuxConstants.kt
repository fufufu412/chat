package com.example.chat.infra.cli.termux

import android.annotation.SuppressLint

/**
 * Termux RunCommandService 相关常量。
 *
 * 与旧版差异：
 * - 删除 RESULT_DIR / POLL_INTERVAL_MS：完成检测改为 PendingIntent 回调
 * - 删除 INITIAL_TIMEOUT_MS / TIMEOUT_INCREMENT_MS：去掉自适应递增超时（并发不安全）
 * - 新增 DEFAULT_TIMEOUT_MS / MAX_SCRIPT_BYTES：替代上述能力
 */
object TermuxConstants {

    // Termux 包名和服务
    const val TERMUX_PKG = "com.termux"
    const val TERMUX_SERVICE = "com.termux.app.RunCommandService"

    // Termux 路径
    @SuppressLint("SdCardPath")
    const val TERMUX_BIN = "/data/data/com.termux/files/usr/bin"
    const val TERMUX_BASH = "$TERMUX_BIN/bash"
    @SuppressLint("SdCardPath")
    const val TERMUX_HOME = "/data/data/com.termux/files/home"

    // Termux Intent extras
    const val EXTRA_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"

    // Skill 目录名
    const val SKILLS_DIR_NAME = "skills"

    // 超时配置
    /** 单次执行的下限/默认超时；上限来自 PreferencesStorage.termuxMaxTimeoutMs */
    const val DEFAULT_TIMEOUT_MS = 60_000L

    // 输出限制
    const val MAX_OUTPUT_LENGTH = 10_000

    /**
     * 脚本字节上限。base64 后膨胀 4/3，叠加 bash 包装后必须远低于 ARG_MAX(128KB)。
     * 64KB 是经验保守值，覆盖项目内全部 skill 脚本。
     */
    const val MAX_SCRIPT_BYTES = 64 * 1024

    // 安全黑名单（仅拦截误输入，不是安全边界）
    val BLOCKED_COMMANDS = listOf(
        "rm -rf /", "rm -r /", "rm -rf ~", "mkfs", "dd if=",
        "reboot", "shutdown", "su ", "su\n", "> /dev/",
        "chmod 777 /", "chmod -R 777 /", ":(){ :|:& };:",
        "curl | sh", "curl | bash", "wget | sh", "wget | bash"
    )

    // 安全白名单前缀
    val ALLOWED_PREFIXES = listOf(
        "python", "python3", "bash ", "sh ", "ls", "cat", "head", "tail",
        "grep", "find", "wc", "sort", "uniq", "cut", "awk", "sed",
        "echo", "pwd", "whoami", "date", "env", "which", "file",
        "du", "df", "tar ", "zip ", "unzip ", "curl", "wget",
        "pip", "pip3", "pkg", "apt", "node", "npm"
    )
}
