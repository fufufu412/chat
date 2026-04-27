package com.example.chat.core.response.strategy

import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 语音输入策略 - 处理语音输入意图
 */
@Singleton
class VoiceInputStrategy @Inject constructor() : ResponseStrategy {

    override val supportedIntent: IntentType = IntentType.VOICE_INPUT

    override suspend fun generate(request: GenerationRequest): StrategyResult {
        val response = Response.VoiceResponse(
            audioData = ByteArray(0),
            duration = 0,
            metadata = ResponseMetadata(intent = IntentType.VOICE_INPUT)
        )
        return StrategyResult(response = response)
    }
}