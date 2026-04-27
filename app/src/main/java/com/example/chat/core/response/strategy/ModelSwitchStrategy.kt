package com.example.chat.core.response.strategy

import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 模型切换策略 - 处理模型切换意图
 */
@Singleton
class ModelSwitchStrategy @Inject constructor() : ResponseStrategy {

    override val supportedIntent: IntentType = IntentType.MODEL_SWITCH

    override suspend fun generate(request: GenerationRequest): StrategyResult {
        val response = Response.TextResponse(
            text = "模型已切换",
            metadata = ResponseMetadata(intent = IntentType.MODEL_SWITCH)
        )
        return StrategyResult(response = response)
    }
}