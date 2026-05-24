package com.example.chat.infra.llm.providers

import com.example.chat.core.role.ModelConfig

/**
 * DeepSeek Provider
 * API: https://platform.deepseek.com/docs
 */
class DeepSeekProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
