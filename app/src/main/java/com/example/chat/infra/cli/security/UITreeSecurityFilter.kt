package com.example.chat.infra.cli.security

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.example.chat.infra.storage.PreferencesStorage

/**
 * UI 树安全过滤器 — 五层防护体系
 *
 * 第一层：页面级拦截 — 扫描页面文本，命中敏感关键词直接阻断整棵树
 * 第二层：包名黑名单 — 内置 + 用户自定义，支持上下文感知（微信+支付组合）
 * 第三层：节点级脱敏 — 手机号/银行卡/身份证/验证码/邮箱等 PII 正则替换
 * 第四层：密码节点屏蔽 — isPassword 或类名命中直接 [REDACTED]
 * 第五层：截图敏感页检测 — 供 ScreenshotTool 调用，拦截二维码/付款页截图
 */
object UITreeSecurityFilter {

    // ========== 第一层：页面级敏感关键词 ==========

    private val SENSITIVE_PAGE_KEYWORDS = listOf(
        "付款", "支付", "收款", "转账",
        "二维码", "付款码", "收款码", "扫码付",
        "银行卡", "信用卡", "储蓄卡",
        "验证码", "短信验证", "动态口令",
        "刷脸", "人脸识别", "指纹验证",
        "支付成功", "支付失败", "订单确认",
        "向商家付款", "扫一扫付款",
        "确认转账", "转账金额"
    )

    // ========== 第二层：包名黑名单 ==========

    private val BUILT_IN_SENSITIVE_APPS = setOf(
        // 银行类
        "com.icbc", "com.ccb.start", "com.chinamworld.bocmbci",
        "cmb.pb", "com.abchina.abc", "com.bankcomm.Bankcomm",
        "com.bosc.hbphone", "com.spdbccc.app", "com.cib.cibmb",
        "com.icbc.e.icbc",
        // 支付类
        "com.eg.android.AlipayGphone",
        "com.unionpay",
        // 密码管理器
        "com.onepassword.android", "com.lastpass.lpandroid",
        "com.bitwarden.authenticator", "com.azure.authenticator",
        "com.google.android.apps.authenticator2",
        // 系统安全相关
        "com.android.settings", "com.android.systemui"
    )

    // 上下文感知包名：需要结合页面关键词判断
    private val CONTEXT_AWARE_APPS = mapOf(
        "com.tencent.mm" to listOf("支付", "付款", "收款", "转账", "红包", "零钱", "银行卡"),
        "com.tencent.mobileqq" to listOf("支付", "付款", "QQ钱包", "转账", "红包"),
        "com.jd.app.reader" to listOf("支付", "付款", "订单确认"),
        "com.taobao.taobao" to listOf("支付", "付款", "确认付款"),
        "com.tmall.wireless" to listOf("支付", "付款", "确认付款"),
        "com.meituan" to listOf("支付", "付款"),
        "com.sankuai.meituan.takeoutnew" to listOf("支付", "付款")
    )

    // ========== 第三层：节点级脱敏正则 ==========

    private val BANK_CARD_REGEX = Regex("\\b(\\d{4})\\d{8,11}(\\d{4})\\b")
    private val PHONE_REGEX = Regex("\\b(1[3-9]\\d)\\d{4}(\\d{4})\\b")
    private val ID_CARD_REGEX = Regex("\\b(\\d{6})\\d{8}(\\d{3}[0-9Xx])\\b")
    private val VERIFY_CODE_REGEX = Regex("(?:验证码|校验码|动态码|确认码)[：:：\\s]*(\\d{4,8})")
    private val EMAIL_REGEX = Regex("\\b([a-zA-Z0-9._%+-]{1,3})[a-zA-Z0-9._%+-]*@([a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})\\b")

    // ========== 第四层：密码节点 ==========

    private val PASSWORD_CLASS_HINTS = setOf("Password", "Pin", "Secret", "Passcode")

    // ========== 第五层：截图敏感页关键词 ==========

    private val SCREENSHOT_BLOCK_KEYWORDS = listOf(
        "付款码", "收款码", "二维码", "扫码付",
        "向商家付款", "扫一扫"
    )

    // ========== 运行时状态 ==========

    @Volatile
    private var userBlacklist: Set<String> = emptySet()

    @Volatile
    private var preferencesStorage: PreferencesStorage? = null

    fun init(context: Context) {
        preferencesStorage = PreferencesStorage(context.applicationContext)
        reloadUserBlacklist()
    }

    fun reloadUserBlacklist() {
        userBlacklist = preferencesStorage?.uiTreeBlacklistApps ?: emptySet()
    }

    // ========== 对外 API ==========

    fun getBuiltInApps(): Set<String> = BUILT_IN_SENSITIVE_APPS

    fun getUserBlacklist(): Set<String> = userBlacklist

    fun isBuiltInSensitiveApp(packageName: String): Boolean {
        return packageName in BUILT_IN_SENSITIVE_APPS
    }

    /**
     * 第二层：包名黑名单检查（不含上下文感知）
     */
    fun isSensitiveApp(packageName: String): Boolean {
        return packageName in BUILT_IN_SENSITIVE_APPS || packageName in userBlacklist
    }

    /**
     * 第二层增强：上下文感知包名检查
     * 对于微信等应用，只在命中支付相关关键词时才拦截
     */
    fun isContextSensitive(packageName: String, pageTexts: List<String>): Boolean {
        val keywords = CONTEXT_AWARE_APPS[packageName] ?: return false
        return pageTexts.any { text ->
            keywords.any { keyword -> text.contains(keyword) }
        }
    }

    /**
     * 第一层：页面级敏感检测
     * 扫描根节点文本，判断当前页面是否为敏感页面（支付/验证/二维码等）
     * @return 敏感原因，null 表示安全
     */
    fun detectSensitivePage(rootNode: AccessibilityNodeInfo): String? {
        val collectedTexts = mutableListOf<String>()
        collectTexts(rootNode, collectedTexts, maxDepth = 3, maxTexts = 50)

        for (text in collectedTexts) {
            for (keyword in SENSITIVE_PAGE_KEYWORDS) {
                if (text.contains(keyword)) {
                    return keyword
                }
            }
        }
        return null
    }

    /**
     * 第一层+第二层组合：完整的页面安全检查
     * @return SecurityResult
     */
    fun checkPageSecurity(
        packageName: String,
        rootNode: AccessibilityNodeInfo
    ): SecurityResult {
        // 第二层：完全黑名单拦截
        if (isSensitiveApp(packageName)) {
            return SecurityResult(
                blocked = true,
                reason = "敏感应用: $packageName"
            )
        }

        // 第一层：页面级关键词扫描
        val collectedTexts = mutableListOf<String>()
        collectTexts(rootNode, collectedTexts, maxDepth = 3, maxTexts = 50)

        val sensitiveKeyword = collectedTexts.firstNotNullOfOrNull { text ->
            SENSITIVE_PAGE_KEYWORDS.firstOrNull { keyword -> text.contains(keyword) }
        }

        if (sensitiveKeyword != null) {
            return SecurityResult(
                blocked = true,
                reason = "敏感页面: 检测到「${sensitiveKeyword}」"
            )
        }

        // 第二层增强：上下文感知
        if (isContextSensitive(packageName, collectedTexts)) {
            return SecurityResult(
                blocked = true,
                reason = "敏感上下文: $packageName 当前处于支付/金融页面"
            )
        }

        return SecurityResult(blocked = false, reason = null)
    }

    /**
     * 第三层 + 第四层：节点文本脱敏
     */
    fun filterNodeText(
        text: String?,
        className: String,
        isPasswordField: Boolean
    ): String? {
        if (text.isNullOrBlank()) return text

        // 第四层：密码节点直接屏蔽，不保留长度信息
        if (isPasswordField) return "[REDACTED]"

        if (PASSWORD_CLASS_HINTS.any { className.contains(it, ignoreCase = true) }) {
            return "[REDACTED]"
        }

        // 第三层：正则脱敏
        var result = text

        result = VERIFY_CODE_REGEX.replace(result) { match ->
            match.value.substringBefore(match.groupValues[1]) + "******"
        }
        result = BANK_CARD_REGEX.replace(result) { match ->
            "${match.groupValues[1]}****${match.groupValues[2]}"
        }
        result = PHONE_REGEX.replace(result) { match ->
            "${match.groupValues[1]}****${match.groupValues[2]}"
        }
        result = ID_CARD_REGEX.replace(result) { match ->
            "${match.groupValues[1]}********${match.groupValues[2]}"
        }
        result = EMAIL_REGEX.replace(result) { match ->
            "${match.groupValues[1]}***@${match.groupValues[2]}"
        }

        return result
    }

    /**
     * 第五层：截图前敏感页面检测
     * 供 ScreenshotTool 在截图前调用，拦截付款码/收款码等页面
     * @return 拦截原因，null 表示允许截图
     */
    fun detectScreenshotSensitive(rootNode: AccessibilityNodeInfo): String? {
        val collectedTexts = mutableListOf<String>()
        collectTexts(rootNode, collectedTexts, maxDepth = 3, maxTexts = 30)

        for (text in collectedTexts) {
            for (keyword in SCREENSHOT_BLOCK_KEYWORDS) {
                if (text.contains(keyword)) {
                    return "检测到「${keyword}」，禁止截图分析"
                }
            }
        }
        return null
    }

    // ========== 内部工具 ==========

    private fun collectTexts(
        node: AccessibilityNodeInfo,
        output: MutableList<String>,
        maxDepth: Int,
        maxTexts: Int,
        currentDepth: Int = 0
    ) {
        if (currentDepth > maxDepth || output.size >= maxTexts) return

        node.text?.toString()?.let { if (it.isNotBlank()) output.add(it) }
        node.contentDescription?.toString()?.let { if (it.isNotBlank()) output.add(it) }

        for (i in 0 until node.childCount) {
            if (output.size >= maxTexts) break
            val child = node.getChild(i) ?: continue
            try {
                collectTexts(child, output, maxDepth, maxTexts, currentDepth + 1)
            } finally {
                child.recycle()
            }
        }
    }
}

/**
 * 安全检查结果
 */
data class SecurityResult(
    val blocked: Boolean,
    val reason: String?
)
