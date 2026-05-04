package com.example.chat.infra.androidtool

import android.content.Intent
import android.net.Uri
import android.util.Patterns
import java.util.regex.Pattern

/**
 * MCP安全验证器
 * 用于验证Android工具调用的安全性
 *
 * 修复CVE-2026-35394等潜在安全漏洞
 */
object SecurityValidator {

    // ========== URL Scheme 白名单 ==========
    // 允许的URL scheme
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
        "app"       // App链接
    )

    // ========== Intent Action 黑名单 ==========
    // 禁止使用的Intent Action
    private val BLOCKED_INTENT_ACTIONS = setOf(
        "android.intent.action.CALL",           // 直接拨打电话
        "android.intent.action.CALL_BUTTON",    // 拨打电话按钮
        "android.intent.action.DIAL",          // 拨号（相对安全但仍需限制）
        "android.intent.action.VIEW"            // VIEW需要额外验证
    )

    // ========== Android包名格式 ==========
    // 标准Android包名格式: com.example.app
    private val PACKAGE_NAME_PATTERN = Pattern.compile(
        "^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$",
        Pattern.CASE_INSENSITIVE
    )

    // 已知的高风险包名模式
    private val SUSPICIOUS_PACKAGE_PATTERNS = listOf(
        Pattern.compile(".*system.*"),
        Pattern.compile(".*root.*"),
        Pattern.compile(".*admin.*"),
        Pattern.compile(".*settings.*secure.*")
    )

    // ========== 验证结果 ==========
    data class ValidationResult(
        val isValid: Boolean,
        val errorMessage: String? = null,
        val warningMessage: String? = null
    )

    /**
     * 验证包名格式是否合法
     */
    fun validatePackageName(packageName: String): ValidationResult {
        if (packageName.isBlank()) {
            return ValidationResult(false, "包名不能为空")
        }

        if (packageName.length < 3 || packageName.length > 128) {
            return ValidationResult(false, "包名长度必须在3-128个字符之间")
        }

        if (!PACKAGE_NAME_PATTERN.matcher(packageName).matches()) {
            return ValidationResult(
                false,
                "包名格式不合法：必须以字母开头，只能包含字母、数字和下划线，格式如 com.example.app"
            )
        }

        // 检查可疑包名模式
        for (pattern in SUSPICIOUS_PACKAGE_PATTERNS) {
            if (pattern.matcher(packageName).matches()) {
                return ValidationResult(
                    true,
                    null,
                    "警告：包名包含可疑模式"
                )
            }
        }

        return ValidationResult(true)
    }

    /**
     * 验证URL是否安全
     */
    fun validateUrl(url: String): ValidationResult {
        if (url.isBlank()) {
            return ValidationResult(false, "URL不能为空")
        }

        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase()

            if (scheme == null) {
                return ValidationResult(false, "URL缺少scheme")
            }

            // 检查是否是危险的scheme
            if (scheme in BLOCKED_URL_SCHEMES) {
                return ValidationResult(
                    false,
                    "禁止使用危险的URL scheme: $scheme"
                )
            }

            // 检查是否是不允许的scheme
            if (scheme !in ALLOWED_URL_SCHEMES) {
                return ValidationResult(
                    false,
                    "URL scheme不在白名单中: $scheme"
                )
            }

            // 对于http/https，检查是否是有效URL
            if (scheme == "http" || scheme == "https") {
                val host = uri.host
                if (host.isNullOrBlank()) {
                    return ValidationResult(false, "URL缺少有效的主机名")
                }

                // 检查域名格式
                if (!Patterns.DOMAIN_NAME.matcher(host).matches()) {
                    return ValidationResult(false, "URL域名格式不合法")
                }

                // 警告：非HTTPS的URL
                if (scheme == "http") {
                    return ValidationResult(
                        true,
                        null,
                        "警告：HTTP协议不安全，建议使用HTTPS"
                    )
                }
            }

            ValidationResult(true)
        } catch (e: Exception) {
            ValidationResult(false, "URL格式错误: ${e.message}")
        }
    }

    /**
     * 验证Intent是否安全
     */
    fun validateIntent(intent: Intent): ValidationResult {
        if (intent == null) {
            return ValidationResult(false, "Intent不能为空")
        }

        val action = intent.action

        // 检查是否使用了被禁止的Action
        if (action != null && action in BLOCKED_INTENT_ACTIONS) {
            return ValidationResult(
                false,
                "禁止使用危险的Intent Action: $action"
            )
        }

        // 检查Intent的Data
        val data = intent.data
        if (data != null) {
            val scheme = data.scheme?.lowercase()

            // 如果是tel: scheme，需要特别处理
            if (scheme == "tel") {
                return ValidationResult(false, "禁止直接拨打电话，请使用拨号界面")
            }

            // 如果是sms: scheme
            if (scheme == "sms" || scheme == "smsto") {
                return ValidationResult(false, "禁止直接发送短信")
            }

            // 如果是mailto: scheme，检查是否包含可疑内容
            if (scheme == "mailto") {
                val path = data.path
                if (!path.isNullOrBlank() && !isValidEmailAddress(path)) {
                    return ValidationResult(false, "邮件地址格式不合法")
                }
            }
        }

        // 检查是否有 FLAG_ACTIVITY_NEW_TASK 标志（这可能是安全的，但值得警告）
        val hasNewTaskFlag = intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0
        if (hasNewTaskFlag && data != null) {
            return ValidationResult(
                true,
                null,
                "警告：Intent包含NEW_TASK标志，可能打开外部应用"
            )
        }

        return ValidationResult(true)
    }

    /**
     * 验证内容URI是否安全（用于本地文件访问）
     */
    fun validateContentUri(uriString: String): ValidationResult {
        if (uriString.isBlank()) {
            return ValidationResult(false, "URI不能为空")
        }

        return try {
            val uri = Uri.parse(uriString)
            val scheme = uri.scheme?.lowercase()

            // 只允许content:// scheme访问本地内容
            if (scheme != "content") {
                return ValidationResult(
                    false,
                    "只允许使用content:// scheme访问本地内容"
                )
            }

            // 检查路径是否包含可疑内容
            val path = uri.path
            if (path != null) {
                val suspiciousPatterns = listOf(
                    "/../",           // 路径遍历
                    "/system/",
                    "/data/",
                    "/proc/"
                )

                for (pattern in suspiciousPatterns) {
                    if (path.contains(pattern)) {
                        return ValidationResult(
                            false,
                            "URI路径包含禁止访问的内容"
                        )
                    }
                }
            }

            ValidationResult(true)
        } catch (e: Exception) {
            ValidationResult(false, "URI格式错误: ${e.message}")
        }
    }

    /**
     * 验证邮箱地址格式
     */
    private fun isValidEmailAddress(email: String): Boolean {
        return Patterns.EMAIL_ADDRESS.matcher(email).matches()
    }

    /**
     * 综合验证工具调用参数
     * @param toolName 工具名称
     * @param args 参数Map
     * @return 验证结果
     */
    fun validateToolArguments(toolName: String, args: Map<String, Any?>): ValidationResult {
        return when (toolName) {
            "launchApp", "openAppSettings", "getAppInfo", "uninstallApp", "getAppPermissions" -> {
                val packageName = args["packageName"] as? String
                if (packageName.isNullOrBlank()) {
                    ValidationResult(false, "缺少必需参数: packageName")
                } else {
                    validatePackageName(packageName)
                }
            }

            "getInstalledApps", "getUserInstalledApps" -> {
                // 这些方法不需要特殊参数
                ValidationResult(true)
            }

            else -> ValidationResult(true)
        }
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
        }
    }

    /**
     * 检查是否是系统关键包名（禁止操作）
     */
    fun isSystemCriticalPackage(packageName: String): Boolean {
        val criticalPackages = setOf(
            "com.android.systemui",      // 系统UI
            "com.android.launcher",     // 启动器
            "com.android.phone",        // 电话
            "com.android.contacts",      // 联系人
            "com.android.providers.telephony",  // 电话Provider
            "com.android.provider.settings",      // 设置Provider
            "com.android.settings",     // 设置
            "android"                   // Android系统
        )
        return packageName in criticalPackages
    }
}
