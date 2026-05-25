package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.emotion.analyzer.EmotionAnalyzer
import com.example.chat.core.emotion.behavior.BehaviorParams
import com.example.chat.core.emotion.behavior.BehaviorStateMachine
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.intent.IntentType
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message
import com.example.chat.core.personality.PersonalityParser
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 消息预处理器
 * 在 Agent 执行前完成本地预处理（无 LLM 调用）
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
    private val userEmotionHistory: UserEmotionHistory,
    private val botEmotionManager: BotEmotionManager,
    private val behaviorStateMachine: BehaviorStateMachine,
    private val contextManager: ContextManager,
    private val preferencesStorage: PreferencesStorage,
    private val roleManager: RoleManager,
    private val personalityParser: PersonalityParser
) {
    companion object {
        private const val TAG = "MessagePreprocessor"
    }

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
     * 预处理用户消息
     * 从 ChatIntentProcessor.preprocess() 完整迁移
     */
    suspend fun preprocess(
        sessionId: String,
        userMessage: Message
    ): PreprocessResult {
        return try {
            // 0. 解析并设置人格特质
            updatePersonalityFromRole()

            // 1. 分析用户情感
            val userEmotionState = emotionAnalyzer.analyzeUserInput(userMessage.content)
            Log.d(TAG, "User emotion: ${userEmotionState.getEmotionLabel()}, intensity: ${userEmotionState.intensity}")

            // 2. 记录情感历史
            userEmotionHistory.addEmotion(userEmotionState)

            // 3. 更新 Bot 情绪状态
            botEmotionManager.updateOnUserMessage(userMessage.content, userEmotionState)

            // 4. 获取 Bot 当前情绪状态
            val botEmotionState = botEmotionManager.getCurrentState()

            // 5. 危机检测
            val hasCrisis = userEmotionState.textPreview.let { preview ->
                val crisisKeywords = listOf("自杀", "不想活", "活着没意思", "想死", "自残")
                crisisKeywords.any { keyword -> preview.contains(keyword) }
            }

            // 6. 计算行为参数
            val behaviorParams = behaviorStateMachine.updateParams(
                botEmotion = botEmotionState,
                userEmotion = userEmotionState,
                hasCrisis = hasCrisis
            )

            Log.d(TAG, "Behavior params: warmth=${String.format("%.2f", behaviorParams.warmth)}, " +
                    "coldness=${String.format("%.2f", behaviorParams.coldness)}, " +
                    "restricted=${behaviorParams.isRestrictedOutputMode}, " +
                    "desc=${behaviorParams.behaviorDescription}")

            // 7. 存入知识图谱
            var enhancedContext: ConversationContext? = null
            if (sessionId.isNotEmpty()) {
                val userNickname = preferencesStorage.userNickname ?: "用户"
                val botName = roleManager.getActiveRole()?.name ?: "助手"
                contextManager.rememberWithKG(
                    sessionId,
                    userMessage,
                    IntentType.CHAT, // 统一使用 CHAT，后续删除 IntentType 时改为字符串
                    userNickname,
                    botName
                )

                // 8. 获取增强上下文
                enhancedContext = contextManager.getEnhancedContext(sessionId)
            }

            // 9. 获取 Bot 情感历史
            val botEmotionHistory = botEmotionManager.getEmotionHistory()

            PreprocessResult(
                userEmotionState = userEmotionState,
                botEmotionState = botEmotionState,
                emotionHistory = userEmotionHistory,
                botEmotionHistory = botEmotionHistory,
                behaviorParams = behaviorParams,
                enhancedContext = enhancedContext,
                crisisDetected = hasCrisis
            )
        } catch (e: Exception) {
            Log.e(TAG, "Preprocess failed, using defaults", e)
            PreprocessResult()
        }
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
                    IntentType.CHAT,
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
}
