package com.example.chat.core.agent.gateway

import android.util.Log
import com.example.chat.core.agent.protocol.AgentResponse

/**
 * Gateway 可观测性接口
 */
interface GatewayObserver {
    fun onRequestReceived(rawLength: Int, protocol: String)
    fun onValidationResult(result: ValidationResult)
    fun onHandlerStart(actionType: String)
    fun onHandlerComplete(actionType: String, response: AgentResponse, durationMs: Long)
    fun onError(phase: String, error: String)
}

/**
 * 默认 Log 实现
 */
class LogGatewayObserver : GatewayObserver {
    companion object {
        private const val TAG = "AgentGateway"
    }

    override fun onRequestReceived(rawLength: Int, protocol: String) {
        Log.d(TAG, "[Gateway] 协议=$protocol, 原始长度=$rawLength")
    }

    override fun onValidationResult(result: ValidationResult) {
        if (!result.isValid) {
            Log.w(TAG, "[Gateway] 验证失败: ${result.errors}")
        }
    }

    override fun onHandlerStart(actionType: String) {
        Log.d(TAG, "[Gateway] 开始处理: $actionType")
    }

    override fun onHandlerComplete(actionType: String, response: AgentResponse, durationMs: Long) {
        Log.d(TAG, "[Gateway] 完成处理: $actionType, 耗时=${durationMs}ms, 成功=${response.success}")
    }

    override fun onError(phase: String, error: String) {
        Log.e(TAG, "[Gateway] $phase 错误: $error")
    }
}
