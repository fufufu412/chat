package com.example.chat.core.response.strategy

import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 系统命令策略 - 处理系统命令意图
 */
@Singleton
class SystemCommandStrategy @Inject constructor() : ResponseStrategy {

    override val supportedIntent: IntentType = IntentType.SYSTEM_COMMAND

    override suspend fun generate(request: GenerationRequest): StrategyResult {
        val response = Response.TextResponse(
            text = "系统命令已执行",
            metadata = ResponseMetadata(intent = IntentType.SYSTEM_COMMAND)
        )
        return StrategyResult(response = response)
    }
}