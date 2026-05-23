package com.example.chat.infra.localtool.security

/**
 * UI 树安全过滤器
 * 三层防护：应用级拦截、节点级密码遮蔽、数据级隐私脱敏
 */
object UITreeSecurityFilter {

    private val SENSITIVE_APPS = setOf(
        // 银行类
        "com.icbc", "com.ccb.start", "com.chinamworld.bocmbci",
        "cmb.pb", "com.abchina.abc", "com.bankcomm.Bankcomm",
        "com.bosc.hbphone", "com.spdbccc.app", "com.cib.cibmb",
        // 支付类
        "com.eg.android.AlipayGphone",
        // 密码管理器
        "com.onepassword.android", "com.lastpass.lpandroid",
        "com.bitwarden.authenticator", "com.azure.authenticator",
        "com.google.android.apps.authenticator2",
        // 系统安全相关
        "com.android.settings", "com.android.systemui"
    )

    private val PASSWORD_CLASS_HINTS = setOf("Password", "Pin", "Secret")

    private val BANK_CARD_REGEX = Regex("\\b(\\d{4})\\d{8,11}(\\d{4})\\b")
    private val PHONE_REGEX = Regex("\\b(1\\d{2})\\d{4}(\\d{4})\\b")
    private val ID_CARD_REGEX = Regex("\\b(\\d{6})\\d{8}(\\d{3}[0-9X])\\b")

    fun isSensitiveApp(packageName: String): Boolean {
        return packageName in SENSITIVE_APPS
    }

    fun filterNodeText(
        text: String?,
        className: String,
        isPasswordField: Boolean
    ): String? {
        if (text.isNullOrBlank()) return text

        if (isPasswordField) return "[密码已隐藏]"

        if (PASSWORD_CLASS_HINTS.any { className.contains(it, ignoreCase = true) }) {
            return "[密码已隐藏]"
        }

        var result = text
        result = BANK_CARD_REGEX.replace(result) { match ->
            "${match.groupValues[1]}****${match.groupValues[2]}"
        }
        result = PHONE_REGEX.replace(result) { match ->
            "${match.groupValues[1]}****${match.groupValues[2]}"
        }
        result = ID_CARD_REGEX.replace(result) { match ->
            "${match.groupValues[1]}********${match.groupValues[2]}"
        }

        return result
    }
}
