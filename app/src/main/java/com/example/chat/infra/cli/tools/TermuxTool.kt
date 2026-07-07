package com.example.chat.infra.cli.tools

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.core.agent.tool.ToolStructuredResult
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.cli.termux.EnvLoader
import com.example.chat.infra.cli.termux.Singleflight
import com.example.chat.infra.cli.termux.SshTermuxBackend
import com.example.chat.infra.cli.termux.SshdManager
import com.example.chat.infra.cli.termux.TermuxBackend
import com.example.chat.infra.cli.termux.TermuxConstants.ALLOWED_PREFIXES
import com.example.chat.infra.cli.termux.TermuxConstants.BLOCKED_COMMANDS
import com.example.chat.infra.cli.termux.TermuxConstants.DEFAULT_TIMEOUT_MS
import com.example.chat.infra.cli.termux.TermuxConstants.MAX_SCRIPT_BYTES
import com.example.chat.core.agent.skill.SkillsPath
import com.example.chat.infra.cli.termux.TermuxConstants.TERMUX_HOME
import com.example.chat.infra.cli.termux.TermuxExecutor
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Base64 as JdkBase64

@Tool(name = "TermuxTool", category = "脚本执行")
class TermuxTool(
    private val context: Context,
    private val preferencesStorage: PreferencesStorage,
) {
    /**
     * 本次 App 进程生命周期内,SSH → RUN_COMMAND 降级是否已经提示过用户。
     * 避免每次脚本执行都弹 Toast 刷屏。
     */
    private var sshFallbackToastShown = false

    companion object {
        private const val TAG = "TermuxTool"

        /** Termux 内统一的 skill 脚本根目录 */
        private const val TERMUX_SKILLS_ROOT = "$TERMUX_HOME/.chatapp_skills"

        /** Termux 内的 .env 共享路径，在每次命令前 source */
        private const val TERMUX_ENV_FILE = "$TERMUX_HOME/.chatapp.env"

        /**
         * Termux 端可写目录:Python `output.py emit()` 把产物落盘到这里。
         * 默认走 Termux 用户 home(可写),绝不直接写 /data/data/<android-app>/
         * (SELinux 沙箱会拒绝)。Android 端在 stdout 中拦截 <ARTIFACT_B64> 块
         * 把产物 base64 拉回 filesDir/scripts-output/。
         */
        private const val TERMUX_OUTPUT_DIR = "$TERMUX_HOME/.chatapp_output"

        /**
         * 匹配 output.py 输出的 `<ARTIFACT_B64 name="..." size="N">base64</ARTIFACT_B64>`。
         * 整个块(包含标签)由 Android 端在 formatOutcome 拦截后:
         *  1. 解码 base64 写到 filesDir/scripts-output/{name}
         *  2. 从 result 文本中整段删除(不污染 LLM 看到的 text)
         */
        private val ARTIFACT_B64_REGEX = Regex(
            """<ARTIFACT_B64\s+name="([^"]+)"\s+size="(\d+)">([A-Za-z0-9+/=]+)</ARTIFACT_B64>""",
        )

        /** SSH → RUN_COMMAND 降级时给用户的提示文本 */
        private const val SSH_FALLBACK_TOAST_MSG = "SSH 后端不可用,已降级到 RUN_COMMAND 模式"

        /**
         * 输出安全上限（字符数）。
         *
         * 对齐 Claude Code 的 DEFAULT_MAX_RESULT_SIZE_CHARS(50,000) 量级，
         * 远高于旧阈值 10,000，绝大部分正常输出不会触发。
         * 仅防止极端输出（如 cat /dev/urandom、数百 MB 日志）导致 OOM。
         * 超限时截断并提示 LLM 使用 head/tail 分块查看。
         */
        private const val SAFETY_MAX_OUTPUT_CHARS = 100_000

        // P1 并发安全：脚本/lib/.env 三类同步各自 singleflight 去重。
        // 同一 key（脚本路径 / lib 终态路径 / .env 内容哈希）只让首个 caller 真正构建同步命令，
        // 并发 caller 共享其结果。底层 base64 写盘改为 .tmp + mv -f 原子写，杜绝并发截断。
        private val scriptSync = Singleflight<List<String>>()
        private val libSync = Singleflight<List<String>>()
        private val envSync = Singleflight<List<String>>()

        private suspend fun syncIfNeeded(
            sf: Singleflight<List<String>>,
            key: String,
            isUpToDate: () -> Boolean,
            build: () -> List<String>,
        ): List<String> = sf.doWork(key) {
            if (isUpToDate()) emptyList() else build()
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            return md.digest(bytes).joinToString("") { "%02x".format(it) }
        }

        // ============ 阶段 2.1 S0-1: 命令校验（companion 化便于单元测试）============
        // 注释见 instance 方法 validateCommand 的委派链

        /** 命令校验结果（提升为 internal 以便测试） */
        internal data class ValidationResult(val isValid: Boolean, val errorMessage: String? = null)

        /**
         * 严格命令校验（companion 版本，无 instance 依赖）
         * 实现：4 道防线
         *   1. token 切分
         *   2. 第一 token 必须在白名单前缀内（default-deny）
         *   3. 后续 token 不能含 shell 元字符
         *   4. 黑名单子串作为兜底（防白名单前缀 + 变体）
         */
        internal fun validateCommandStrict(command: String): ValidationResult {
            if (command.isBlank()) return ValidationResult(false, "命令不能为空")
            val trimmed = command.trim()

            // 第 4 道：黑名单兜底
            for (blocked in BLOCKED_COMMANDS) {
                if (trimmed.contains(blocked, ignoreCase = true)) {
                    return ValidationResult(false, "命令被禁止：包含危险操作 [$blocked]")
                }
            }

            // 第 1 道：token 切分
            val tokens = tokenizeCommand(trimmed)
            if (tokens.isEmpty()) return ValidationResult(false, "命令解析失败")

            // 第 2 道：白名单 default-deny
            val firstToken = tokens[0]
            val isWhitelisted = ALLOWED_PREFIXES.any { firstToken.equals(it, ignoreCase = true) }
            if (!isWhitelisted) {
                return ValidationResult(
                    false,
                    "命令不在白名单内: $firstToken（仅允许 ${ALLOWED_PREFIXES.take(5).joinToString("/")} 等）"
                )
            }

            // 第 3 道：元字符拒绝
            for ((idx, token) in tokens.withIndex()) {
                if (containsShellMetachar(token)) {
                    return ValidationResult(
                        false,
                        "命令第 ${idx + 1} 个参数含 shell 元字符: '$token'"
                    )
                }
            }

            return ValidationResult(true)
        }

        /** token 切分（按空白） */
        private fun tokenizeCommand(command: String): List<String> =
            command.split(Regex("\\s+")).filter { it.isNotBlank() }

        /**
         * 检查 token 是否含 shell 元字符
         * 白名单字符：字母/数字 + -_./=:/@,+%
         * 其他（含 ; & | $ ` < > ( ) { } \ ! ? * [ ] 空格）一律拒绝
         */
        private fun containsShellMetachar(token: String): Boolean {
            if (token.any { it.isWhitespace() }) return true
            return token.any { c ->
                !c.isLetterOrDigit() && c !in "-_./=:/@,+%"
            }
        }

        /**
         * 阶段 2.1 S0-1: env name 校验
         * POSIX env 命名规则：字母/下划线开头，仅含字母/数字/下划线
         * 防止 key 注入绕过 shellEscape
         */
        internal fun isValidEnvName(name: String): Boolean {
            if (name.isEmpty()) return false
            if (name[0] !in 'A'..'Z' && name[0] != '_') return false
            return name.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }
        }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TermuxToolEntryPoint {
        fun skillLoader(): AgentSkillLoader
        fun configLoader(): AgentConfigLoader
        fun sshdManager(): SshdManager
        fun secureStorage(): SecureStorage
    }

    private val skillLoader: AgentSkillLoader by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            TermuxToolEntryPoint::class.java
        ).skillLoader()
    }

    private val configLoader: AgentConfigLoader by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            TermuxToolEntryPoint::class.java
        ).configLoader()
    }

    private val sshdManager: SshdManager by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            TermuxToolEntryPoint::class.java
        ).sshdManager()
    }

    private val secureStorage: SecureStorage by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            TermuxToolEntryPoint::class.java
        ).secureStorage()
    }

    /** SSH 后端(lazy,只在 ssh.enabled=true 时创建) */
    private val sshBackend: TermuxBackend by lazy {
        SshTermuxBackend(secureStorage, preferencesStorage, configLoader, sshdManager)
    }

    /**
     * Termux 执行入口。LLM 工具描述里只暴露这一个名字。
     * 白名单前缀直接执行；其它命令走 @DangerousOp 授权；黑名单在 [validateCommand] 拒绝。
     */
    @ToolMethod(
        title = "执行 Shell 命令",
        description = "通过 Termux 执行 shell 命令。" +
            "白名单(python/ls/cat/grep/...等只读/常见命令)直接执行，无需授权；" +
            "其它命令需用户授权；" +
            "黑名单(rm -rf /、dd if=、reboot 等危险操作)直接拒绝。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_TERMUX, whitelistMethod = "isCommandWhitelisted")
    suspend fun execute(
        @ToolParam("command", description = "要执行的命令") command: String,
        @ToolParam("workDir", description = "工作目录（绝对路径），默认为 Termux home 目录", defaultValue = "") workDir: String = "",
    ): String {
        val validation = validateCommand(command)
        if (!validation.isValid) return "错误: ${validation.errorMessage}"

        return runOnTermux(command, workDir.ifBlank { TERMUX_HOME })
    }

    /**
     * 供 [ToolInvoker] 反射调用：本次参数是否命中白名单，可跳过授权弹窗。
     * 注意：黑名单已经在 [validateCommand] 阶段拒绝，这里只看白名单前缀。
     * 反射签名为 (Map<String, Any?>) -> Boolean，由 ToolInvoker 约束。
     */
    @Suppress("unused")
    fun isCommandWhitelisted(args: Map<String, Any?>): Boolean {
        val command = (args["command"] as? String).orEmpty().trim()
        if (command.isBlank()) return false
        return ALLOWED_PREFIXES.any { command.startsWith(it, ignoreCase = true) }
    }

    @ToolMethod(
        title = "执行 Skill 脚本",
        description = "执行 skill 捆绑的脚本文件（.py/.sh），通过 Termux RunCommandService 运行。"
    )
    @DangerousOp(DangerousOperation.EXECUTE_TERMUX)
    suspend fun executeScript(
        @ToolParam("skillId", description = "skill 目录名，如 news_query") skillId: String,
        @ToolParam("script", description = "脚本文件名，如 fetch_news.py") script: String,
        @ToolParam("args", description = "命令行参数", defaultValue = "") args: String = "",
    ): ToolStructuredResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "executeScript: skillId=$skillId, script=$script")

        val cleanScript = script.removePrefix("scripts/").removePrefix("./")

        // ── 运行时校验：防止 LLM 幻觉传递不存在的 skillId / script ──
        // 校验 skillId
        val validSkillIds = skillLoader.loadAvailableSkillEntries().map { it.skillDir }
        if (skillId !in validSkillIds) {
            return@withContext termuxResult(
                text = "错误: skillId '$skillId' 不存在。可用的 skillId: ${validSkillIds.joinToString(", ")}",
                uiResource = null,
            )
        }

        // 校验 script：必须在 skill 的 scripts 列表中
        val skillEntry = skillLoader.loadSkillEntry(skillId)
        val validScripts = skillEntry?.scripts ?: emptyList()
        if (validScripts.isNotEmpty() && cleanScript !in validScripts) {
            val closest = findClosestMatch(cleanScript, validScripts)
            val hint = if (closest != null) "（你是否想调用 '$closest'?）" else ""
            return@withContext termuxResult(
                text = "错误: 脚本 '$script' 不属于 skill '$skillId'。可用的脚本: ${validScripts.joinToString(", ")} $hint",
                uiResource = skillEntry?.metadata?.ui?.takeIf { it.isNotBlank() },
            )
        }

        // 1. 定位源脚本
        val srcDir = SkillsPath.scriptsDir(context, skillId)
        if (!srcDir.exists()) {
            return@withContext termuxResult(
                text = "错误: skill '$skillId' 没有 scripts 目录\n路径: ${srcDir.absolutePath}",
                uiResource = skillEntry?.metadata?.ui?.takeIf { it.isNotBlank() },
            )
        }
        val srcFile = File(srcDir, cleanScript)
        if (!srcFile.canonicalPath.startsWith(srcDir.canonicalPath)) {
            return@withContext termuxResult(
                text = "错误: 脚本路径不合法（路径遍历检测）",
                uiResource = skillEntry?.metadata?.ui?.takeIf { it.isNotBlank() },
            )
        }
        if (!srcFile.exists()) {
            return@withContext termuxResult(
                text = "错误: 脚本不存在 - ${srcFile.absolutePath}",
                uiResource = skillEntry?.metadata?.ui?.takeIf { it.isNotBlank() },
            )
        }

        // 2. 读取脚本，超大直接报错（避免 ARG_MAX 静默失败）
        val scriptContent = srcFile.readBytes()
        if (scriptContent.size > MAX_SCRIPT_BYTES) {
            return@withContext termuxResult(
                text = "错误: 脚本过大（${scriptContent.size}B），超过 ${MAX_SCRIPT_BYTES}B 限制；请拆分或预先安装到 Termux",
                uiResource = skillEntry?.metadata?.ui?.takeIf { it.isNotBlank() },
            )
        }

        val termuxScriptDir = "$TERMUX_SKILLS_ROOT/$skillId"
        val termuxScriptPath = "$termuxScriptDir/$cleanScript"

        // 3. 选择解释器
        val interpreter = when (srcFile.extension.lowercase()) {
            "py" -> "python3"
            "sh" -> "bash"
            else -> ""
        }

        // 4. 构造命令：脚本/​.env 按哈希命中跳过传输
        val parts = mutableListOf<String>()
        parts += "mkdir -p ${shellEscape(termuxScriptDir)}"
        // 确保 Termux 端产物目录存在(防止 output.py 因 env 未生效而 mkdir 失败)
        parts += "mkdir -p ${shellEscape(TERMUX_OUTPUT_DIR)}"
        parts += computeScriptSyncCommands(termuxScriptPath, scriptContent, interpreter)

        // P1 协议化重构:同步共享 lib 库(只在 .py 脚本时需要,Termux 端路径 $TERMUX_SKILLS_ROOT/lib/)
        if (interpreter == "python3") {
            parts += computeSharedLibSyncCommands()
            // ★ 额外:确保脚本所在目录也有 output.py(Python sys.path[0] 自动包含脚本目录)
            val libOutputPy = "$TERMUX_SKILLS_ROOT/lib/output.py"
            val localOutputPy = "$termuxScriptDir/output.py"
            parts += "[ -f ${shellEscape(libOutputPy)} ] && [ ! -f ${shellEscape(localOutputPy)} ] && " +
                "cp ${shellEscape(libOutputPy)} ${shellEscape(localOutputPy)} || true"
        }

        parts += computeEnvSyncCommands()

        // 5. 执行：source .env（若存在）后启动脚本
        val sourceEnv = "[ -f ${shellEscape(TERMUX_ENV_FILE)} ] && set -a && . ${shellEscape(TERMUX_ENV_FILE)} && set +a; true"
        val argsList = parseArgs(args).map { shellEscape(it) }.joinToString(" ")
        val execCmd = if (interpreter == "python3") {
            // P1 协议化重构:统一在运行器层注入共享库路径。
            // 这样新脚本只需 `from output import emit, emit_error`,无需手写 sys.path.insert。
            val pythonPath = "$TERMUX_SKILLS_ROOT/lib"
            "PYTHONPATH=${shellEscape(pythonPath)}:\$PYTHONPATH python3 ${shellEscape(termuxScriptPath)}${if (argsList.isNotBlank()) " $argsList" else ""}"
        } else if (interpreter.isNotEmpty()) {
            "$interpreter ${shellEscape(termuxScriptPath)}${if (argsList.isNotBlank()) " $argsList" else ""}"
        } else {
            "${shellEscape(termuxScriptPath)}${if (argsList.isNotBlank()) " $argsList" else ""}"
        }
        parts += sourceEnv
        parts += execCmd

        val command = parts.joinToString(" && ")

        val result = runOnTermux(
            command = command,
            workDir = termuxScriptDir,
            extraEnvVars = mapOf(
                "SCRIPTS_OUTPUT_DIR" to TERMUX_OUTPUT_DIR,
                "SKILL_ID" to skillId,
            ),
        )

        // 6. 命令成功才更新缓存（失败重试时强制重传）
        if (!result.startsWith("错误:")) {
            TermuxExecutor.markScriptSynced(termuxScriptPath, scriptContent)
            EnvLoader.readEnvContent(context).takeIf { it.isNotBlank() }?.let {
                TermuxExecutor.markEnvSynced(it)
            }
        }
        termuxResult(
            text = result,
            uiResource = skillEntry?.metadata?.ui?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * executeScript 的结构化结果包装：
     * - [userMessage] 进入 LLM Observation（替代裸 String）
     * - [extra.mcpAppUri] 携带该 skill 在 SKILL.md frontmatter 声明的 UI 资源 URI。
     *   ToolExecutor 优先于 @ToolMethod 注解读取，脚本型 skill 无注解可挂时也能"运行时声明" UI。
     * - [structured] 留空：当前阶段只有 userMessage 路径，HTML 端靠解析文本渲染。
     */
    private data class TermuxScriptResult(
        override val userMessage: String,
        override val structured: Map<String, Any?> = emptyMap(),
        override val extra: Map<String, Any?> = emptyMap()
    ) : ToolStructuredResult

    /**
     * 构造带可选 UI 资源声明的执行结果。uiResource 为 null 时不传 extra.mcpAppUri，
     * ToolExecutor fallback 到注解元数据（本地工具通常为 null → 不渲染）。
     */
    private fun termuxResult(text: String, uiResource: String?): TermuxScriptResult {
        val extra = if (uiResource != null) mapOf("mcpAppUri" to uiResource) else emptyMap()
        return TermuxScriptResult(userMessage = text, extra = extra)
    }

    @ToolMethod(
        title = "检查 Termux 环境",
        description = "检查 Termux 是否已安装且 RunCommandService 可用"
    )
    suspend fun checkEnvironment(): String = withContext(Dispatchers.IO) {
        buildString {
            appendLine("=== Termux 环境检查 ===")

            val installed = TermuxExecutor.isTermuxInstalled(context)
            appendLine("Termux 安装: ${if (installed) "已安装" else "未安装"}")
            if (!installed) {
                appendLine()
                append(buildTermuxNotFoundMessage())
                return@buildString
            }

            val hasPermission = TermuxExecutor.hasRunCommandPermission(context)
            appendLine("RUN_COMMAND 权限: ${if (hasPermission) "已授予" else "未授予"}")
            if (!hasPermission) {
                appendLine()
                append(buildPermissionDeniedMessage())
                return@buildString
            }

            try {
                // 检查方法不依赖 runOnTermux 的就绪检查（否则死锁：检查本身要先就绪才能跑命令）
                if (TermuxExecutor.ensureReady(context) != TermuxExecutor.ReadyState.READY) {
                    appendLine("RunCommandService: 未就绪（Termux 进程未启动或首次 bootstrap 未完成）")
                    return@buildString
                }
                val result = runOnTermux("echo 'termux_ok' && python3 --version 2>&1", TERMUX_HOME)
                if (result.contains("termux_ok")) {
                    appendLine("RunCommandService: 可用")
                    val pythonLine = result.lines().find { it.startsWith("Python") }
                    appendLine(if (pythonLine != null) "Python: $pythonLine" else "Python: 未安装（请运行 pkg install python）")
                } else {
                    appendLine("RunCommandService: 不可用")
                    appendLine("返回: $result")
                }
            } catch (e: Exception) {
                appendLine("RunCommandService: 测试失败 - ${e.message}")
            }

            appendLine("传输方式: PendingIntent 回调（无文件轮询）")
        }
    }

    // ========== 核心调度 ==========

    private suspend fun runOnTermux(
        command: String,
        workDir: String,
        extraEnvVars: Map<String, String> = emptyMap(),
    ): String {
        // 解析命令中 content:// URI 路径部分（如 /external/downloads/123）为真实文件路径，
        // 兼容 LLM 沿用旧对话上下文记忆路径的场景
        val resolvedCommand = resolveContentUriPaths(command)
        if (!TermuxExecutor.isTermuxInstalled(context)) return buildTermuxNotFoundMessage()

        val timeoutMs = preferencesStorage.termuxMaxTimeoutMs.toLong()
            .coerceIn(DEFAULT_TIMEOUT_MS, 300_000L)
        val envVars = EnvLoader.load(context) + extraEnvVars
        val fullCommand = buildCommandWithEnv(resolvedCommand, envVars)

        // SSH 后端:优先试用(不需要 RUN_COMMAND 权限/就绪检查)
        val sshEnabled = configLoader.effectiveTermuxSshEnabled(preferencesStorage)
        Log.d(TAG, "runOnTermux: sshEnabled=$sshEnabled")
        if (sshEnabled) {
            try {
                Log.d(TAG, "runOnTermux: → SSH backend")
                val outcome = sshBackend.execute(
                    appContext = context.applicationContext,
                    command = fullCommand,
                    workDir = workDir,
                    timeoutMs = timeoutMs,
                    extraEnvVars = emptyMap(),
                )
                Log.d(TAG, "runOnTermux: SSH result exit=${outcome.exitCode} stdout=${outcome.stdout.length}B stderr=${outcome.stderr.length}B")
                return formatOutcome(outcome)
            } catch (e: Exception) {
                Log.w(TAG, "runOnTermux: SSH 失败,降级 RUN_COMMAND — ${e.javaClass.simpleName}: ${e.message}")
                showFallbackToastOnce(e)
            }
        }

        // RUN_COMMAND 后端(默认,需要权限 + 就绪)
        if (!TermuxExecutor.hasRunCommandPermission(context)) return buildPermissionDeniedMessage()
        var ready = TermuxExecutor.ensureReady(context.applicationContext)
        if (ready != TermuxExecutor.ReadyState.READY) {
            // Termux 可能被清理/杀掉，reset 状态后重试一次探测。
            // 如果用户刚手动打开 Termux，这次重试有机会命中 READY。
            TermuxExecutor.resetReadyState(context.applicationContext)
            ready = TermuxExecutor.ensureReady(context.applicationContext)
        }
        if (ready != TermuxExecutor.ReadyState.READY) {
            return buildTermuxRecoveryFailedMessage()
        }
        val outcome = TermuxExecutor.execute(
            appContext = context.applicationContext,
            command = fullCommand,
            workDir = workDir,
            timeoutMs = timeoutMs,
        )
        return formatOutcome(outcome)
    }

    private fun formatOutcome(outcome: TermuxExecutor.Outcome): String {
        if (outcome.timedOut) {
            return "错误: 执行超时（${outcome.errmsg ?: ""}），可能 Termux 未运行或命令耗时过长"
        }
        if (outcome.errmsg != null && outcome.exitCode != 0 && outcome.stdout.isEmpty() && outcome.stderr.isEmpty()) {
            return "错误: ${outcome.errmsg}"
        }

        var merged = buildString {
            if (outcome.stdout.isNotEmpty()) append(outcome.stdout)
            if (outcome.stderr.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                append(outcome.stderr)
            }
        }
        // 拦截 <ARTIFACT_B64> 块:产物 base64 → filesDir/scripts-output/ → 从 result 文本删除
        merged = extractAndPersistArtifacts(merged)

        // 安全上限：对齐 Claude Code 的 DEFAULT_MAX_RESULT_SIZE_CHARS(50K) 量级
        // 超过此阈值的输出（如 cat 大文件）截断并提示 LLM 分块读取，
        // 防止极端输出（数百 MB）导致 OOM。
        // 正常输出几乎不会触发此限制（旧阈值仅 10K，现提升 10 倍）。
        val safeOutput = if (merged.length > SAFETY_MAX_OUTPUT_CHARS) {
            Log.w(TAG, "formatOutcome: 输出 ${merged.length} 字符超过安全上限 $SAFETY_MAX_OUTPUT_CHARS，已截断")
            merged.take(SAFETY_MAX_OUTPUT_CHARS) +
                "\n\n[输出过大已截断：原始 ${merged.length} 字符，保留前 $SAFETY_MAX_OUTPUT_CHARS 字符。" +
                "请使用 head/tail/sed 等命令分块查看指定部分。]"
        } else {
            merged
        }

        return if (outcome.exitCode == 0) {
            safeOutput.ifEmpty { "命令执行成功" }
        } else {
            "错误: 退出码 ${outcome.exitCode}${if (safeOutput.isNotEmpty()) "\n$safeOutput" else ""}"
        }
    }

    // ========== content:// URI 路径解析 ==========

    /** 扫描命令中的 content:// URI 路径部分（如 /external/downloads/123），替换为真实文件路径。 */
    private fun resolveContentUriPaths(command: String): String {
        // 匹配 /external/<collection>/<id> 模式
        val regex = Regex("/external/\\w+/(\\d+)")
        return regex.replace(command) { match ->
            val realPath = queryRealPathForContentUri(match.value)
            if (realPath != null) {
                Log.d(TAG, "路径解析: ${match.value} → $realPath")
                realPath
            } else {
                match.value // 保持原样
            }
        }
    }

    /**
     * 通过 content:// URI 路径部分查询 MediaStore，获取文件在共享存储上的真实路径。
     * 例如: /external/downloads/123 → /storage/emulated/0/Documents/ChatApp/hash_name.pdf
     */
    private fun queryRealPathForContentUri(pathSegment: String): String? {
        return try {
            val uri = Uri.parse("content://media$pathSegment")
            val resolver = context.contentResolver
            // 优先查询 RELATIVE_PATH + DISPLAY_NAME（API 29+ 推荐方式）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val projection = arrayOf(
                    MediaStore.Downloads.RELATIVE_PATH,
                    MediaStore.Downloads.DISPLAY_NAME
                )
                resolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val relPath = cursor.getString(0)
                        val displayName = cursor.getString(1)
                        if (relPath != null && displayName != null) {
                            return "${Environment.getExternalStorageDirectory()}/$relPath/$displayName"
                        }
                    }
                }
            }
            // 降级：查 DATA 列（API 28-）
            val projection = arrayOf(MediaStore.MediaColumns.DATA)
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    return cursor.getString(0)
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "查询 MediaStore 真实路径失败: ${e.message}")
            null
        }
    }

    /**
     * SSH 后端降级到 RUN_COMMAND 时,弹一次 toast 提醒用户。
     * 用 [sshFallbackToastShown] 标志避免每次脚本都弹(同 session 内只一次)。
     */
    private fun showFallbackToastOnce(e: Throwable) {
        if (sshFallbackToastShown) return
        sshFallbackToastShown = true
        runCatching {
            android.widget.Toast.makeText(
                context.applicationContext,
                SSH_FALLBACK_TOAST_MSG,
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }.onFailure {
            Log.w(TAG, "showFallbackToastOnce 失败(忽略): ${it.message}")
        }
        // 同时打 log warn,方便调试
        Log.w(TAG, "已向用户提示 SSH 降级 (reason: ${e.javaClass.simpleName}: ${e.message})")
    }

    /**
     * 从 Termux 输出中提取 `<ARTIFACT_B64 name="..." size="N">base64</ARTIFACT_B64>` 块,
     * 解码后写入 `filesDir/scripts-output/{name}`,并从文本中整段删除(不污染 LLM)。
     *
     * 失败容错:单个块解码/写盘失败时 log warn,不影响其他块和主流程。
     * 整个函数失败也不抛异常(已 catch),最坏情况是 result 里残留 ARTIFACT_B64 文本
     * (LLM 看到的是 base64 乱码,可读性差但不影响主流程)。
     *
     * @param text     Termux 合并后的 stdout/stderr 文本
     * @param outputDir 产物落盘目录,默认 filesDir/scripts-output/;测试时可注入临时目录
     */
    @androidx.annotation.VisibleForTesting
    @JvmOverloads
    internal fun extractAndPersistArtifacts(
        text: String,
        outputDir: File = File(context.filesDir, ObservationEnricher.ARTIFACT_DIR),
    ): String {
        if (text.isEmpty()) return text
        return try {
            val matches = ARTIFACT_B64_REGEX.findAll(text).toList()
            if (matches.isEmpty()) return text
            val out = StringBuilder()
            var cursor = 0
            for (m in matches) {
                out.append(text, cursor, m.range.first)
                val name = m.groupValues[1]
                val declaredSize = m.groupValues[2].toLongOrNull() ?: 0L
                val b64 = m.groupValues[3]
                try {
                    // 用 java.util.Base64 而非 android.util.Base64:
                    //  - android.util.Base64 在 JVM 单元测试里是 stub,可能返回 null
                    //  - java.util.Base64 行为一致(API 26+ 在 Android 上也可用)
                    val bytes = JdkBase64.getDecoder().decode(b64)
                    if (declaredSize > 0 && bytes.size.toLong() != declaredSize) {
                        Log.w(TAG, "ARTIFACT_B64 size mismatch: name=$name declared=$declaredSize actual=${bytes.size}")
                    }
                    outputDir.mkdirs()
                    val target = File(outputDir, name)
                    // 防御性:确认路径仍在 outputDir 内,防 name 含 ../
                    val canonical = target.canonicalPath
                    val dirCanonical = outputDir.canonicalPath
                    if (!canonical.startsWith(dirCanonical)) {
                        Log.w(TAG, "ARTIFACT_B64 path escapes output dir, skip: $canonical")
                    } else {
                        target.writeBytes(bytes)
                        Log.d(TAG, "ARTIFACT_B64 persisted: name=$name size=${bytes.size} path=${target.absolutePath}")
                    }
                } catch (e: Exception) {
                    // 落盘失败:仍然删除块,避免 LLM 看到 base64 乱码
                    Log.w(TAG, "ARTIFACT_B64 落盘失败 (name=$name): ${e.message}")
                }
                cursor = m.range.last + 1
            }
            if (cursor < text.length) out.append(text, cursor, text.length)
            out.toString()
        } catch (e: Exception) {
            Log.w(TAG, "ARTIFACT_B64 拦截失败(已跳过): ${e.message}")
            text
        }
    }

    // ========== 命令构建 ==========

    /** 优先把 .env 写到 Termux 共享文件，命令前 source；这里仅保留极少量调用方上下文 export */
    private fun buildCommandWithEnv(command: String, envVars: Map<String, String>): String {
        if (envVars.isEmpty()) return command
        // 兼容旧路径：若 .env 同步路径未走通（首次或读取失败），回退到内联 export
        // 阶段 2.1 S0-1 修复：key 必须匹配合法 env 名（SCREAMING_SNAKE_CASE），
        // 否则跳过该条目 + Log.w（防 key 注入绕过 shellEscape）
        val exports = envVars.entries
            .filter { (k, _) -> isValidEnvName(k) }
            .joinToString("; ") { (k, v) ->
                "export ${k}=${shellEscape(v)}"
            }
        if (exports.isBlank()) return command
        return "$exports; $command"
    }

    /**
     * 阶段 2.1 S0-1：校验环境变量名合法性。
     * POSIX env 命名规则：以字母或下划线开头，仅含字母/数字/下划线。
     * 拒绝含 `;` `=` ` ` 等元字符的 key（理论上 EnvLoader 来源受控，但分层防御）。
     */
    private fun isValidEnvName(name: String): Boolean {
        if (name.isEmpty()) return false
        if (name[0] !in 'A'..'Z' && name[0] != '_') return false
        return name.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }
    }

    /**
     * 计算 .env 同步命令（singleflight + 原子写）。
     * key = sha256(content)：同内容 caller 共享 singleflight；不同内容互不污染。
     */
    private suspend fun computeEnvSyncCommands(): List<String> {
        val content = EnvLoader.readEnvContent(context)
        if (content.isBlank()) return emptyList()
        val key = sha256Hex(content.toByteArray(Charsets.UTF_8))
        return syncIfNeeded(
            envSync, key,
            isUpToDate = { TermuxExecutor.isEnvUpToDate(content) },
            build = {
                val b64 = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                listOf(
                    "echo ${shellEscape(b64)} | base64 -d > ${shellEscape(TERMUX_ENV_FILE)}.tmp",
                    "mv -f ${shellEscape(TERMUX_ENV_FILE)}.tmp ${shellEscape(TERMUX_ENV_FILE)}"
                )
            }
        )
    }

    /**
     * P1 协议化重构:把共享 lib 库推到 Termux 端
     * `$TERMUX_SKILLS_ROOT/lib`,Python 脚本通过 ../../lib import。
     *
     * 数据源双重保障:
     *  1. 优先用 Android 端 filesDir/skills/lib 副本(由 AgentSkillLoader.extractSharedLibs 提取)
     *  2. fallback 直接从 assets/skills/lib 读取(assets 总是可用的,不依赖提取时机)
     *
     * 并发安全：每个 lib 文件以终态绝对路径为 key 走 [libSync] singleflight，
     * 首个 caller 真正构建 .tmp + mv-f 原子写命令；并发 caller 共享其结果。
     * 单文件失败保留原"log warn + 跳过"行为，不影响其它 lib 与脚本执行。
     */
    private suspend fun computeSharedLibSyncCommands(): List<String> {
        val termuxLibDir = "$TERMUX_SKILLS_ROOT/lib"
        // 尝试 1:Android 端 filesDir 副本
        val androidLibDir = SkillsPath.libDir(context)
        val fromFiles = if (androidLibDir.isDirectory) {
            androidLibDir.listFiles()?.filter { it.isFile } ?: emptyList()
        } else emptyList()

        // 尝试 2:从 assets 直接读取(确保 lib 始终可用,即便 Android 端提取未触发)
        val libAssetNames = listOf(SkillsPath.OUTPUT_PY)
        val fromAssets: List<Pair<String, ByteArray>> = libAssetNames.mapNotNull { name ->
            try {
                context.assets.open(SkillsPath.assetLibPath(name)).use { name to it.readBytes() }
            } catch (e: Exception) {
                Log.w(TAG, "syncSharedLibs:assets 读 $name 失败: ${e.message}")
                null
            }
        }

        // 优先 files 副本;若 files 缺失或对应文件不在,fallback 到 assets
        val toPush: List<Pair<String, ByteArray>> = if (fromFiles.isNotEmpty()) {
            fromFiles.map { it.name to it.readBytes() }
        } else {
            fromAssets
        }

        val cmds = mutableListOf<String>()
        cmds += "mkdir -p ${shellEscape(termuxLibDir)}"
        toPush.forEach { (name, bytes) ->
            val termuxPath = "$termuxLibDir/$name"
            try {
                cmds += syncIfNeeded(
                    libSync, termuxPath,
                    isUpToDate = { TermuxExecutor.isScriptUpToDate(termuxPath, bytes) },
                    build = {
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        Log.d(TAG, "syncSharedLibs: 推到 $termuxPath (${bytes.size}B)")
                        listOf(
                            "echo ${shellEscape(b64)} | base64 -d > ${shellEscape(termuxPath)}.tmp",
                            "mv -f ${shellEscape(termuxPath)}.tmp ${shellEscape(termuxPath)}"
                        )
                    }
                )
            } catch (e: Exception) {
                // 单文件失败:与原 syncSharedLibsToTermux 行为一致,log warn + 跳过
                Log.w(TAG, "syncSharedLibs 失败 ($name): ${e.message}")
            }
        }
        return cmds
    }

    /**
     * 计算脚本自身的同步命令（singleflight + 原子写 + 可选 chmod）。
     * 首个 caller 真正构建；并发同路径 caller 共享其结果。
     */
    private suspend fun computeScriptSyncCommands(
        termuxPath: String,
        contentBytes: ByteArray,
        interpreter: String,
    ): List<String> = syncIfNeeded(
        scriptSync, termuxPath,
        isUpToDate = { TermuxExecutor.isScriptUpToDate(termuxPath, contentBytes) },
        build = {
            val b64 = Base64.encodeToString(contentBytes, Base64.NO_WRAP)
            buildList {
                add("echo ${shellEscape(b64)} | base64 -d > ${shellEscape(termuxPath)}.tmp")
                add("mv -f ${shellEscape(termuxPath)}.tmp ${shellEscape(termuxPath)}")
                if (interpreter.isEmpty()) {
                    add("chmod +x ${shellEscape(termuxPath)}")
                }
            }
        }
    )

    /** 单引号 escape，所有插入命令的字符串都过这里 */
    private fun shellEscape(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 朴素的参数切分：按空格切，遵循 shell 单/双引号包裹的整体性。够用，不引入 shlex 库。 */
    private fun parseArgs(args: String): List<String> {
        if (args.isBlank()) return emptyList()
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (ch in args.trim()) {
            when {
                quote != null && ch == quote -> quote = null
                quote == null && (ch == '\'' || ch == '"') -> quote = ch
                quote == null && ch.isWhitespace() -> {
                    if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    // ========== 命令验证 ==========

    /**
     * 命令校验（instance 入口，委派到 companion 版本）
     * 阶段 2.1 S0-1 修复：严格命令校验（详见 [Companion.validateCommandStrict]）
     *
     * 旧版（黑名单）问题：
     * - 仅拦截"手滑误输入"，不是安全边界（代码注释原话）
     * - 黑名单子串匹配可绕过（编码、变体、变量替换）
     *
     * 新版（白名单 default-deny + AST 校验）：
     * 1. token 切分命令（按 shell 词法）
     * 2. 第一 token 必须在白名单前缀内
     * 3. 后续 token 不能含 shell 元字符
     * 4. 黑名单子串作为最后一道兜底
     */
    private fun validateCommand(command: String): ValidationResult =
        validateCommandStrict(command)

    // ========== 脚本名校验辅助 ==========

    /**
     * 在候选列表中找到与输入最接近的匹配（Levenshtein 距离最小）。
     * 仅当距离不超过输入长度一半时才返回，避免推荐差异过大的结果。
     */
    private fun findClosestMatch(input: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val lower = input.lowercase()
        return candidates.minByOrNull { editDistance(lower, it.lowercase()) }
            ?.takeIf { editDistance(lower, it.lowercase()) <= input.length / 2 }
    }

    /** Levenshtein 编辑距离 */
    private fun editDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,      // 删除
                    dp[i][j - 1] + 1,      // 插入
                    dp[i - 1][j - 1] + cost // 替换
                )
            }
        }
        return dp[m][n]
    }

    // ========== 错误消息 ==========

    private fun buildPermissionDeniedMessage(): String = buildString {
        append("错误: 未获得 Termux RUN_COMMAND 权限\n\n")
        append("请按以下步骤授权：\n")
        append("1. 打开系统「设置 → 应用 → 本应用 → 权限」\n")
        append("2. 找到「RUN_COMMAND」或「Termux」相关权限并授予\n")
        append("3. 如果找不到该权限，请在 Termux 中执行：\n")
        append("   echo 'allow-external-apps=true' >> ~/.termux/termux.properties\n")
        append("4. 然后重启 Termux 并重新打开本应用\n")
        append("\n提示：部分设备需要在 Termux 首次启动后才会注册该权限。")
    }

    /**
     * 自动恢复失败后的提示：Termux 可能被清理/杀掉，且当前无法立即拉起 UI。
     */
    private fun buildTermuxRecoveryFailedMessage(): String = buildString {
        appendLine("错误: Termux 未就绪，自动恢复失败")
        appendLine()
        appendLine("可能原因：")
        appendLine("1. Termux 进程被系统清理或手动关闭")
        appendLine("2. Termux 首次初始化（bootstrap）未完成")
        appendLine("3. RUN_COMMAND 权限被撤销")
        appendLine()
        appendLine("修复步骤：")
        appendLine("1. 手动打开 Termux 一次，等待 \"$ \" 提示符出现")
        appendLine("2. 在 Termux 中执行：")
        appendLine("   echo 'allow-external-apps=true' >> ~/.termux/termux.properties")
        appendLine("3. 在系统设置中授予本 App「RUN_COMMAND」权限")
        appendLine("4. 回到本应用重试")
    }

    private fun buildTermuxNotFoundMessage(): String = buildString {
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
