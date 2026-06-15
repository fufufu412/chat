package com.example.chat.infra.cli.tools

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.termux.EnvLoader
import com.example.chat.infra.cli.termux.TermuxConstants.BLOCKED_COMMANDS
import com.example.chat.infra.cli.termux.TermuxConstants.ALLOWED_PREFIXES
import com.example.chat.infra.cli.termux.TermuxConstants.INITIAL_TIMEOUT_MS
import com.example.chat.infra.cli.termux.TermuxConstants.TIMEOUT_INCREMENT_MS
import com.example.chat.infra.cli.termux.TermuxConstants.MAX_OUTPUT_LENGTH
import com.example.chat.infra.cli.termux.TermuxConstants.SKILLS_DIR_NAME
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_PKG
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_SERVICE
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_BASH
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_HOME
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_PATH
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_ARGUMENTS
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_WORKDIR
import com.example.chat.infra.cli.termux.TermuxConstants.EXTRA_BACKGROUND
import com.example.chat.infra.cli.termux.TermuxConstants.RESULT_DIR
import com.example.chat.infra.cli.termux.TermuxConstants.POLL_INTERVAL_MS
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@Tool(name = "TermuxTool",category = "脚本执行")
class TermuxTool(
    private val context: Context,
    private val preferencesStorage: PreferencesStorage
) {

    // 自动管理的超时时间：初始 60s，每次超时递增 30s，最大值从设置读取
    private var currentTimeoutMs = INITIAL_TIMEOUT_MS

    companion object {
        private const val TAG = "TermuxTool"
    }

    suspend fun execute(skillId: String, script: String, args: String): String {
        return executeScript(skillId, script, args)
    }
    

    @ToolMethod(
        title = "执行简单命令",
        description = "执行安全白名单内的命令(python/ls/cat/grep等)，无需授权。非白名单命令请用 executeBash。"
    )
    suspend fun run(
        @ToolParam("command", description = "要执行的命令（必须以白名单前缀开头）") command: String,
        @ToolParam("workDir", description = "工作目录（绝对路径）", defaultValue = "") workDir: String = ""
    ): String {
        val validation = validateCommand(command)
        if (!validation.isValid) return "错误: ${validation.errorMessage}"

        if (!isAllowedCommand(command)) {
            return "错误: 命令不在安全白名单中，请使用 executeBash（需授权）\n白名单前缀: ${ALLOWED_PREFIXES.joinToString(", ")}"
        }

        return executeViaTermux(command, workDir.ifBlank { TERMUX_HOME })
    }

    @ToolMethod(
        title = "执行 Bash 命令",
        description = "通过 Termux bash 执行任意 shell 命令。白名单命令直接执行，其他命令需授权。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_TERMUX)
    suspend fun executeBash(
        @ToolParam("command", description = "要执行的 bash 命令") command: String,
        @ToolParam("workDir", description = "工作目录（绝对路径），默认为 Termux home 目录", defaultValue = "") workDir: String = ""
    ): String {
        val validation = validateCommand(command)
        if (!validation.isValid) return "错误: ${validation.errorMessage}"

        return executeViaTermux(command, workDir.ifBlank { TERMUX_HOME })
    }

    @ToolMethod(
        title = "执行 Skill 脚本",
        description = "执行 skill 捆绑的脚本文件（.py/.sh），通过 Termux RunCommandService 运行。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_TERMUX)
    suspend fun executeScript(
        @ToolParam("skillId", description = "skill 目录名，如 news_query") skillId: String,
        @ToolParam("script", description = "脚本文件名，如 fetch_news.py") script: String,
        @ToolParam("args", description = "命令行参数", defaultValue = "") args: String = ""
    ): String {
        Log.d(TAG, "executeScript START: skillId=$skillId, script=$script, args=$args")

        // 1. 定位源脚本
        val srcDir = File(context.filesDir, "$SKILLS_DIR_NAME/$skillId/scripts")
        if (!srcDir.exists()) {
            Log.d(TAG, "错误: skill '$skillId' 没有 scripts 目录\n路径: ${srcDir.absolutePath}")
            return "错误: skill '$skillId' 没有 scripts 目录\n路径: ${srcDir.absolutePath}"
        }

        val cleanScript = script.removePrefix("scripts/").removePrefix("./")
        val srcFile = File(srcDir, cleanScript)

        if (!srcFile.canonicalPath.startsWith(srcDir.canonicalPath)) {
            Log.d(TAG, "错误: 脚本路径不合法（路径遍历检测）")
            return "错误: 脚本路径不合法（路径遍历检测）"
        }
        if (!srcFile.exists()) {
            Log.d(TAG, "错误: 脚本不存在 - ${srcFile.absolutePath}")
            return "错误: 脚本不存在 - ${srcFile.absolutePath}"
        }

        // 2. 读取脚本内容，base64 编码后通过 bash 写入 Termux home 目录再执行
        val scriptContent = srcFile.readBytes()
        val b64 = Base64.encodeToString(scriptContent, Base64.NO_WRAP)
        val termuxScriptDir = "$TERMUX_HOME/.chatapp_skills/$skillId"
        val termuxScriptPath = "$termuxScriptDir/$cleanScript"

        // 3. 选择解释器
        val interpreter = when (srcFile.extension.lowercase()) {
            "py" -> "python3"
            "sh" -> "bash"
            else -> ""
        }

        // 4. 构建命令：创建目录 → 解码脚本 → 复制 .env → 执行
        val envContent = EnvLoader.readEnvContent(context)
        val envB64 = if (envContent.isNotBlank()) {
            Base64.encodeToString(envContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        } else ""

        val command = buildString {
            append("mkdir -p '$termuxScriptDir'")
            append(" && echo '$b64' | base64 -d > '$termuxScriptPath'")
            if (envB64.isNotBlank()) {
                // 将 .env 写入脚本目录，脚本可直接读取
                append(" && echo '$envB64' | base64 -d > '$termuxScriptDir/.env'")
            }
            if (interpreter.isNotEmpty()) {
                append(" && $interpreter '$termuxScriptPath'")
            } else {
                append(" && chmod +x '$termuxScriptPath' && '$termuxScriptPath'")
            }
            if (args.isNotBlank()) append(" $args")
        }

        Log.d(TAG, "执行 skill 脚本: skillId=$skillId, script=$cleanScript, interpreter=$interpreter")

        val result = executeViaTermux(command, termuxScriptDir)
        Log.d(TAG, "executeScript END: result.length=${result.length} , result = $result")
        return result
    }

    @ToolMethod(
        title = "检查 Termux 环境",
        description = "检查 Termux 是否已安装且 RunCommandService 可用"
    )
    suspend fun checkEnvironment(): String = withContext(Dispatchers.IO) {
        buildString {
            appendLine("=== Termux 环境检查 ===")

            val termuxInstalled = isTermuxInstalled()
            appendLine("Termux 安装: ${if (termuxInstalled) "已安装" else "未安装"}")

            if (!termuxInstalled) {
                appendLine()
                appendLine("安装指南:")
                appendLine("1. 从 F-Droid 安装 Termux")
                appendLine("2. 打开 Termux 运行: pkg update && pkg install python")
                appendLine("3. 设置允许外部调用:")
                appendLine("   echo 'allow-external-apps=true' >> ~/.termux/termux.properties")
                appendLine("4. 在系统设置中授予本 App RUN_COMMAND 权限")
                return@buildString
            }

            val hasPermission = hasRunCommandPermission()
            appendLine("RUN_COMMAND 权限: ${if (hasPermission) "已授予" else "未授予"}")
            if (!hasPermission) {
                appendLine()
                appendLine("请授予 RUN_COMMAND 权限:")
                appendLine("1. 打开系统「设置 → 应用 → 本应用 → 权限」")
                appendLine("2. 找到并授予「RUN_COMMAND」权限")
                appendLine("3. 部分设备需要先打开一次 Termux 才能看到该权限")
                return@buildString
            }

            try {
                val result = executeViaTermux("echo 'termux_ok' && python3 --version 2>&1", TERMUX_HOME)
                if (result.contains("termux_ok")) {
                    appendLine("RunCommandService: 可用")
                    val pythonLine = result.lines().find { it.startsWith("Python") }
                    if (pythonLine != null) {
                        appendLine("Python: $pythonLine")
                    } else {
                        appendLine("Python: 未安装（请运行 pkg install python）")
                    }
                } else {
                    appendLine("RunCommandService: 不可用")
                    appendLine("返回: $result")
                }
            } catch (e: Exception) {
                appendLine("RunCommandService: 测试失败 - ${e.message}")
                appendLine()
                appendLine("请确认:")
                appendLine("1. Termux 中已设置 allow-external-apps=true")
                appendLine("2. 已在系统设置中授予 RUN_COMMAND 权限")
            }

            appendLine("脚本传输方式: base64 编码后在 Termux 内部解码执行")
        }
    }

    // ========== 核心执行引擎 ==========

    private suspend fun executeViaTermux(
        command: String,
        workDir: String
    ): String = withContext(Dispatchers.IO) {
        if (!isTermuxInstalled()) {
            return@withContext buildTermuxNotFoundMessage()
        }

        if (!hasRunCommandPermission()) {
            return@withContext buildPermissionDeniedMessage()
        }

        val maxTimeout = preferencesStorage.termuxMaxTimeoutMs.toLong().coerceIn(INITIAL_TIMEOUT_MS, 300_000L)
        val safeTimeout = currentTimeoutMs.coerceIn(INITIAL_TIMEOUT_MS, maxTimeout)
        val requestId = java.util.UUID.randomUUID().toString().take(8)
        val resultFile = "$RESULT_DIR/result_$requestId.txt"
        val exitFile = "$RESULT_DIR/exit_$requestId.txt"

        // 包装命令：脚本输出写到共享存储文件，并 chmod 使本 App 可读
        val wrappedCommand = "mkdir -p '$RESULT_DIR' && $command > '$resultFile' 2>&1; echo \$? > '$exitFile'; chmod 644 '$resultFile' '$exitFile'"

        val envVars = EnvLoader.load(context)
        val fullCommand = buildCommandWithEnv(wrappedCommand, envVars)
        Log.d(TAG, "executeViaTermux: requestId=$requestId, timeout=${safeTimeout}ms")
        Log.d(TAG, "完整命令长度: ${fullCommand.length}")

        // 发送命令到 Termux
        try {
            val serviceIntent = Intent().apply {
                component = ComponentName(TERMUX_PKG, TERMUX_SERVICE)
                setAction("com.termux.RUN_COMMAND")
                putExtra(EXTRA_PATH, TERMUX_BASH)
                putExtra(EXTRA_ARGUMENTS, arrayOf("-c", fullCommand))
                putExtra(EXTRA_WORKDIR, workDir)
                putExtra(EXTRA_BACKGROUND, true)
            }
            context.startService(serviceIntent)
            Log.d(TAG, "已发送命令到 Termux RunCommandService")
        } catch (e: Exception) {
            Log.e(TAG, "启动 Termux 服务失败", e)
            return@withContext "错误: 启动 Termux 服务失败 - ${e.message}"
        }

        // 轮询结果文件
        val startTime = System.currentTimeMillis()
        val outFile = File(resultFile)
        val exitCodeFile = File(exitFile)

        while (System.currentTimeMillis() - startTime < safeTimeout) {
            delay(POLL_INTERVAL_MS)

            if (exitCodeFile.exists() && outFile.exists()) {
                Log.d(TAG, "exit 文件已出现，耗时 ${System.currentTimeMillis() - startTime}ms")
                Log.d(TAG, "exit 文件路径: ${exitCodeFile.absolutePath}, 大小: ${exitCodeFile.length()}")
                Log.d(TAG, "result 文件路径: ${outFile.absolutePath}, 存在: ${outFile.exists()}, 大小: ${outFile.length()}")

                // 等待 result 文件写入完成（exit 出现时 result 可能还在 flush）
                delay(500)

                Log.d(TAG, "延迟后 result 文件大小: ${outFile.length()}")

                val rawExit = try { exitCodeFile.readText() } catch (e: Exception) { Log.e(TAG, "读取 exit 文件失败", e); "" }
                val rawStdout = try { if (outFile.exists()) outFile.readText() else "" } catch (e: Exception) { Log.e(TAG, "读取 result 文件失败", e); "" }
                Log.d(TAG, "原始 exit 文件内容: '${rawExit.trim()}'")
                Log.d(TAG, "原始 stdout 文件内容 (前500字): '${rawStdout.take(500)}'")

                val stdout = rawStdout.trim()
                val exitCode = rawExit.trim().toIntOrNull() ?: -1

                // 清理临时文件
                try { outFile.delete() } catch (_: Exception) {}
                try { exitCodeFile.delete() } catch (_: Exception) {}

                Log.d(TAG, "Termux 结果: exitCode=$exitCode, stdout.len=${stdout.length}")
                // 成功：重置超时为初始值
                currentTimeoutMs = INITIAL_TIMEOUT_MS
                return@withContext buildResult(exitCode, stdout, "")
            }
        }

        // 超时：递增超时时间
        currentTimeoutMs = (currentTimeoutMs + TIMEOUT_INCREMENT_MS).coerceAtMost(maxTimeout)
        try { outFile.delete() } catch (_: Exception) {}
        try { exitCodeFile.delete() } catch (_: Exception) {}
        Log.w(TAG, "Termux 执行超时: ${safeTimeout}ms，下次超时: ${currentTimeoutMs}ms")
        "错误: 执行超时（${safeTimeout}ms），可能 Termux 未运行或命令耗时过长"
    }

    // ========== 命令构建 ==========

    private fun buildCommandWithEnv(command: String, envVars: Map<String, String>): String {
        if (envVars.isEmpty()) return command
        val exports = envVars.entries.joinToString("; ") { (k, v) ->
            "export ${k}='${v.replace("'", "'\\''")}'"
        }
        return "$exports; $command"
    }

    // ========== 命令验证 ==========

    private data class ValidationResult(val isValid: Boolean, val errorMessage: String? = null)

    private fun validateCommand(command: String): ValidationResult {
        if (command.isBlank()) return ValidationResult(false, "命令不能为空")
        val trimmed = command.trim()
        for (blocked in BLOCKED_COMMANDS) {
            if (trimmed.contains(blocked, ignoreCase = true)) {
                return ValidationResult(false, "命令被禁止：包含危险操作 [$blocked]")
            }
        }
        return ValidationResult(true)
    }

    private fun isAllowedCommand(command: String): Boolean {
        val trimmed = command.trim()
        return ALLOWED_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    // ========== 工具方法 ==========

    private fun isTermuxInstalled(): Boolean {
        return try {
            context.packageManager.getPackageInfo(TERMUX_PKG, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun hasRunCommandPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, "com.termux.permission.RUN_COMMAND"
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun buildResult(exitCode: Int, stdout: String, stderr: String): String {
        val output = buildString {
            if (stdout.isNotEmpty()) append(stdout)
            if (stderr.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                append(stderr)
            }
        }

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

    private fun buildPermissionDeniedMessage(): String {
        return buildString {
            append("错误: 未获得 Termux RUN_COMMAND 权限\n\n")
            append("请按以下步骤授权：\n")
            append("1. 打开系统「设置 → 应用 → 本应用 → 权限」\n")
            append("2. 找到「RUN_COMMAND」或「Termux」相关权限并授予\n")
            append("3. 如果找不到该权限，请在 Termux 中执行：\n")
            append("   echo 'allow-external-apps=true' >> ~/.termux/termux.properties\n")
            append("4. 然后重启 Termux 并重新打开本应用\n")
            append("\n提示：部分设备需要在 Termux 首次启动后才会注册该权限。")
        }
    }

    private fun buildTermuxNotFoundMessage(): String {
        return buildString {
            append("未找到 Termux\n\n")
            append("请按以下步骤安装：\n")
            append("1. 从 F-Droid 安装 Termux\n")
            append("2. 打开 Termux 运行：pkg update && pkg install python\n")
            append("3. 设置允许外部调用：\n")
            append("   echo 'allow-external-apps=true' >> ~/.termux/termux.properties\n")
            append("4. 在系统设置中授予本 App「RUN_COMMAND」权限\n")
            append("\n完成后重新尝试执行。")
        }
    }
}
