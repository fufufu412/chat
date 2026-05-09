package com.example.chat.core.response.strategy

import android.util.Log
import com.example.chat.core.intent.IntentType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 响应策略工厂 - 管理所有策略实例
 * 使用依赖注入自动注册所有策略
 */
@Singleton
class ResponseStrategyFactory @Inject constructor(
    private val chatStrategy: ChatStrategy,
    private val mcpInvokeStrategy: McpInvokeStrategy,
    private val localToolCallStrategy: LocalToolCallStrategy,
    private val imageGenerateStrategy: ImageGenerateStrategy,
    private val voiceInputStrategy: VoiceInputStrategy,
    private val systemCommandStrategy: SystemCommandStrategy,
    private val roleSwitchStrategy: RoleSwitchStrategy,
    private val modelSwitchStrategy: ModelSwitchStrategy
) {

    private val strategies: MutableMap<IntentType, ResponseStrategy> = mutableMapOf()

    init {
        registerStrategies()
    }

    /**
     * 注册所有策略
     */
    fun registerStrategies() {
        register(chatStrategy)
        register(mcpInvokeStrategy)
        register(localToolCallStrategy)
        register(imageGenerateStrategy)
        register(voiceInputStrategy)
        register(systemCommandStrategy)
        register(roleSwitchStrategy)
        register(modelSwitchStrategy)

        Log.d("ResponseStrategyFactory", "Registered ${strategies.size} strategies: ${strategies.keys}")
    }

    /**
     * 注册单个策略
     */
    fun register(strategy: ResponseStrategy) {
        strategies[strategy.supportedIntent] = strategy
    }

    /**
     * 根据意图类型获取对应的策略
     * 如果没有找到匹配的策略，返回默认的聊天策略
     */
    fun getStrategy(intent: IntentType): ResponseStrategy {
        return strategies[intent] ?: chatStrategy.also {
            Log.d("ResponseStrategyFactory", "No strategy found for $intent, using default ChatStrategy")
        }
    }

    /**
     * 检查是否有支持该意图的策略
     */
    fun hasStrategy(intent: IntentType): Boolean {
        return strategies.containsKey(intent)
    }

    /**
     * 获取所有已注册的策略
     */
    fun getAllStrategies(): Map<IntentType, ResponseStrategy> {
        return strategies.toMap()
    }
}