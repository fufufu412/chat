package com.example.chat.infra.llm.providers.qwen

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider

/**
 * Qwen Provider (Alibaba Cloud / DashScope)
 * API: https://help.aliyun.com/zh/dashscope/
 */
class QwenProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
