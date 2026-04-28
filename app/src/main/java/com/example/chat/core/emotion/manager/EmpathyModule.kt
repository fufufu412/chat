package com.example.chat.core.emotion.manager

import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.response.ResponseLength
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 情感危机类型
 * 用于检测需要特殊处理的危险情感状态
 */
enum class CrisisType(
    val chineseName: String,
    val severity: Int  // 1-5, 5最严重
) {
    SUICIDE(              "自杀倾向",    5),
    SELF_HARM(           "自残倾向",    5),
    SEVERE_DEPRESSION(   "严重抑郁",    4),
    PANIC_ATTACK(        "惊恐发作",    4),
    EATING_DISORDER(    "进食障碍",    3),
    SUBSTANCE_ABUSE(     "药物滥用",    4),
    ABUSE_RELATIONSHIP( "虐待关系",    4),
    GRIEFReaction(       "急性悲伤反应", 3);

    companion object {
        /**
         * 检测文本中是否包含危机信号
         */
        fun detectFromText(text: String): List<CrisisType> {
            val lowerText = text.lowercase()
            val detected = mutableListOf<CrisisType>()

            for (crisis in entries) {
                if (isMatch(lowerText, crisis)) {
                    detected.add(crisis)
                }
            }

            return detected.sortedByDescending { it.severity }
        }

        private fun isMatch(text: String, crisis: CrisisType): Boolean {
            return when (crisis) {
                SUICIDE -> text.contains("不想活") || text.contains("不想活了") ||
                        text.contains("活着没意思") || text.contains("死了算了") ||
                        text.contains("死了好") || text.contains("一了百了") ||
                        text.contains("结束生命") || text.contains("自杀") ||
                        text.contains("轻生") || text.contains("跳楼") ||
                        text.contains("割腕") || text.contains("吃安眠药") ||
                        text.contains("不想再") && text.contains("了")

                SELF_HARM -> text.contains("自残") || text.contains("割伤自己") ||
                        text.contains("伤害自己") || text.contains("打自己") ||
                        text.contains("捅自己")

                SEVERE_DEPRESSION -> (text.contains("绝望") && text.contains("人生")) ||
                        text.contains("活着没有意义") || text.contains("人生毫无意义") ||
                        text.contains("毫无希望") && text.length > 20

                PANIC_ATTACK -> text.contains("心跳加速") || text.contains("呼吸困难") &&
                        (text.contains("害怕") || text.contains("恐慌")) ||
                        text.contains("惊恐") || text.contains("快要死了") ||
                        text.contains("喘不过气")

                EATING_DISORDER -> text.contains("暴食") || text.contains("催吐") ||
                        text.contains("进食障碍") || text.contains("不想吃东西") &&
                        text.contains("很久") || text.contains("吃了会吐")

                SUBSTANCE_ABUSE -> text.contains("酗酒") || text.contains("醉酒") ||
                        text.contains("吸毒") || text.contains("药物滥用") ||
                        text.contains("安眠药") && text.contains("过量")

                ABUSE_RELATIONSHIP -> text.contains("被家暴") || text.contains("被打") &&
                        text.contains("老公") || text.contains("男朋友") ||
                        text.contains("丈夫") || text.contains("控制") &&
                        text.contains("我") && text.contains("不让我")

                GRIEFReaction -> text.contains("去世") && text.contains("亲人") ||
                        text.contains("死了") && text.contains("接受不了") ||
                        text.contains("离开了我") && text.contains("再也见不到")
            }
        }
    }
}

/**
 * 情感危机检测结果
 */
data class CrisisDetectionResult(
    val hasCrisis: Boolean,
    val crisisTypes: List<CrisisType> = emptyList(),
    val severity: Int = 0,  // 0-5
    val recommendedAction: CrisisAction = CrisisAction.CONTINUE_NORMAL,
    val crisisPrompt: String? = null
) {
    companion object {
        /**
         * 从文本检测危机
         */
        fun detect(text: String): CrisisDetectionResult {
            val detected = CrisisType.detectFromText(text)

            if (detected.isEmpty()) {
                return CrisisDetectionResult(hasCrisis = false)
            }

            val severity = detected.first().severity
            val action = when {
                severity >= 5 -> CrisisAction.IMMEDIATE_SUPPORT
                severity >= 4 -> CrisisAction.URGENT_EMPATHY
                severity >= 3 -> CrisisAction.ENHANCED_EMPATHY
                else -> CrisisAction.CONTINUE_NORMAL
            }

            val prompt = buildCrisisPrompt(detected)

            return CrisisDetectionResult(
                hasCrisis = true,
                crisisTypes = detected,
                severity = severity,
                recommendedAction = action,
                crisisPrompt = prompt
            )
        }

        private fun buildCrisisPrompt(crises: List<CrisisType>): String {
            return buildString {
                appendLine("【重要：情感危机检测】")
                appendLine("用户可能处于情感危机状态，请特别注意回复方式：")
                appendLine()

                for (crisis in crises) {
                    appendLine("- ${crisis.chineseName} (严重程度: ${"*".repeat(crisis.severity)})")
                }

                appendLine()
                appendLine("【回复指导】")
                appendLine("1. 首先表达理解和关心，不要讲道理或给建议")
                appendLine("2. 倾听为主，让用户充分表达，不要打断")
                appendLine("3. 确认用户的感受，表达支持和陪伴")
                appendLine("4. 不要轻视或否定用户的感受")
                appendLine("5. 如果危机严重（如自杀倾向），请：")
                appendLine("   - 直接表达对用户安全的关心")
                appendLine("   - 询问用户是否有具体计划")
                appendLine("   - 鼓励用户寻求专业帮助")
                appendLine("   - 提供危机热线电话")
            }
        }

        /**
         * 无危机时的默认结果
         */
        fun none(): CrisisDetectionResult = CrisisDetectionResult(hasCrisis = false)
    }
}

/**
 * 危机应对行动
 */
enum class CrisisAction {
    CONTINUE_NORMAL,      // 继续正常对话
    ENHANCED_EMPATHY,     // 增强共情（不打断，深度倾听）
    URGENT_EMPATHY,        // 紧急共情（暂停一切，专注于用户情感）
    IMMEDIATE_SUPPORT      // 立即支持（自杀/自残，需要专业转介）
}

/**
 * 情感支持对话阶段
 */
enum class EmpathyStage {
    /**
     * 第一阶段：情感验证
     * 认可用户的感受，不否定不轻视
     */
    VALIDATE,

    /**
     * 第二阶段：深度倾听
     * 让用户充分表达，不打断
     */
    LISTEN,

    /**
     * 第三阶段：共情回应
     * 表达理解和关心，呼应用户情感
     */
    EMPATHIZE,

    /**
     * 第四阶段：探索引导
     * 帮助用户理清想法，不急于给建议
     */
    EXPLORE,

    /**
     * 第五阶段：适度建议
     * 在用户准备好时才提供建议或方案
     */
    SUGGEST
}

/**
 * 情感支持对话管理器
 * 实现Pi AI类似的共情对话流程
 */
@Singleton
class EmpathyConversationManager @Inject constructor() {

    // 当前对话阶段
    private var currentStage: EmpathyStage = EmpathyStage.VALIDATE

    // 是否开始了共情对话
    private var isInEmpathyMode: Boolean = false

    // 共情对话启动关键词
    private val empathyTriggers = listOf(
        "我最近", "我一直", "心情不好", "很难过", "很烦",
        "压力很大", "不知道为什么", "没人可以", "没人理解",
        "感觉", "好像", "其实", "但是", "只是"
    )

    /**
     * 检测是否应该启动共情模式
     */
    fun shouldEnterEmpathyMode(userEmotion: UserEmotionState): Boolean {
        if (isInEmpathyMode) return true

        // 高强度负面情绪启动共情模式
        if (userEmotion.intensity >= 0.6f && userEmotion.isNegative()) {
            return true
        }

        // 危机状态启动共情模式
        if (userEmotion.emotionType.needsSpecialResponse()) {
            return true
        }

        return false
    }

    /**
     * 进入共情模式
     */
    fun enterEmpathyMode(): EmpathyStage {
        isInEmpathyMode = true
        currentStage = EmpathyStage.VALIDATE
        return currentStage
    }

    /**
     * 退出共情模式
     */
    fun exitEmpathyMode() {
        isInEmpathyMode = false
        currentStage = EmpathyStage.VALIDATE
    }

    /**
     * 获取当前阶段
     */
    fun getCurrentStage(): EmpathyStage = currentStage

    /**
     * 是否处于共情模式
     */
    fun isInEmpathyMode(): Boolean = isInEmpathyMode

    /**
     * 根据情感类型获取当前阶段应该使用的回复策略
     */
    fun getStageStrategy(emotion: EmotionType, stage: EmpathyStage): StageStrategy {
        return when (stage) {
            EmpathyStage.VALIDATE -> {
                StageStrategy(
                    promptAddition = when (emotion) {
                        EmotionType.SADNESS, EmotionType.GRIEF -> """
                            用户情绪低落，首先进行情感验证：
                            - 表达理解和接纳
                            - 不要说"想开点"、"没什么大不了"
                            - 可以说"我能理解你现在的感受"
                        """.trimIndent()
                        EmotionType.ANGER -> """
                            用户情绪愤怒，首先进行情感验证：
                            - 认可用户有权感到愤怒
                            - 不要反驳或争辩
                            - 可以说"我理解你为什么这么生气"
                        """.trimIndent()
                        EmotionType.ANXIETY, EmotionType.FEAR -> """
                            用户感到焦虑/害怕，首先进行情感验证：
                            - 表达安全感
                            - 不要轻视用户的担心
                            - 可以说"你的担心是可以理解的"
                        """.trimIndent()
                        else -> """
                            进行情感验证：
                            - 认可用户的感受是真实的
                            - 表达理解和接纳
                        """.trimIndent()
                    },
                    responseLength = ResponseLength.SHORT,
                    shouldListen = true
                )
            }
            EmpathyStage.LISTEN -> {
                StageStrategy(
                    promptAddition = """
                        现在进入深度倾听模式：
                        - 让用户充分表达，不要打断
                        - 适当回应表示在听（如"嗯"、"然后呢"）
                        - 不要急于给建议或解决方案
                        - 用沉默和等待给用户空间
                    """.trimIndent(),
                    responseLength = ResponseLength.SHORT,
                    shouldListen = true
                )
            }
            EmpathyStage.EMPATHIZE -> {
                StageStrategy(
                    promptAddition = """
                        进行共情回应：
                        - 反映用户的情感（"听起来你很..."）
                        - 表达关心和支持
                        - 不要说"你应该"、"你最好"
                        - 表达"我在这里陪着你"
                    """.trimIndent(),
                    responseLength = ResponseLength.MEDIUM,
                    shouldListen = true
                )
            }
            EmpathyStage.EXPLORE -> {
                StageStrategy(
                    promptAddition = """
                        进入探索引导阶段：
                        - 師助用户理清想法和感受
                        - 可以问开放式问题
                        - 不要急于给建议或结论
                        - 引导用户自己思考解决方案
                    """.trimIndent(),
                    responseLength = ResponseLength.MEDIUM,
                    shouldListen = false
                )
            }
            EmpathyStage.SUGGEST -> {
                StageStrategy(
                    promptAddition = """
                        进入适度建议阶段：
                        - 在用户准备好时才提供建议
                        - 建议要具体、可操作
                        - 尊重用户的选择权
                        - 可以提供多个选项让用户选择
                    """.trimIndent(),
                    responseLength = ResponseLength.MEDIUM,
                    shouldListen = false
                )
            }
        }
    }

    /**
     * 根据对话进度推进阶段
     */
    fun advanceStage(): EmpathyStage {
        currentStage = when (currentStage) {
            EmpathyStage.VALIDATE -> EmpathyStage.LISTEN
            EmpathyStage.LISTEN -> EmpathyStage.EMPATHIZE
            EmpathyStage.EMPATHIZE -> EmpathyStage.EXPLORE
            EmpathyStage.EXPLORE -> EmpathyStage.SUGGEST
            EmpathyStage.SUGGEST -> {
                exitEmpathyMode()
                EmpathyStage.SUGGEST
            }
        }
        return currentStage
    }

    /**
     * 获取共情开场白
     */
    fun getEmpathyOpening(emotion: EmotionType): String {
        return when (emotion) {
            EmotionType.SADNESS, EmotionType.GRIEF -> {
                "听起来你最近遇到了让你很难过的事情..."
            }
            EmotionType.ANGER -> {
                "我能感觉到你现在很生气..."
            }
            EmotionType.ANXIETY, EmotionType.WORRY -> {
                "听起来你有很多担心的事情..."
            }
            EmotionType.FEAR -> {
                "我能理解你为什么会害怕..."
            }
            EmotionType.LONELINESS -> {
                "一个人承受这些一定很孤单..."
            }
            EmotionType.DISAPPOINTMENT -> {
                "期望落空真的让人很沮丧..."
            }
            EmotionType.EXHAUSTION -> {
                "你一定很累吧..."
            }
            EmotionType.GUILT, EmotionType.SHAME -> {
                "我能感觉到你现在很自责..."
            }
            EmotionType.FRUSTRATION -> {
                "遇到挫折真的很让人沮丧..."
            }
            else -> {
                "谢谢你愿意跟我分享这些..."
            }
        }
    }

    /**
     * 获取共情对话的Prompt指导
     */
    fun getEmpathyPrompt(userEmotion: UserEmotionState, stage: EmpathyStage): String {
        return buildString {
            appendLine("【共情对话模式】")
            appendLine("用户正在经历情感困难，请使用共情对话技巧：")
            appendLine()

            val stageStrategy = getStageStrategy(userEmotion.emotionType, stage)
            appendLine(stageStrategy.promptAddition)

            appendLine()
            appendLine("【当前对话阶段】${stage.name}")
            appendLine("- 目标: ${getStageGoal(stage)}")
            appendLine("- 响应长度: ${stageStrategy.responseLength}")
            appendLine("- 核心态度: ${if (stageStrategy.shouldListen) "倾听为主" else "引导探索"}")
        }
    }

    private fun getStageGoal(stage: EmpathyStage): String {
        return when (stage) {
            EmpathyStage.VALIDATE -> "让用户感到被理解"
            EmpathyStage.LISTEN -> "让用户充分表达"
            EmpathyStage.EMPATHIZE -> "深化情感连接"
            EmpathyStage.EXPLORE -> "帮助用户理清思路"
            EmpathyStage.SUGGEST -> "提供适度支持"
        }
    }
}

/**
 * 阶段策略
 */
data class StageStrategy(
    val promptAddition: String,
    val responseLength: ResponseLength,
    val shouldListen: Boolean
)