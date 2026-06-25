package com.example.chat.core.agent.prompt

import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.infra.file.FileParser
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ephemeral 层注入器：把当轮才有的临时信号注入到当前 user message 内容前。
 *
 * 这一层是 Hermes prompt assembly 的关键设计：
 * - 不进 system prompt 缓存 → 每条用户消息可以有不同的 ephemeral 信号
 * - 注入到 user message 而非新增 system message → 不破坏严格的 user/assistant 交替规则
 * - 利用 LLM 的 recency bias → 临时高优先级信号（如危机提示）放在 user message 末尾
 *
 * 顺序设计：
 * 1. 危机模式提示（最高优先级，放最前）
 * 2. 用户即时情感（仅强情绪时注入）
 * 3. 用户情绪趋势异常告警
 * 4. 知识图谱当轮检索结果
 * 5. 对话焦点（上一轮 bot 说什么 + 用户回什么）
 * 6. 多模态附件（图片 / 文件）
 * 7. 用户消息本体（最后，避免被前面信号干扰）
 */
@Singleton
class EphemeralLayerInjector @Inject constructor() {

    /**
     * 把 ephemeral 信号注入到 userMessage 中，返回组装后的完整 user content。
     *
     * 调用方在构造 [com.example.chat.core.protocol.APIMessage] (role=user) 时使用本方法的返回值。
     */
    fun inject(userMessage: String, snapshot: ContextSnapshot): String =
        buildString(capacity = userMessage.length + 2048) {

            // 1. 危机模式提示（最高优先级）
            if (snapshot.crisisDetected || snapshot.behaviorParams?.isProtectiveMode == true) {
                appendLine("[当前处于保护/危机模式：优先稳定、支持、陪伴，避免调侃或冷淡。]")
                appendLine()
            }

            // 2. 用户即时情感（仅强情绪时注入）
            snapshot.userEmotionState?.let { ue ->
                if (ue.intensity >= 0.5f) {
                    appendLine("[用户当前情绪：${ue.getEmotionLabel()}（${(ue.intensity * 100).toInt()}%）]")
                }
            }

            // 3. 用户情绪趋势异常
            snapshot.userEmotionHistory?.let { history ->
                val trend = history.calculateTrend()
                if (trend.isAbnormal || trend.consecutiveNegativeCount >= 3) {
                    appendLine("[用户情绪趋势：连续 ${trend.consecutiveNegativeCount} 次负面，请格外温柔。]")
                }
            }

            // 4. 知识图谱增强上下文
            snapshot.kgEnhancedContext?.takeIf { it.isNotBlank() }?.let {
                appendLine("## 相关背景")
                appendLine(it.trim())
                appendLine()
            }

            // 5. 对话焦点
            snapshot.conversationFocus?.let { focus ->
                if (!focus.previousBotMessage.isNullOrBlank()) {
                    appendLine("[上一轮你说了：${focus.previousBotMessage.take(200)}]")
                    appendLine("[对方回你：${focus.currentUserReply.take(200)}]")
                    appendLine("[请理解对方在接你的话，延续话题，不要把回应当作新话题。]")
                    appendLine()
                }
            }

            // 6. 多模态附件
            if (snapshot.imageFilePaths.isNotEmpty()) {
                appendLine("## 用户附带的图片（${snapshot.imageFilePaths.size} 张）")
                appendLine("以下图片路径必须完整原样传入 analyzeImage 的 imagePath 参数，禁止截断、修改或自行编造路径：")
                snapshot.imageFilePaths.forEachIndexed { i, p -> appendLine("${i + 1}. $p") }
                appendLine("如需分析图片内容，先调用 load_skill(skill_id=\"image_understanding\") 加载图片理解技能，再调用 analyzeImage 工具。")
                appendLine()
            }
            if (snapshot.attachedFiles.isNotEmpty()) {
                appendLine("## 用户附带的文件（${snapshot.attachedFiles.size} 个）")
                snapshot.attachedFiles.forEachIndexed { i, f ->
                    appendLine("${i + 1}. ${f.fileName} (${f.fileType.uppercase()}, ${FileParser.formatFileSize(f.fileSize)}) - ${f.filePath}")
                }
                appendLine("如需读取文件内容，使用 readFile 工具。")
                appendLine()
            }

            // 7. 用户消息本体
            append(userMessage)
        }
}
