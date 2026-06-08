package com.example.chat.core.agent.protocol

import android.util.Log

/**
 * 协议注册表，支持多版本共存和自动检测
 *
 * autoDetect 按注册顺序（新版本优先）逐个尝试 decode，
 * 返回第一个成功的。这解决了"无法区分旧格式和解析失败"的核心问题。
 *
 * 线程安全：register/get/current/autoDetect 可能在不同协程中并发调用，
 * 内部使用 synchronized 保护 LinkedHashMap 的读写一致性。
 */
object ProtocolRegistry {
    private const val TAG = "ProtocolRegistry"

    private val lock = Any()
    // 按注册顺序保存，新版本后注册
    private val protocols = linkedMapOf<String, AgentProtocol>()

    fun register(protocol: AgentProtocol) {
        synchronized(lock) {
            protocols[protocol.version] = protocol
        }
        Log.d(TAG, "注册协议: ${protocol.version}")
    }

    fun get(version: String): AgentProtocol? = synchronized(lock) {
        protocols[version]
    }

    /** 获取最新注册的协议 */
    fun current(): AgentProtocol = synchronized(lock) {
        protocols.values.lastOrNull()
            ?: throw IllegalStateException("没有注册任何协议")
    }

    /**
     * 自动检测协议版本：新版本优先尝试 decode，返回第一个成功的
     */
    fun autoDetect(llmOutput: String): Pair<AgentProtocol, AgentRequest>? {
        val snapshot = synchronized(lock) { protocols.values.toList() }
        // 新版本优先（在快照上迭代，避免持锁时间过长）
        for (protocol in snapshot.reversed()) {
            try {
                protocol.decode(llmOutput)?.let {
                    Log.d(TAG, "协议自动检测命中: ${protocol.version}")
                    return protocol to it
                }
            } catch (e: Exception) {
                Log.w(TAG, "协议 ${protocol.version} 解码异常: ${e.message}")
            }
        }
        Log.w(TAG, "所有协议均无法解析 LLM 输出")
        return null
    }

    /** 清除所有注册（用于测试） */
    fun clear() {
        synchronized(lock) {
            protocols.clear()
        }
    }
}
