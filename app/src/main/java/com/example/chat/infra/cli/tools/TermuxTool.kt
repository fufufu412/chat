package com.example.chat.infra.cli.tools

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Termux Bash 命令执行工具
 *
 * 通过 Termux 的 bash 环境执行 shell 命令和脚本。
 * 适用于 skill 脚本执行、数据处理等非设备操控场景。
 *
 * 安全机制：
 * - 黑名单：禁止危险命令（rm -rf /, su, reboot 等）
 * - 沙箱：工作目录限制在 app files 和 skill scripts 目录内
 * - 白名单：安全命令前缀可直接执行（python, ls, cat, grep 等）
 * - 非白名单命令需用户授权（@DangerousOp）
 * - 超时控制：默认 30 秒，最大 120 秒
 * - 输出截断：最大 10000 字符
 */
@Tool(name = "TermuxTool", category = "脚本执行")
class TermuxTool(private val context: Context) {

    companion object {
        private const val TAG = "TermuxTool"
        private const val DEFAULT_TIMEOUT_MS = 30_000L
        private const val MAX_TIMEOUT_MS = 120_000L
        private const val MAX_OUTPUT_LENGTH = 10_000
        private const val SKILLS_DIR_NAME = "skills"

        /** Termux bash 可能的路径 */
        @SuppressLint("SdCardPath")
        private val BASH_CANDIDATES = listOf(
            "/data/data/com.termux/files/usr/bin/bash",
            "bash"
        )

        /** 始终禁止的危险命令片段 */
        private val BLOCKED_COMMANDS = listOf(
            "rm -rf /",
            "rm -r /",
            "rm -rf ~",
            "mkfs",
            "dd if=",
            "reboot",
            "shutdown",
            "su ",
            "su\n",
            "> /dev/",
            "chmod 777 /",
            "chmod -R 777 /",
            ":(){ :|:& };:",   // fork bomb
            "curl | sh",
            "curl | bash",
            "wget | sh",
            "wget | bash"
        )

        /** 安全命令白名单前缀（可直接执行，无需授权） */
        private val ALLOWED_PREFIXES = listOf(
            "python",
            "python3",
            "bash ",
            "sh ",
            "ls",
            "cat",
            "head",
            "tail",
            "grep",
            "find",
            "wc",
            "sort",
            "uniq",
            "cut",
            "awk",
            "sed",
            "echo",
            "pwd",
            "whoami",
            "date",
            "env",
            "which",
            "file",
            "du",
            "df",
            "tar ",
            "zip ",
            "unzip ",
            "curl",
            "wget",
            "pip",
            "pip3",
            "node",
            "npm"
        )
    }

    // ========== 公开 API ==========

    /**
     * 执行简单命令（白名单内，无需授权）
     *
     * 仅接受安全白名单前缀的命令：python, ls, cat, grep, find, echo 等。
     * 非白名单命令会被拒绝，请使用 executeBash（需授权）。
     */
    @ToolMethod(
        title = "执行简单命令",
        description = "执行安全白名单内的命令(python/ls/cat/grep等)，无需授权。非白名单命令请用 executeBash。"
    )
    suspend fun run(
        @ToolParam("command", description = "要执行的命令（必须以白名单前缀开头）") command: String,
        @ToolParam("workDir", description = "工作目录（绝对路径）", defaultValue = "") workDir: String = "",
        @ToolParam("timeout", description = "超时时间(毫秒)，默认 30000", defaultValue = "30000") timeout: Long = DEFAULT_TIMEOUT_MS
    ): String = withContext(Dispatchers.IO) {
        // 1. 黑名单检查
        val validation = validateCommand(command)
        if (!validation.isValid) {
            return@withContext "错误: ${validation.errorMessage}"
        }

        // 2. 白名单检查（非白名单直接拒绝）
        if (!isAllowedCommand(command)) {
            return@withContext "错误: 命令不在安全白名单中，请使用 executeBash（需授权）\n白名单前缀: ${ALLOWED_PREFIXES.joinToString(", ")}"
        }

        // 3. 解析工作目录
        val dir = resolveWorkDir(workDir)

        // 4. 执行
        executeViaBash(command, dir, timeout)
    }

    /**
     * 执行 Bash 命令（任意命令，需授权）
     *
     * - 白名单命令直接执行
     * - 非白名单命令需用户授权
     * - 工作目录限制在沙箱内
     */
    @ToolMethod(
        title = "执行 Bash 命令",
        description = "通过 Termux bash 执行任意 shell 命令。白名单命令直接执行，其他命令需授权。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_TERMUX)
    suspend fun executeBash(
        @ToolParam("command", description = "要执行的 bash 命令") command: String,
        @ToolParam("workDir", description = "工作目录（绝对路径），默认为 app files 目录", defaultValue = "") workDir: String = "",
        @ToolParam("timeout", description = "超时时间(毫秒)，默认 30000", defaultValue = "30000") timeout: Long = DEFAULT_TIMEOUT_MS
    ): String = withContext(Dispatchers.IO) {
        // 1. 命令验证
        val validation = validateCommand(command)
        if (!validation.isValid) {
            return@withContext "错误: ${validation.errorMessage}"
        }

        // 2. 解析工作目录
        val dir = resolveWorkDir(workDir)

        // 3. 执行
        executeViaBash(command, dir, timeout)
    }

    /**
     * 执行 skill 捆绑的脚本
     *
     * 自动定位 skill 的 scripts 目录，按文件扩展名选择解释器：
     * - .py → python3
     * - .sh → bash
     * - 其他 → 直接执行
     */
    @ToolMethod(
        title = "执行 Skill 脚本",
        description = "执行 skill 捆绑的脚本文件（.py/.sh），自动在 skill 脚本目录下运行。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_TERMUX)
    suspend fun executeScript(
        @ToolParam("skillId", description = "skill 目录名，如 news_query") skillId: String,
        @ToolParam("script", description = "脚本相对路径，如 scripts/fetch_news.py") script: String,
        @ToolParam("args", description = "命令行参数", defaultValue = "") args: String = "",
        @ToolParam("timeout", description = "超时时间(毫秒)，默认 30000", defaultValue = "30000") timeout: Long = DEFAULT_TIMEOUT_MS
    ): String = withContext(Dispatchers.IO) {
        // 1. 定位脚本文件
        val scriptsDir = File(context.filesDir, "$SKILLS_DIR_NAME/$skillId/scripts")
        if (!scriptsDir.exists()) {
            return@withContext "错误: skill '$skillId' 没有 scripts 目录\n路径: ${scriptsDir.absolutePath}"
        }

        val scriptFile = File(scriptsDir, script)
        // 安全检查：防止路径遍历
        if (!scriptFile.canonicalPath.startsWith(scriptsDir.canonicalPath)) {
            return@withContext "错误: 脚本路径不合法（路径遍历检测）"
        }
        if (!scriptFile.exists()) {
            return@withContext "错误: 脚本不存在 - ${scriptFile.absolutePath}"
        }

        // 2. 根据扩展名选择解释器
        val command = when (scriptFile.extension.lowercase()) {
            "py" -> {
                val python = findPython()
                    ?: return@withContext "错误: 未找到 Python 解释器，请安装 Termux 并运行 pkg install python"
                buildString {
                    append("$python -u ${scriptFile.absolutePath}")
                    if (args.isNotBlank()) append(" $args")
                }
            }
            "sh" -> {
                val bash = findBash()
                    ?: return@withContext "错误: 未找到 bash"
                buildString {
                    append("$bash ${scriptFile.absolutePath}")
                    if (args.isNotBlank()) append(" $args")
                }
            }
            else -> {
                if (!scriptFile.canExecute()) {
                    return@withContext "错误: 脚本没有执行权限 - ${scriptFile.name}"
                }
                buildString {
                    append(scriptFile.absolutePath)
                    if (args.isNotBlank()) append(" $args")
                }
            }
        }

        Log.d(TAG, "执行 skill 脚本: skillId=$skillId, script=$script")

        // 3. 在 scripts 目录下执行
        executeViaBash(command, scriptsDir, timeout)
    }

    /**
     * 检查 Termux bash 环境是否可用
     */
    @ToolMethod(
        title = "检查 Termux 环境",
        description = "检查 Termux bash 和 Python 是否可用"
    )
    suspend fun checkEnvironment(): String = withContext(Dispatchers.IO) {
        val bash = findBash()
        val python = findPython()

        buildString {
            appendLine("=== Termux 环境检查 ===")
            appendLine("Bash: ${bash ?: "未找到"}")
            appendLine("Python: ${python ?: "未找到"}")

            if (bash != null) {
                try {
                    val process = ProcessBuilder(bash, "--version")
                        .redirectErrorStream(true)
                        .start()
                    val output = process.inputStream.bufferedReader().readText().trim().lines().first()
                    process.waitFor()
                    appendLine("Bash 版本: $output")
                } catch (e: Exception) {
                    appendLine("Bash 版本: 检测失败 - ${e.message}")
                }
            }

            if (python != null) {
                try {
                    val process = ProcessBuilder(python, "--version")
                        .redirectErrorStream(true)
                        .start()
                    val output = process.inputStream.bufferedReader().readText().trim()
                    process.waitFor()
                    appendLine("Python 版本: $output")
                } catch (e: Exception) {
                    appendLine("Python 版本: 检测失败 - ${e.message}")
                }
            }

            if (bash == null) {
                appendLine()
                appendLine("安装指南:")
                appendLine("1. 从 F-Droid 安装 Termux")
                appendLine("2. 打开 Termux 运行: pkg update && pkg install bash python")
            }
        }
    }

    // ========== 命令验证 ==========

    private data class ValidationResult(
        val isValid: Boolean,
        val errorMessage: String? = null
    )

    /**
     * 验证命令安全性
     */
    private fun validateCommand(command: String): ValidationResult {
        if (command.isBlank()) {
            return ValidationResult(false, "命令不能为空")
        }

        val trimmed = command.trim()

        // 黑名单检查
        for (blocked in BLOCKED_COMMANDS) {
            if (trimmed.contains(blocked, ignoreCase = true)) {
                return ValidationResult(false, "命令被禁止：包含危险操作 [$blocked]")
            }
        }

        return ValidationResult(true)
    }

    /**
     * 检查命令是否在白名单内
     */
    private fun isAllowedCommand(command: String): Boolean {
        val trimmed = command.trim()
        return ALLOWED_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    // ========== 沙箱 ==========

    /**
     * 解析并验证工作目录
     *
     * 允许的目录：
     * - app filesDir（默认）
     * - app cacheDir
     * - skill scripts 目录
     */
    private fun resolveWorkDir(workDir: String): File {
        if (workDir.isBlank()) {
            return context.filesDir
        }

        val dir = File(workDir)

        // 安全检查：路径遍历
        val canonicalPath = dir.canonicalPath
        val filesPath = context.filesDir.canonicalPath
        val cachePath = context.cacheDir.canonicalPath

        if (canonicalPath.startsWith(filesPath) || canonicalPath.startsWith(cachePath)) {
            return dir
        }

        // 不在允许范围内，回退到 filesDir
        Log.w(TAG, "工作目录不在沙箱内，回退到 filesDir: $workDir")
        return context.filesDir
    }

    // ========== 执行引擎 ==========

    /**
     * 通过 Termux bash 执行命令
     */
    @SuppressLint("SdCardPath")
    private suspend fun executeViaBash(
        command: String,
        workDir: File,
        timeout: Long
    ): String = withContext(Dispatchers.IO) {
        val bash = findBash() ?: return@withContext buildBashNotFoundMessage()
        val safeTimeout = timeout.coerceIn(1_000, MAX_TIMEOUT_MS)

        try {
            withTimeout(safeTimeout) {
                Log.d(TAG, "执行: bash -c '$command' (workDir=$workDir)")

                val processBuilder = ProcessBuilder(bash, "-c", command)
                    .directory(workDir)
                    .redirectErrorStream(false)

                // 设置安全的环境变量
                processBuilder.environment().apply {
                    put("HOME", context.filesDir.absolutePath)
                    put("TMPDIR", context.cacheDir.absolutePath)
                    put("TERM", "xterm-256color")
                    // 确保 PATH 包含 Termux
                    val termuxPath = "/data/data/com.termux/files/usr/bin"
                    val currentPath = System.getenv("PATH") ?: ""
                    put("PATH", if (currentPath.contains(termuxPath)) currentPath else "$termuxPath:$currentPath")
                }

                val process = processBuilder.start()

                val stdout = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
                    .use { it.readText() }
                val stderr = BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8))
                    .use { it.readText() }

                val exitCode = process.waitFor()

                buildResult(exitCode, stdout.trim(), stderr.trim())
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            "错误: 执行超时（${safeTimeout}ms），可能存在死循环或耗时操作"
        } catch (e: Exception) {
            Log.e(TAG, "Bash 执行失败", e)
            "错误: Bash 执行失败 - ${e.message}"
        }
    }

    /**
     * 构建执行结果
     */
    private fun buildResult(exitCode: Int, stdout: String, stderr: String): String {
        val output = buildString {
            if (stdout.isNotEmpty()) append(stdout)
            if (stderr.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                append(stderr)
            }
        }

        // 输出截断
        val truncated = if (output.length > MAX_OUTPUT_LENGTH) {
            output.take(MAX_OUTPUT_LENGTH) + "\n... (输出已截断，共 ${output.length} 字符)"
        } else {
            output
        }

        return if (exitCode == 0) {
            truncated.ifEmpty { "命令执行成功" }
        } else {
            "错误: 退出码 $exitCode${if (truncated.isNotEmpty()) "\n$truncated" else ""}"
        }
    }

    // ========== 解释器查找 ==========

    /**
     * 查找 Termux bash
     */
    private fun findBash(): String? {
        for (cmd in BASH_CANDIDATES) {
            try {
                val process = ProcessBuilder(cmd, "--version")
                    .redirectErrorStream(true)
                    .start()
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    Log.d(TAG, "找到 bash: $cmd")
                    return cmd
                }
            } catch (_: Exception) {
                // 继续尝试
            }
        }
        return null
    }

    /**
     * 查找 Python
     */
    @SuppressLint("SdCardPath")
    private fun findPython(): String? {
        val candidates = listOf(
            "python3",
            "python",
            "/data/data/com.termux/files/usr/bin/python3",
            "/data/data/com.termux/files/usr/bin/python"
        )
        for (cmd in candidates) {
            try {
                val process = ProcessBuilder(cmd, "--version")
                    .redirectErrorStream(true)
                    .start()
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    Log.d(TAG, "找到 python: $cmd")
                    return cmd
                }
            } catch (_: Exception) {
                // 继续尝试
            }
        }
        return null
    }

    /**
     * bash 未找到时的提示
     */
    private fun buildBashNotFoundMessage(): String {
        return buildString {
            append("未找到 Termux bash\n\n")
            append("请按以下步骤安装：\n")
            append("1. 从 F-Droid 安装 Termux\n")
            append("2. 打开 Termux 运行：\n")
            append("   pkg update && pkg install bash\n")
            append("3. 验证安装：bash --version\n")
            append("\n安装完成后重新尝试执行。")
        }
    }
}
