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

    // Skill 目录名（委托到 SkillsPath 统一信源）
    val SKILLS_DIR_NAME: String get() = com.example.chat.core.agent.skill.SkillsPath.RELATIVE_ROOT

    // 超时配置
    /** 单次执行的下限/默认超时；上限来自 PreferencesStorage.termuxMaxTimeoutMs */
    const val DEFAULT_TIMEOUT_MS = 60_000L

    /**
     * 冷启动预热超时。Splash 阶段/首次调用前用这条短超时探测 Termux 进程是否就绪，
     * 避免用户实际命令被 60s 死等吞掉。
     */
    const val WARMUP_TIMEOUT_MS = 3_000L

    /**
     * 预热探针命令：跑通就视为 RunCommandService 已就绪。magic 串用于回调校验，防止误判。
     */
    const val WARMUP_COMMAND = "echo __chatapp_ready__"
    const val WARMUP_MARKER = "__chatapp_ready__"

    /**
     * 持久化 ReadyState 用的 SharedPreferences 名称。
     * 与 TermuxInitializer 的 PREFS_NAME 共用一份，避免拆两个文件。
     */
    const val PREFS_READY_STATE = "chatapp_init"
    const val KEY_READY_STATE = "termux_ready_state"
    const val KEY_READY_STATE_AT = "termux_ready_state_at"

    /**
     * 持久化 ReadyState 的有效期。超出后一律当作 UNKNOWN，强制重探测。
     * 设 5 分钟是为了覆盖"用户切走几分钟后切回"这种热启动场景，又能在 Termux 进程
     * 被系统杀掉后及时发现。
     */
    const val READY_TTL_MS = 5 * 60 * 1000L

    /**
     * Termux 被清理/杀死后，拉起 UI 等待 bootstrap 完成的最大时间。
     * 过长会阻塞启动流程，过短可能等不到 Termux 首次初始化完成。
     */
    const val RECOVERY_MAX_WAIT_MS = 15_000L

    /**
     * 拉起 Termux UI 后，轮询其是否就绪的间隔。
     */
    const val RECOVERY_POLL_INTERVAL_MS = 500L

    // 输出限制已迁移到 TermuxTool.SAFETY_MAX_OUTPUT_CHARS（对齐 Claude Code 50K 量级）
    // 旧 MAX_OUTPUT_LENGTH = 10_000 已废弃删除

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
