package com.example.chat.infra.cli.termux

import android.annotation.SuppressLint

/**
 * Termux RunCommandService 相关常量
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

    // 文件轮询结果目录
    @SuppressLint("SdCardPath")
    const val RESULT_DIR = "/sdcard/ChatApp_results"
    const val POLL_INTERVAL_MS = 1000L

    // Skill 目录名
    const val SKILLS_DIR_NAME = "skills"

    // 超时配置
    const val INITIAL_TIMEOUT_MS = 60_000L
    const val TIMEOUT_INCREMENT_MS = 30_000L

    // 输出限制
    const val MAX_OUTPUT_LENGTH = 10_000

    // 安全黑名单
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
