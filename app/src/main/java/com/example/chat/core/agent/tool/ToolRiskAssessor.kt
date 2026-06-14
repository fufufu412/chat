package com.example.chat.core.agent.tool

import android.util.Log
import com.example.chat.infra.cli.security.UITreeSecurityFilter

/**
 * 工具风险等级
 */
enum class RiskLevel { LOW, HIGH, CRITICAL }

/**
 * 风险评估结果
 */
data class RiskAssessment(
    val level: RiskLevel,
    val reason: String? = null
)

/**
 * 轻量级页面上下文快照（供风险评估使用）
 */
data class PageContext(
    val packageName: String,
    val activityName: String,
    val pageTexts: List<String>
)

/**
 * 工具执行前的上下文感知风险评估器
 *
 * 补充现有安全层的缺口：UITreeSecurityFilter 只保护读操作（getUITree 脱敏），
 * DangerousOp 只覆盖少数高危方法（uninstall/launch），
 * 而设备控制写操作（tap/swipe/inputText）在敏感页面的执行完全没有防护。
 *
 * 本评估器在工具执行前检查当前页面上下文，对高风险操作进行阻断。
 */
object ToolRiskAssessor {

    private const val TAG = "ToolRiskAssessor"

    // 设备写操作工具集（需要上下文检查的工具）
    private val DEVICE_WRITE_TOOLS = setOf(
        "tap", "longPress", "swipe",
        "a11yTap", "a11yLongPress", "a11ySwipe",
        "inputText", "a11yInputText",
        "clickByText", "scrollToFind"
    )

    // 操作确认类关键词 → CRITICAL（点击即可能触发不可逆资金操作）
    // 同时包含简体和繁体变体，防止繁体字绕过
    private val CRITICAL_KEYWORDS = listOf(
        "确认转账", "確認轉帳", "确认付款", "確認付款",
        "立即支付", "確認支付", "确认支付",
        "向商家付款", "立即转账", "立即轉帳",
        "确认汇款", "確認匯款",
        "输入支付密码", "輸入支付密碼",
        "验证指纹", "驗證指紋",
        "刷脸支付", "刷臉支付"
    )

    // 金融场景关键词 → HIGH（页面涉及金融但未到最终确认步骤）
    // 同时包含简体和繁体变体
    private val HIGH_KEYWORDS = listOf(
        "付款", "支付", "转账", "轉帳",
        "充值", "提现", "提現",
        "发红包", "發紅包",
        "确认订单", "確認訂單",
        "立即购买", "立即購買",
        "收款", "转账金额", "轉帳金額",
        "付款金额", "付款金額"
    )

    // 全角 ASCII → 半角 ASCII 映射偏移量
    private const val FULLWIDTH_OFFSET = 0xFEE0

    /**
     * 文本归一化：清除 Unicode 绕过手段
     *
     * 处理的绕过方式：
     * 1. 零宽字符（U+200B 等不可见字符插入关键词中间）
     * 2. 全角字符（如 ＂ｐａｙｍｅｎｔ＂ → "payment"）
     * 3. 繁体字（已在关键词列表中覆盖简繁双写）
     */
    private fun normalizeText(text: String): String {
        val sb = StringBuilder(text.length)
        for (char in text) {
            when {
                // 零宽/不可见字符：跳过（覆盖 Unicode Cf/Cc/Cs 范围）
                char.category == CharCategory.FORMAT ||
                char.category == CharCategory.CONTROL ||
                char.category == CharCategory.SURROGATE ||
                char.code in setOf(
                    0x200B, 0x200C, 0x200D, 0x200E, 0x200F, // 零宽空格/连接符/方向标记
                    0x2060, 0x2061, 0x2062, 0x2063, 0x2064, // Word Joiner / 不可见运算符
                    0xFEFF, // BOM / 零宽不换行空格
                    0x00AD, // 软连字符
                    0x034F, // 组合图形符连接符
                    0x061C, // 阿拉伯字母标记
                    0x115F, 0x1160, // 韩文填充符
                    0x17B4, 0x17B5, // 高棉语元音继承符
                    0x180E, // 蒙古文元音分隔符
                    0x2800, // 盲文空白
                    0xFFF0, 0xFFF1, 0xFFF2, 0xFFF3, 0xFFF4, // 特殊
                    0xFFF8, 0xFFF9, 0xFFFA, 0xFFFB, 0xFFFC, 0xFFFD // 特殊
                ) -> { /* 跳过 */ }
                // 全角 ASCII → 半角 ASCII
                char.code in 0xFF01..0xFF5E -> sb.append((char.code - FULLWIDTH_OFFSET).toChar())
                // 全角空格 → 普通空格
                char.code == 0x3000 -> sb.append(' ')
                // 正常字符
                else -> sb.append(char)
            }
        }
        return sb.toString()
    }

    // 文本输入工具（需要额外检查输入内容）
    private val TEXT_INPUT_TOOLS = setOf("inputText", "a11yInputText")

    /**
     * 评估工具执行的风险等级
     *
     * @param toolName 工具名称
     * @param args 工具参数
     * @param pageContext 当前页面上下文（无障碍未启用时为 null）
     * @return 风险评估结果
     */
    fun assess(
        toolName: String,
        args: Map<String, Any?>,
        pageContext: PageContext?
    ): RiskAssessment {
        // 非设备写操作 → 无需评估
        if (toolName !in DEVICE_WRITE_TOOLS) return RiskAssessment(RiskLevel.LOW)

        // 无障碍未启用 → 无法判断当前页面是否为敏感场景（如支付/银行 app），
        // 升为 HIGH 以提示调用方需要用户确认（而非直接放行，也非直接阻断）。
        // 之前的实现是放行——存在无 a11y 时在支付 app 内 tap 的安全漏洞。
        if (pageContext == null) return RiskAssessment(
            RiskLevel.HIGH,
            "无障碍服务未启用，无法获取页面上下文；设备写操作需要用户确认。建议在系统设置中开启无障碍服务以获得更精准的风险评估。"
        )

        // 第一层：包名黑名单（银行/支付类 app 内的任何写操作都是 CRITICAL）
        if (UITreeSecurityFilter.isSensitiveApp(pageContext.packageName)) {
            return RiskAssessment(
                RiskLevel.CRITICAL,
                "在敏感应用 ${pageContext.packageName} 中执行设备操控"
            )
        }

        // 第二层：页面文本关键词检查（归一化后匹配，防止 Unicode 绕过）
        val allText = normalizeText(pageContext.pageTexts.joinToString(" "))

        // CRITICAL 关键词：操作确认类（点击即触发资金变动）
        for (kw in CRITICAL_KEYWORDS) {
            if (allText.contains(kw)) {
                return RiskAssessment(
                    RiskLevel.CRITICAL,
                    "页面含「$kw」，操作可能触发不可逆资金变动"
                )
            }
        }

        // 第三层：上下文感知包名（微信 + 支付场景等）
        if (UITreeSecurityFilter.isContextSensitive(pageContext.packageName, pageContext.pageTexts)) {
            return RiskAssessment(
                RiskLevel.HIGH,
                "上下文敏感: ${pageContext.packageName} 当前处于金融页面"
            )
        }

        // HIGH 关键词：金融场景但未到最终确认
        for (kw in HIGH_KEYWORDS) {
            if (allText.contains(kw)) {
                return RiskAssessment(RiskLevel.HIGH, "页面含「$kw」")
            }
        }

        // 第四层：文本输入内容检查（在金融页面输入数值）
        if (toolName in TEXT_INPUT_TOOLS) {
            val text = normalizeText(args["text"]?.toString() ?: "")
            if (text.matches(Regex("\\d+(\\.\\d{1,2})?"))) {
                // 纯数字输入 + 页面含金融关键词 → HIGH
                if (HIGH_KEYWORDS.any { allText.contains(it) }) {
                    return RiskAssessment(RiskLevel.HIGH, "在金融页面输入数值「$text」")
                }
            }
        }

        return RiskAssessment(RiskLevel.LOW)
    }
}
