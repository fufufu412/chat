package com.example.chat.infra.llm.stream

/**
 * SSE 流式调用结构化回调
 *
 * 每收到一帧增量都会 [onDelta]；底层错误会落到 streamComplete 返回的 Result.failure，
 * 解析层无法继续时也会触发 [onError]（用于 UI 终端打印失败日志，但不影响最终返回值）。
 */
interface StreamCallback {
    fun onDelta(delta: StreamDelta)
    fun onError(e: Throwable) {}
}
