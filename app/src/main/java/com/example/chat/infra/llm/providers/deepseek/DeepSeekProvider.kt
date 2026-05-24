package com.example.chat.infra.llm.providers.deepseek

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider

/**
 * DeepSeek Provider
 * API: https://platform.deepseek.com/docs
 */
class DeepSeekProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
