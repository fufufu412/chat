package com.example.chat.infra.llm.providers.deepseek

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider
import javax.inject.Inject

/**
 * DeepSeek Provider
 * API: https://platform.deepseek.com/docs
 */
class DeepSeekProvider @Inject constructor(
    config: ModelConfig,
    connector: DefaultLLMConnector
) : OpenAICompatibleProvider(config, connector)
