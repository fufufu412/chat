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
    private val CRITICAL_KEYWORDS = listOf(
        "确认转账", "确认付款", "立即支付", "确认支付",
        "向商家付款", "立即转账", "确认汇款",
        "输入支付密码", "验证指纹", "刷脸支付"
    )

    // 金融场景关键词 → HIGH（页面涉及金融但未到最终确认步骤）
    private val HIGH_KEYWORDS = listOf(
        "付款", "支付", "转账", "充值", "提现",
        "发红包", "确认订单", "立即购买", "收款",
        "转账金额", "付款金额"
    )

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

        // 无障碍未启用 → 无法获取上下文，放行
        if (pageContext == null) return RiskAssessment(RiskLevel.LOW)

        // 第一层：包名黑名单（银行/支付类 app 内的任何写操作都是 CRITICAL）
        if (UITreeSecurityFilter.isSensitiveApp(pageContext.packageName)) {
            return RiskAssessment(
                RiskLevel.CRITICAL,
                "在敏感应用 ${pageContext.packageName} 中执行设备操控"
            )
        }

        // 第二层：页面文本关键词检查
        val allText = pageContext.pageTexts.joinToString(" ")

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
            val text = args["text"]?.toString() ?: ""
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
