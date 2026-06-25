package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.emotion.analyzer.EmotionAnalyzer
import com.example.chat.core.emotion.analyzer.LLMBotEmotionAnalyzer
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.behavior.BehaviorStateMachine
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.personality.PersonalityParser
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 消息预处理器
 * 在 Agent 执行前完成预处理；情绪分析可使用独立 LLM 情绪层。
 *
 * 职责：
 * - 情感分析（本地规则）
 * - Bot情绪更新（时间衰减 + 用户情感影响）
 * - 行为参数计算
 * - 知识图谱存储和检索
 * - 危机检测
 *
 * 迁移自 ChatIntentProcessor.preprocess()
 */
@Singleton
class MessagePreprocessor @Inject constructor(
    private val emotionAnalyzer: EmotionAnalyzer,
    private val llmBotEmotionAnalyzer: LLMBotEmotionAnalyzer,
    private val userEmotionHistory: UserEmotionHistory,
    private val botEmotionManager: BotEmotionManager,
    private val behaviorStateMachine: BehaviorStateMachine,
    private val contextManager: ContextManager,
    private val preferencesStorage: PreferencesStorage,
    private val roleManager: RoleManager,
    private val personalityParser: PersonalityParser,
    private val slidingWindowMemory: SlidingWindowMemory
) {
    companion object {
        private const val TAG = "MessagePreprocessor"

        /** 异步预处理总超时（防御式兜底，单步超时由各 analyzer 自行控制） */
        private const val PREPROCESS_TOTAL_TIMEOUT_MS = 20_000L
    }

    /**
     * 异步预处理作用域。
     *
     * - SupervisorJob：单个 preprocess 失败不会取消其他并行任务
     * - Dispatchers.Default：CPU 密集（JSON 解析、状态合并）
     * - 进程级单例，与 MessagePreprocessor 生命周期一致
     *
     * 设计动机：preprocess 内部含 2 次 LLM 调用 + KG 写入，与主 Agent 并行启动可显著
     * 降低用户感知延迟；MemGPT "后台脑分区" 的工程化落地。
     */
    private val preprocessScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineName("preprocess-async")
    )

    data class PreprocessResult(
        val userEmotionState: UserEmotionState? = null,
        val botEmotionState: BotEmotionState? = null,
        val emotionHistory: UserEmotionHistory? = null,
        val botEmotionHistory: BotEmotionHistory? = null,
        val behaviorParams: BehaviorParams? = null,
        val enhancedContext: ConversationContext? = null,
        val crisisDetected: Boolean = false
    )

    /**
     * 异步触发预处理，与主 Agent 完全并行启动。
     *
     * 立即返回 Deferred，不阻塞调用方。调用方可在需要 PreprocessResult 时通过
     * [awaitOrEmpty] 短超时 await；拿不到结果就用空 PreprocessResult，不影响主流程。
     *
     * @return Deferred<PreprocessResult>，完成时表示抽取流程结束（成功或失败都算完成）
     */
    fun preprocessAsync(
        sessionId: String,
        userMessage: Message
    ): Deferred<PreprocessResult> = preprocessScope.async {
        try {
            withTimeoutOrNull(PREPROCESS_TOTAL_TIMEOUT_MS) {
                preprocess(sessionId, userMessage)
            } ?: run {
                Log.w(TAG, "preprocess total timeout after ${PREPROCESS_TOTAL_TIMEOUT_MS}ms")
                PreprocessResult()
            }
        } catch (e: CancellationException) {
            // 结构化并发：取消必须透传（避免父协程无法感知取消）
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "preprocess failed, returning empty result", e)
            PreprocessResult()
        }
    }

    /**
     * 短超时等待 Deferred，失败/超时统一返回空 PreprocessResult。
     *
     * @param timeoutMs 默认 3s：给"情感注入"留下最后机会窗口，又不至于拖累主链路
     */
    suspend fun awaitOrEmpty(
        deferred: Deferred<PreprocessResult>,
        timeoutMs: Long = 3_000L
    ): PreprocessResult = try {
        withTimeoutOrNull(timeoutMs) { deferred.await() } ?: PreprocessResult()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "preprocess await failed: ${e.message}")
        PreprocessResult()
    }

    /**
     * 预处理用户消息
     * 从 ChatIntentProcessor.preprocess() 完整迁移
     */
    suspend fun preprocess(
        sessionId: String,
        userMessage: Message
    ): PreprocessResult {
        // 0. 解析并设置人格特质
        try {
            updatePersonalityFromRole()
        } catch (e: Exception) {
            Log.e(TAG, "Personality parsing failed", e)
        }

        // 0.5 构建短期记忆上下文，用于情感分析
        val recentContext = try {
            buildRecentContextForEmotion(sessionId)
        } catch (e: Exception) {
            Log.e(TAG, "Building recent context failed", e)
            null
        }

        // 1. 分析用户情感（结合短期记忆上下文）
        val userEmotionState = try {
            emotionAnalyzer.analyzeUserInput(userMessage.content, recentContext).also {
                Log.d(TAG, "User emotion: ${it.getEmotionLabel()}, intensity: ${it.intensity}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Emotion analysis failed", e)
            null
        }

        // 2. 记录情感历史
        if (userEmotionState != null) {
            try {
                userEmotionHistory.addEmotion(userEmotionState)
            } catch (e: Exception) {
                Log.e(TAG, "Emotion history recording failed", e)
            }
        }

        // 2.5 LLM分析Bot情绪反应（在用户情感分析之后执行）
        // 先分析用户情感，再把用户情感结果作为输入推断Bot应该产生什么情绪变化
        val botEmotionAnalysis = try {
            if (userEmotionState != null) {
                val botCurrentState = botEmotionManager.getCurrentState()
                val personality = behaviorStateMachine.getPersonality()
                val botEmotionBrief = try {
                    botEmotionManager.getEmotionHistory().generateBriefStatus(isEmotionRecovered = false)
                } catch (_: Exception) { null }

                llmBotEmotionAnalyzer.analyze(
                    userMessage = userMessage.content,
                    userEmotion = userEmotionState,
                    botCurrentState = botCurrentState,
                    personality = personality,
                    recentContext = recentContext,
                    botEmotionBrief = botEmotionBrief
                ).also {
                    Log.d(TAG, "Bot emotion LLM analysis: reason=${it?.reason}, confidence=${it?.confidence}")
                }
            } else {
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Bot emotion LLM analysis failed", e)
            null
        }

        // 3. 更新 Bot 情绪状态（传入性格调节参数和LLM分析结果）
        try {
            val personality = behaviorStateMachine.getPersonality()
            botEmotionManager.updateOnUserMessage(
                userMessage.content, userEmotionState, personality,
                llmAnalysis = botEmotionAnalysis
            )
        } catch (e: Exception) {
            Log.e(TAG, "Bot emotion update failed", e)
        }

        // 4. 获取 Bot 当前情绪状态
        val botEmotionState = try {
            botEmotionManager.getCurrentState()
        } catch (e: Exception) {
            Log.e(TAG, "Getting bot emotion state failed", e)
            null
        }

        // 5. 危机检测（安全优先：失败时默认检测到危机）
        val hasCrisis = try {
            userEmotionState?.textPreview.let { preview ->
                if (preview == null) return@let true  // 情感分析失败，安全起见默认为危机
                val crisisKeywords = listOf("自杀", "不想活", "活着没意思", "想死", "自残")
                crisisKeywords.any { keyword -> preview.contains(keyword) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Crisis detection failed, defaulting to crisis=true for safety", e)
            true  // 危机检测失败时默认为 true，安全优先
        }

        // 6. 计算行为参数（依赖非空的 botEmotionState）
        val behaviorParams = try {
            if (botEmotionState != null) {
                behaviorStateMachine.updateParams(
                    botEmotion = botEmotionState,
                    userEmotion = userEmotionState,
                    hasCrisis = hasCrisis
                ).also {
                    Log.d(TAG, "Behavior params: warmth=${String.format("%.2f", it.warmth)}, " +
                            "coldness=${String.format("%.2f", it.coldness)}, " +
                            "restricted=${it.isRestrictedOutputMode}, " +
                            "desc=${it.behaviorDescription}")
                }
            } else {
                Log.w(TAG, "Skipping behavior params: botEmotionState is null")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Behavior params calculation failed", e)
            null
        }

        // 7. 存入知识图谱
        var enhancedContext: ConversationContext? = null
        if (sessionId.isNotEmpty()) {
            try {
                val userNickname = preferencesStorage.userNickname ?: "用户"
                val botName = roleManager.getActiveRole()?.name ?: "助手"
                contextManager.rememberWithKG(
                    sessionId,
                    userMessage,
                    "CHAT",
                    userNickname,
                    botName
                )

                // 8. 获取增强上下文
                enhancedContext = contextManager.getEnhancedContext(sessionId)
            } catch (e: Exception) {
                Log.e(TAG, "Knowledge graph storage failed", e)
            }
        }

        // 9. 获取 Bot 情感历史
        val botEmotionHistory = try {
            botEmotionManager.getEmotionHistory()
        } catch (e: Exception) {
            Log.e(TAG, "Getting bot emotion history failed", e)
            null
        }

        return PreprocessResult(
            userEmotionState = userEmotionState,
            botEmotionState = botEmotionState,
            emotionHistory = userEmotionHistory,
            botEmotionHistory = botEmotionHistory,
            behaviorParams = behaviorParams,
            enhancedContext = enhancedContext,
            crisisDetected = hasCrisis
        )
    }

    /** Agent 完成后存储 Bot 回复到知识图谱 */
    suspend fun postprocess(sessionId: String, botMessage: Message) {
        try {
            if (sessionId.isNotEmpty()) {
                val userNickname = preferencesStorage.userNickname ?: "用户"
                val botName = roleManager.getActiveRole()?.name ?: "助手"
                contextManager.rememberWithKG(
                    sessionId,
                    botMessage,
                    "CHAT",
                    userNickname,
                    botName
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Postprocess KG storage failed", e)
        }
    }

    private fun updatePersonalityFromRole() {
        val role = roleManager.getActiveRole()
        if (role != null && role.promptTemplate.isNotBlank()) {
            val personality = personalityParser.parse(role.promptTemplate)
            behaviorStateMachine.setPersonality(personality)
            Log.d(TAG, "personality parsed from promptTemplate: ${personality.personalityType}")
        }
    }

    /**
     * 从短期记忆中构建最近对话上下文，供情感分析使用。
     * 取最近4条消息（不含当前消息），让 LLM 能结合对话走向判断情感。
     *
     * 同时拼接用户/机器人的历史情感记录，让 LLM 能识别情感变化趋势
     * （如用户从开心→沮丧，或机器人的持续负面情绪未被安抚）。
     */
    private fun buildRecentContextForEmotion(sessionId: String): String? {
        if (sessionId.isEmpty()) return null
        val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, 5)
        // 排除最后一条（即当前用户消息，已在 preprocess 前存入），取前面的历史
        val history = if (recentMessages.size > 1) {
            recentMessages.dropLast(1).takeLast(4)
        } else {
            emptyList()
        }

        // 拼接用户历史情感（最近5条）
        val userEmotionTrend = userEmotionHistory.getRecentHistory(5).joinToString("；") { snapshot ->
            val causeSuffix = snapshot.cause?.takeIf { it.cause.isNotBlank() }?.let { "（${it.cause}）" } ?: ""
            "${snapshot.emotionType.name}(${String.format("%.2f", snapshot.intensity)})$causeSuffix"
        }

        // 拼接角色历史情感记忆（最近负面事件摘要）
        val botEmotionBrief = try {
            botEmotionManager.getEmotionHistory().generateBriefStatus(isEmotionRecovered = false)
        } catch (e: Exception) {
            ""
        }

        val hasDialog = history.isNotEmpty()
        val hasUserEmotion = userEmotionTrend.isNotBlank()
        val hasBotEmotion = botEmotionBrief.isNotBlank()

        if (!hasDialog && !hasUserEmotion && !hasBotEmotion) return null

        return buildString {
            if (hasDialog) {
                appendLine("【最近对话记录】")
                for (msg in history) {
                    val role = if (msg.sender == Sender.USER) "用户" else "助手"
                    appendLine("$role: ${msg.content.take(150)}")
                }
                appendLine()
            }
            if (hasUserEmotion) {
                appendLine("【用户历史情感（按时间从早到晚）】")
                appendLine(userEmotionTrend)
                appendLine("请结合历史情感判断当前消息的情感走向：是升温、降温、波动还是延续。")
                appendLine()
            }
            if (hasBotEmotion) {
                appendLine("【角色当前情绪记忆】")
                appendLine(botEmotionBrief)
                appendLine()
            }
        }.trimEnd()
    }
}
