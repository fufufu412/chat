package com.example.chat.infra.llm.providers.openai

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider

/**
 * OpenAI Provider
 */
class OpenAIProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
