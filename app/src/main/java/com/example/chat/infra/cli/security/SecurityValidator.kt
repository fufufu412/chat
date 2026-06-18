package com.example.chat.infra.cli.security

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.util.Patterns
import com.example.chat.infra.cli.anno.DangerousOperation
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern
import androidx.core.net.toUri

/**
 * MCP安全验证器
 * 用于验证Android工具调用的安全性
 *
 * 安全增强：
 * - URL双重解析防护
 * - 动态+静态包名检测
 * - Content URI解码验证
 * - Intent Extras安全检查
 * - 规范化输出
 */
object SecurityValidator {

    // ========== URL Scheme 白名单 ==========
    private val ALLOWED_URL_SCHEMES = setOf(
        "https", "http"
    )

    // 危险的URL scheme（禁止使用）
    private val BLOCKED_URL_SCHEMES = setOf(
        "tel",      // 拨打电话
        "sms",      // 发送短信
        "smsto",    // 发送短信
        "mailto",   // 发送邮件
        "geo",      // 地理位置
        "market",   // 应用市场
        "intent",   // Intent URI
        "app",      // App链接
        "file",     // 本地文件
        "content"   // Content Provider
    )

    // ========== Intent Action 黑名单 ==========
    private val BLOCKED_INTENT_ACTIONS = setOf(
        "android.intent.action.CALL",           // 直接拨打电话
        "android.intent.action.CALL_BUTTON",    // 拨打电话按钮
        "android.intent.action.DIAL",           // 拨号
        "android.intent.action.SEND",           // 发送数据
        "android.intent.action.SENDTO",         // 发送到
        "android.settings.APPLICATION_DETAILS_SETTINGS"  // 应用详情（需要特殊处理）
    )

    // ========== 危险的 Intent Extra Keys ==========
    private val DANGEROUS_EXTRA_KEYS = setOf(
        "android.intent.extra.STREAM",          // 数据流
        "android.intent.extra.EMAIL",           // 邮件地址
        "android.intent.extra.CC",              // 抄送
        "android.intent.extra.BCC",             // 密送
        "android.intent.extra.SUBJECT",         // 主题
        "android.intent.extra.TEXT",            // 文本内容
        "sms_body",                             // 短信内容
        "exit_on_sent"                          // 发送后退出
    )

    // ========== Android包名格式 ==========
    private val PACKAGE_NAME_PATTERN = Pattern.compile(
        "^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$",
        Pattern.CASE_INSENSITIVE
    )

    // 已知的高风险包名模式
    private val SUSPICIOUS_PACKAGE_PATTERNS = listOf(
        Pattern.compile(".*system.*", Pattern.CASE_INSENSITIVE),
        Pattern.compile(".*root.*", Pattern.CASE_INSENSITIVE),
        Pattern.compile(".*admin.*", Pattern.CASE_INSENSITIVE),
        Pattern.compile(".*settings.*secure.*", Pattern.CASE_INSENSITIVE),
        Pattern.compile(".*permission.*", Pattern.CASE_INSENSITIVE),
        Pattern.compile(".*security.*", Pattern.CASE_INSENSITIVE)
    )

    // 系统关键包名黑名单（静态）
    private val CRITICAL_PACKAGES = setOf(
        "com.android.systemui",
        "com.android.launcher",
        "com.android.launcher3",
        "com.android.phone",
        "com.android.contacts",
        "com.android.providers.telephony",
        "com.android.providers.settings",
        "com.android.settings",
        "android",
        "com.android.server",
        "com.android.keychain",
        "com.android.certinstaller",
        "com.android.packageinstaller"
    )

    // 允许访问的 Content URI Authority 白名单
    private val ALLOWED_CONTENT_AUTHORITIES = setOf(
        "media",        // 媒体存储
        "downloads",    // 下载管理
        "external"      // 外部存储
    )

    // ========== 验证结果（增强版） ==========
    data class ValidationResult(
        val isValid: Boolean,
        val sanitizedData: String? = null,  // 规范化后的安全数据
        val errorMessage: String? = null,
        val warningMessage: String? = null
    )

    // ========== 包名验证 ==========

    /**
     * 验证包名格式是否合法
     */
    fun validatePackageName(packageName: String): ValidationResult {
        if (packageName.isBlank()) {
            return ValidationResult(false, errorMessage = "包名不能为空")
        }

        if (packageName.length !in 3..128) {
            return ValidationResult(false, errorMessage = "包名长度必须在3-128个字符之间")
        }

        if (!PACKAGE_NAME_PATTERN.matcher(packageName).matches()) {
            return ValidationResult(
                false,
                errorMessage = "包名格式不合法：必须以字母开头，只能包含字母、数字和下划线，格式如 com.example.app"
            )
        }

        // 检查可疑包名模式
        for (pattern in SUSPICIOUS_PACKAGE_PATTERNS) {
            if (pattern.matcher(packageName).matches()) {
                return ValidationResult(
                    true,
                    sanitizedData = packageName,
                    warningMessage = "警告：包名包含可疑模式"
                )
            }
        }

        return ValidationResult(true, sanitizedData = packageName)
    }

    /**
     * 检查是否是系统关键包名（静态黑名单）
     */
    fun isSystemCriticalPackage(packageName: String): Boolean {
        return packageName in CRITICAL_PACKAGES
    }

    /**
     * 综合检查包名是否被禁止操作（静态+动态）
     * @param context Context
     * @param packageName 要检查的包名
     * @return true 表示被禁止操作
     */
    fun isForbiddenPackage(context: Context, packageName: String): Boolean {
        // 1. 静态黑名单检查
        if (isSystemCriticalPackage(packageName)) {
            return true
        }

        // 2. 动态检查：禁止操作所有系统应用
        return try {
            val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
            (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        } catch (e: Exception) {
            // 包不存在，不禁止
            false
        }
    }

    /**
     * 检查包名是否为用户安装的应用
     */
    fun isUserInstalledApp(context: Context, packageName: String): Boolean {
        return !isForbiddenPackage(context, packageName)
    }

    // ========== URL 验证 ==========

    /**
     * 验证URL是否安全
     * 增强版：防止双重解析攻击，返回规范化URL
     */
    fun validateUrl(url: String): ValidationResult {
        if (url.isBlank()) {
            return ValidationResult(false, errorMessage = "URL不能为空")
        }

        return try {
            val uri = url.toUri()
            val scheme = uri.scheme?.lowercase()?.trim() ?: return ValidationResult(
                false,
                errorMessage = "URL缺少scheme"
            )

            // 检查是否是危险的scheme
            if (scheme in BLOCKED_URL_SCHEMES) {
                return ValidationResult(
                    false,
                    errorMessage = "禁止使用危险的URL scheme: $scheme"
                )
            }

            // 检查是否是不允许的scheme
            if (scheme !in ALLOWED_URL_SCHEMES) {
                return ValidationResult(
                    false,
                    errorMessage = "URL scheme不在白名单中: $scheme"
                )
            }

            // 对于http/https，进行严格验证
            if (scheme == "http" || scheme == "https") {
                val host = uri.host
                if (host.isNullOrBlank()) {
                    return ValidationResult(false, errorMessage = "URL缺少有效的主机名")
                }

                // 检查域名格式
                if (!Patterns.DOMAIN_NAME.matcher(host).matches()) {
                    return ValidationResult(false, errorMessage = "URL域名格式不合法")
                }

                // 构建规范化的URL，防止双重解析攻击
                val sanitizedUrl = buildNormalizedUrl(uri)

                // 警告：非HTTPS的URL
                if (scheme == "http") {
                    return ValidationResult(
                        true,
                        sanitizedData = sanitizedUrl,
                        warningMessage = "警告：HTTP协议不安全，建议使用HTTPS"
                    )
                }

                return ValidationResult(true, sanitizedData = sanitizedUrl)
            }

            ValidationResult(true, sanitizedData = uri.toString())
        } catch (e: Exception) {
            ValidationResult(false, errorMessage = "URL格式错误: ${e.message}")
        }
    }

    /**
     * 构建规范化的URL字符串
     * 防止双重解析攻击
     */
    private fun buildNormalizedUrl(uri: Uri): String {
        val builder = StringBuilder()
        builder.append(uri.scheme?.lowercase() ?: "https")
        builder.append("://")
        builder.append(uri.host ?: "")

        // 端口（非默认端口才添加）
        val port = uri.port
        if (port > 0 && port != 80 && port != 443) {
            builder.append(":$port")
        }

        // 路径
        val path = uri.encodedPath
        if (!path.isNullOrBlank()) {
            builder.append(path)
        }

        // 查询参数（重新编码）
        val query = uri.encodedQuery
        if (!query.isNullOrBlank()) {
            builder.append("?")
            builder.append(query)
        }

        // Fragment
        val fragment = uri.encodedFragment
        if (!fragment.isNullOrBlank()) {
            builder.append("#")
            builder.append(fragment)
        }

        return builder.toString()
    }

    // ========== Intent 验证 ==========

    /**
     * 验证Intent是否安全
     * 增强版：检查Extras、强制显式指定目标
     */
    fun validateIntent(intent: Intent): ValidationResult {
        return validateIntentWithContext(intent, null)
    }

    /**
     * 验证Intent是否安全（带Context，可进行更严格的检查）
     */
    fun validateIntentWithContext(intent: Intent, context: Context?): ValidationResult {
        if (intent.action.isNullOrEmpty() && intent.component == null && intent.data == null) {
            return ValidationResult(false, errorMessage = "Intent缺少有效的目标")
        }

        val action = intent.action

        // 检查是否使用了被禁止的Action
        if (action != null && action in BLOCKED_INTENT_ACTIONS) {
            return ValidationResult(
                false,
                errorMessage = "禁止使用危险的Intent Action: $action"
            )
        }

        // 检查Intent的Data
        val data = intent.data
        if (data != null) {
            val scheme = data.scheme?.lowercase()

            // 如果是tel: scheme
            if (scheme == "tel") {
                return ValidationResult(false, errorMessage = "禁止直接拨打电话，请使用拨号界面")
            }

            // 如果是sms: scheme
            if (scheme == "sms" || scheme == "smsto") {
                return ValidationResult(false, errorMessage = "禁止直接发送短信")
            }

            // 如果是mailto: scheme
            if (scheme == "mailto") {
                val path = data.path
                if (!path.isNullOrBlank() && !isValidEmailAddress(path)) {
                    return ValidationResult(false, errorMessage = "邮件地址格式不合法")
                }
            }

            // 验证URL类型的Data
            if (scheme == "http" || scheme == "https") {
                val urlValidation = validateUrl(data.toString())
                if (!urlValidation.isValid) {
                    return urlValidation
                }
            }
        }

        // 安全增强：检查Intent Extras
        val extrasValidation = validateIntentExtras(intent.extras)
        if (!extrasValidation.isValid) {
            return extrasValidation
        }

        // 安全增强：强制显式指定目标包名，防止Intent劫持
        val targetPackage = intent.`package`
        val targetComponent = intent.component

        if (targetPackage == null && targetComponent == null) {
            // 如果有Context，尝试解析隐式Intent的目标
            if (context != null && action != null) {
                val resolveInfo = context.packageManager.resolveActivity(intent, 0)
                if (resolveInfo != null) {
                    // 隐式Intent可以解析到目标，发出警告
                    return ValidationResult(
                        true,
                        warningMessage = "警告：隐式Intent可能被劫持，目标: ${resolveInfo.activityInfo.packageName}"
                    )
                }
            }
            return ValidationResult(
                false,
                errorMessage = "必须显式指定目标包名或组件，防止Intent劫持"
            )
        }

        // 如果指定了目标包名，验证其安全性
        if (targetPackage != null) {
            val packageValidation = validatePackageName(targetPackage)
            if (!packageValidation.isValid) {
                return ValidationResult(
                    false,
                    errorMessage = "目标包名不合法: ${packageValidation.errorMessage}"
                )
            }
        }

        // 检查是否有危险标志
        val dangerousFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if ((intent.flags and dangerousFlags) != 0) {
            return ValidationResult(
                true,
                warningMessage = "警告：Intent包含URI权限授予标志"
            )
        }

        return ValidationResult(true)
    }

    /**
     * 验证Intent Extras是否安全
     */
    private fun validateIntentExtras(extras: Bundle?): ValidationResult {
        if (extras == null || extras.isEmpty) {
            return ValidationResult(true)
        }

        // 检查是否包含危险的Extra Keys
        for (key in extras.keySet()) {
            if (key in DANGEROUS_EXTRA_KEYS) {
                return ValidationResult(
                    true,
                    warningMessage = "警告：Intent包含敏感Extra: $key"
                )
            }
        }

        return ValidationResult(true)
    }

    // ========== Content URI 验证 ==========

    /**
     * 验证内容URI是否安全
     * 增强版：URL解码后验证、检查authority
     */
    fun validateContentUri(uriString: String): ValidationResult {
        if (uriString.isBlank()) {
            return ValidationResult(false, errorMessage = "URI不能为空")
        }

        return try {
            // 先进行URL解码，防止编码绕过
            val decodedUri = URLDecoder.decode(uriString, StandardCharsets.UTF_8.name())

            // 检查解码后的字符串是否包含可疑内容
            val suspiciousDecodedPatterns = listOf(
                "../",           // 路径遍历
                "..\\",          // Windows路径遍历
                "/system/",
                "/data/",
                "/proc/",
                "/dev/",
                "/cache/",
                "file://",
                "content://media/external/file"  // 外部文件访问
            )

            for (pattern in suspiciousDecodedPatterns) {
                if (decodedUri.contains(pattern, ignoreCase = true)) {
                    return ValidationResult(
                        false,
                        errorMessage = "URI包含禁止访问的路径"
                    )
                }
            }

            val uri = decodedUri.toUri()
            val scheme = uri.scheme?.lowercase()

            // 只允许content:// scheme
            if (scheme != "content") {
                return ValidationResult(
                    false,
                    errorMessage = "只允许使用content:// scheme访问本地内容"
                )
            }

            // 检查authority是否在白名单中
            val authority = uri.authority?.lowercase()
            if (authority != null && authority !in ALLOWED_CONTENT_AUTHORITIES) {
                // 非白名单authority，发出警告
                return ValidationResult(
                    true,
                    sanitizedData = uri.toString(),
                    warningMessage = "警告：访问非标准Content Provider: $authority"
                )
            }

            // 再次检查路径（解码后）
            val path = uri.path
            if (path != null) {
                val suspiciousPatterns = listOf(
                    "/../",
                    "/system/",
                    "/data/",
                    "/proc/",
                    "/dev/"
                )

                for (pattern in suspiciousPatterns) {
                    if (path.contains(pattern)) {
                        return ValidationResult(
                            false,
                            errorMessage = "URI路径包含禁止访问的内容"
                        )
                    }
                }
            }

            ValidationResult(true, sanitizedData = uri.toString())
        } catch (e: Exception) {
            ValidationResult(false, errorMessage = "URI格式错误: ${e.message}")
        }
    }

    // ========== 综合验证 ==========

    /**
     * 验证邮箱地址格式
     */
    private fun isValidEmailAddress(email: String): Boolean {
        return Patterns.EMAIL_ADDRESS.matcher(email).matches()
    }

    /**
     * 综合验证工具调用参数
     * @param context Context（可选，用于动态检查）
     * @param toolName 工具名称
     * @param args 参数Map
     * @return 验证结果
     */
    fun validateToolArguments(
        toolName: String,
        args: Map<String, Any?>,
        context: Context? = null
    ): ValidationResult {
        return when (toolName) {
            "launchApp", "openAppSettings", "getAppInfo", "uninstallApp", "getAppPermissions" -> {
                val packageName = args["packageName"] as? String
                if (packageName.isNullOrBlank()) {
                    ValidationResult(false, errorMessage = "缺少必需参数: packageName")
                } else {
                    val validation = validatePackageName(packageName)
                    if (!validation.isValid) {
                        validation
                    } else if (context != null && isForbiddenPackage(context, packageName)) {
                        ValidationResult(
                            false,
                            errorMessage = "禁止操作系统应用: $packageName"
                        )
                    } else {
                        validation
                    }
                }
            }

            "getInstalledApps", "getUserInstalledApps" -> {
                ValidationResult(true)
            }

            else -> ValidationResult(true)
        }
    }

    // ========== Shell 命令验证 ==========

    // 基础黑名单：始终禁止的危险命令
    private val BASE_BLOCKED_COMMANDS = listOf(
        "rm -rf",
        "rm -r /",
        "format",
        "mkfs",
        "dd if=",
        "reboot",
        "shutdown",
        "> /dev",
        "chmod 777 /"
    )

    // 安全白名单：允许执行的命令前缀
    private val ALLOWED_PREFIXES = listOf(
        "input ",           // 输入操作
        "am ",              // Activity Manager
        "pm ",              // Package Manager
        "wm ",              // Window Manager
        "screencap ",       // 截图
        "monkey ",          // 启动应用
        "dumpsys ",         // 系统信息
        "getprop ",         // 系统属性
        "settings ",        // 系统设置
        "content ",         // Content Provider
        "cmd ",             // 通用命令
        "ls ",              // 文件列表
        "cat ",             // 读文件
        "echo "             // 输出
    )

    /**
     * 验证 Shell 命令是否安全
     * @return ValidationResult:
     *   - isValid=false: 黑名单命中，禁止执行
     *   - isValid=true, warningMessage=null: 白名单命中，可直接执行
     *   - isValid=true, warningMessage!=null: 需要用户授权
     */
    @Deprecated(
        message = "前缀+黑名单子串实现易被 ; & | \$() 等元字符绕过，且整段会被送入 sh -c。" +
                "请改用 com.example.chat.infra.cli.shell.ShellPolicy（程序+子命令枚举 + argv 直传）。",
        replaceWith = ReplaceWith(
            "ShellPolicy.decide(ShellCommand(argv))",
            "com.example.chat.infra.cli.shell.ShellPolicy",
            "com.example.chat.infra.cli.shell.ShellCommand"
        )
    )
    fun validateShellCommand(command: String): ValidationResult {
        if (command.isBlank()) {
            return ValidationResult(false, errorMessage = "Shell 命令不能为空")
        }

        val trimmed = command.trim()

        // 黑名单检查
        for (blocked in BASE_BLOCKED_COMMANDS) {
            if (trimmed.contains(blocked, ignoreCase = true)) {
                return ValidationResult(
                    false,
                    errorMessage = "Shell 命令被禁止：包含危险操作 [$blocked]"
                )
            }
        }

        // 白名单检查
        for (prefix in ALLOWED_PREFIXES) {
            if (trimmed.startsWith(prefix, ignoreCase = true)) {
                return ValidationResult(true, sanitizedData = trimmed)
            }
        }

        // 非白名单命令，需要用户授权
        return ValidationResult(
            true,
            sanitizedData = trimmed,
            warningMessage = "该命令不在安全白名单中，需要用户授权后执行"
        )
    }

    /**
     * 检查 Shell 命令是否在白名单内
     */
    @Deprecated(
        message = "前缀匹配易被绕过，请改用 ShellPolicy.decide()。",
        replaceWith = ReplaceWith(
            "ShellPolicy.decide(ShellCommand(argv)) is Decision.Allow",
            "com.example.chat.infra.cli.shell.ShellPolicy",
            "com.example.chat.infra.cli.shell.ShellCommand",
            "com.example.chat.infra.cli.shell.Decision"
        )
    )
    fun isShellCommandAllowed(command: String): Boolean {
        val trimmed = command.trim()
        return ALLOWED_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    /**
     * 获取危险操作的描述（用于UI提示）
     */
    fun getDangerousOperationWarning(operation: DangerousOperation): String {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP ->
                "⚠️ 危险操作：卸载应用将删除该应用及其所有数据"
            DangerousOperation.LAUNCH_APP ->
                "⚠️ 注意：将启动第三方应用"
            DangerousOperation.OPEN_APP_SETTINGS ->
                "⚠️ 注意：将打开应用的系统设置页面"
            DangerousOperation.INSTALL_APP ->
                "⚠️ 危险操作：安装应用可能带来安全风险"
            DangerousOperation.QUERY_APP_INFO ->
                "⚠️ 注意：查询应用信息需要访问系统数据"
            DangerousOperation.EXECUTE_SHELL ->
                "⚠️ 危险操作：将通过 Shizuku 执行 Shell 命令"
            DangerousOperation.ACCESS_UI_TREE ->
                "⚠️ 注意：将通过无障碍服务读取当前屏幕 UI 结构，密码等敏感信息已自动隐藏"
            DangerousOperation.EXECUTE_TERMUX ->
                "⚠️ 非白名单命令：将通过 Termux 执行该命令，命令在 Termux 用户空间运行"
        }
    }
}