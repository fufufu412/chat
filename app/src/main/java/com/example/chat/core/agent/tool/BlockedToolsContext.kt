package com.example.chat.core.agent.tool

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 子代理执行时携带的「禁止工具名单」协程上下文元素。
 *
 * 场景：当子代理角色为 [com.example.chat.core.agent.subagent.SubAgentRole.LEAF] 时，
 * 父代理通过本上下文告知下层工具调度器：某些工具（如 delegate_tasks）不应被执行。
 *
 * 选择协程 Context 的原因与 [ToolSessionContext] 一致：子代理内部可能切换 dispatcher，
 * ThreadLocal 会丢失，而协程上下文可跨 dispatcher 继承。
 */
class BlockedToolsContext(
    val blockedTools: Set<String>
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BlockedToolsContext>
}

/**
 * 读取当前协程上下文中的禁止工具集合。
 *
 * 若调用栈没有安装 [BlockedToolsContext]，返回空集合（无限制）。
 */
fun CoroutineContext.blockedTools(): Set<String> {
    return this[BlockedToolsContext]?.blockedTools ?: emptySet()
}
