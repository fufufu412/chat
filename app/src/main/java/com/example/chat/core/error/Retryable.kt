package com.example.chat.core.error

/**
 * Marker interface: 该 AgentError 子类参与重试策略。
 * 由 ExponentialBackoff 等 RetryPolicy 实现识别。
 */
sealed interface Retryable
