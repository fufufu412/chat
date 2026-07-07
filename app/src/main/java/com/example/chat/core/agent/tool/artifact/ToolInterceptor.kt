package com.example.chat.core.agent.tool.artifact

import com.example.chat.core.agent.tool.ToolExecuteResult

/**
 * 工具结果拦截器（Spring AOP 风格的 afterReturning 拦截点）。
 *
 * 设计动机：
 * - 仿 Spring 的 MethodInterceptor / HandlerInterceptor：拦截器只关心自己的转换逻辑
 * - 把「createFile → 文件卡片」「MCP ui:// → MCP App 卡片」「generateImage → 图片推送」
 *   等 UI 副作用从 AgentChatCoordinator 的巨型 if-else 中抽出
 * - 新增 artifact 类型只需实现此接口并注册到 [ToolInterceptorChain]
 *
 * 执行时机：tool 成功执行后、tool response 写入 message history **之后**。
 *
 * 拦截器不修改 [ToolExecuteResult] 本身，只负责发布 [ToolArtifact]。
 */
interface ToolInterceptor {
    /** 拦截器名（用于日志和禁用诊断） */
    val name: String get() = this::class.java.simpleName

    /**
     * 处理 tool 结果，决定是否发布一个或多个 [ToolArtifact]。
     *
     * @return 发布的 artifact 数量（0 表示无 artifact）。拦截器链用此值做日志。
     */
    suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int
}