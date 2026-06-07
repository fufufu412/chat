package com.example.chat.infra.llm.providers.local

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider
import javax.inject.Inject

/**
 * Local Provider (Ollama, vLLM, etc.)
 */
class LocalProvider @Inject constructor(
    config: ModelConfig,
    connector: DefaultLLMConnector
) : OpenAICompatibleProvider(config, connector)
