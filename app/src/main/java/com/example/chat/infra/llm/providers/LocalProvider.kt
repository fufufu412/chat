package com.example.chat.infra.llm.providers

import com.example.chat.core.role.ModelConfig

/**
 * Local Provider (Ollama, vLLM, etc.)
 */
class LocalProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
