package com.example.chat.infra.llm.providers.openai

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider
import javax.inject.Inject

/**
 * OpenAI Provider
 */
class OpenAIProvider @Inject constructor(
    config: ModelConfig,
    connector: DefaultLLMConnector
) : OpenAICompatibleProvider(config, connector)
