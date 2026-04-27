package com.example.chat.core.response.strategy

import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 角色切换策略 - 处理角色切换意图
 */
@Singleton
class RoleSwitchStrategy @Inject constructor() : ResponseStrategy {

    override val supportedIntent: IntentType = IntentType.ROLE_SWITCH

    override suspend fun generate(request: GenerationRequest): StrategyResult {
        val response = Response.TextResponse(
            text = "角色已切换",
            metadata = ResponseMetadata(intent = IntentType.ROLE_SWITCH)
        )
        return StrategyResult(response = response)
    }
}