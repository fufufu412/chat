package com.example.chat.infra.llm

import com.example.chat.core.role.ModelConfig

/**
 * Qwen Provider (Alibaba Cloud / DashScope)
 * API: https://help.aliyun.com/zh/dashscope/
 */
class QwenProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
