package com.example.chat.core.agent.tool.artifact

import com.example.chat.core.agent.tool.ToolExecuteResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 脚本产物拦截器。
 *
 * P1 协议化重构:
 * - 监听 [ToolExecuteResult.outputArtifact] 是 [ToolArtifact.ScriptOutputArtifact] 的情况
 * - 通过 [ToolArtifactBus] 推送给 UI 层(ChatViewModel / 任务卡片)
 *
 * 设计动机:复用现有 [ToolInterceptorChain] 模式,新增 artifact 类型只需:
 *  1. 在 [ToolArtifact] 加子类
 *  2. 写一个 [ToolInterceptor] 实现
 *  3. 在 [ToolInterceptorChain] 注册
 *
 * 触发条件:executeScript 等长输出工具,经 [com.example.chat.core.agent.infra.ObservationEnricher]
 * 落盘后 fill result.outputArtifact。
 */
@Singleton
class ScriptOutputInterceptor @Inject constructor(
    private val bus: ToolArtifactBus
) : ToolInterceptor {

    override suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int {
        val artifact = result.outputArtifact ?: return 0
        if (artifact !is ToolArtifact.ScriptOutputArtifact) return 0
        return if (bus.tryPublish(artifact)) 1 else 0
    }
}
