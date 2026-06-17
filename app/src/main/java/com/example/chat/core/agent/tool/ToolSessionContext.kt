package com.example.chat.core.agent.tool

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * LOCAL 工具执行时携带的 sessionId 协程上下文元素
 *
 * 背景：HumanAssistTool.askUser 之前硬编码 `sessionId = "current"`，导致多 session 并发
 * 时所有 askUser 共享同一个 session 计数，3 次频率限制一触即发、全 session 不可用。
 *
 * 方案：ToolExecutor.execute() 入口通过 withContext 把 sessionId 装入协程上下文，
 * 工具内部通过 [currentToolSessionId] suspend 扩展读取真实 sessionId。
 *
 * 选择协程 Context 而非 ThreadLocal 的原因：HumanAssistTool 内部使用
 * `withContext(Dispatchers.IO)` 切线程，ThreadLocal 会被吃掉；
 * 协程 Context 通过 Kotlin 协程框架跨 dispatcher 自动继承。
 */
class ToolSessionContext(
    val sessionId: String
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolSessionContext>
}

/**
 * 读取当前协程上下文中的 tool sessionId。
 *
 * 若调用栈没有安装 [ToolSessionContext]（例如测试场景），返回 `"current"`
 * 以保持向后兼容（旧代码的兜底值）。
 */
suspend fun currentToolSessionId(): String {
    return currentCoroutineContext()[ToolSessionContext]?.sessionId ?: "current"
}
