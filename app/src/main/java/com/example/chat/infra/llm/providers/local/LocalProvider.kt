package com.example.chat.infra.llm.providers.local

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider

/**
 * Local Provider (Ollama, vLLM, etc.)
 */
class LocalProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
