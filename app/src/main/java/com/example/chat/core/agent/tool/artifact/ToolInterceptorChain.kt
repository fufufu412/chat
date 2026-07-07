package com.example.chat.core.agent.tool.artifact

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecuteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 拦截器链（Spring DispatcherServlet 风格的集中调度）。
 *
 * 持有所有 [ToolInterceptor] 实例，按注册顺序串行执行。
 * 每个拦截器独立把 [ToolExecuteResult] 转换为 [ToolArtifact] 并发布到 [ToolArtifactBus]。
 *
 * 拦截器实现：
 * - [FilePathInterceptor] — createFile / createSkill / updateSkill → FileArtifact
 * - [McpAppInterceptor] — MCP ui:// 资源 → McpAppArtifact
 * - [ImageGenInterceptor] — generateImage → ImageArtifact
 * - [ScriptOutputInterceptor] — executeScript 长输出 → ScriptOutputArtifact (P1 协议化重构)
 *
 * 线程模型：用内部 SupervisorJob scope 异步发布，拦截器链整体不阻塞 ReactRunner 主循环
 * （单个 intercept 调用只是几个 map 查找 + tryEmit，开销 < 1ms）。
 */
@Singleton
class ToolInterceptorChain @Inject constructor(
    private val filePathInterceptor: FilePathInterceptor,
    private val mcpAppInterceptor: McpAppInterceptor,
    private val imageGenInterceptor: ImageGenInterceptor,
    private val scriptOutputInterceptor: ScriptOutputInterceptor,
    private val bus: ToolArtifactBus
) {
    companion object {
        private const val TAG = "ToolInterceptorChain"
    }

    /** 全局唯一 scope，所有拦截器发布 artifact 用 */
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val interceptors: List<ToolInterceptor> = listOf(
        filePathInterceptor,
        mcpAppInterceptor,
        imageGenInterceptor,
        scriptOutputInterceptor
    )

    /**
     * 拦截器入口（供 ReactRunner 调用）。
     *
     * 失败容错：单个拦截器抛出异常不影响其他拦截器，也不影响主循环。
     */
    fun interceptAll(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ) {
        if (result.isError) return  // 错误结果不产生 artifact
        for (interceptor in interceptors) {
            try {
                scope.launch {
                    val n = interceptor.intercept(toolName, args, result)
                    if (n > 0) Log.d(TAG, "${interceptor.name} 发布 $n 个 artifact from $toolName")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Interceptor ${interceptor.name} failed: ${e.message}", e)
            }
        }
    }
}