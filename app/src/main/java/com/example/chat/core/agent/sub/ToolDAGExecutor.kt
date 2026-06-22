package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.gateway.handler.DotPathResolver
import com.example.chat.core.agent.gateway.handler.OutputExtractor
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.model.ToolDAGResult
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.response.ResponseGenerator
import com.google.gson.Gson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 工具级 DAG 执行器
 *
 * 与 gateway/handler/DAGExecutor（SubAgent 级）的区别：
 * - DAGExecutor 执行 SubAgentTask（通过 SubAgentSpawner）
 * - ToolDAGExecutor 执行 ToolCallNode（通过 ToolExecutor）
 *
 * 共享逻辑：Kahn 拓扑排序、DotPathResolver、OutputExtractor
 */
class ToolDAGExecutor(
    private val toolExecutor: ToolExecutor,
    private val gson: Gson,
    /**
     * 单次 execute_tools 调用内同时运行的工具节点数上限。
     * 用 Semaphore 兜底——无论 LLM 的 plan 如何放飞，实际并发都受控。
     * 默认 3：Termux 串行化、网络/UI 推送是真实瓶颈，超过此值收益递减且引发资源争用。
     */
    private val maxConcurrency: Int = 3,
) {
    companion object {
        private const val TAG = "ToolDAGExecutor"
    }

    /**
     * 执行工具 DAG
     */
    suspend fun execute(
        nodes: List<ToolCallNode>,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): ToolDAGResult {
        if (nodes.isEmpty()) {
            return ToolDAGResult(emptyMap(), allSuccess = true)
        }

        // 1. 构建 id → index 映射
        val idToIndex = mutableMapOf<String, Int>()
        nodes.forEachIndexed { index, node ->
            idToIndex[node.id] = index
        }

        // 2. Kahn 拓扑排序
        val layers = kahnTopologicalSort(nodes, idToIndex)
        Log.i(TAG, "DAG 分层: ${layers.size} 层, 分布: ${layers.map { it.size }}, 并发上限=$maxConcurrency")

        // 3. 逐层执行（同层节点并发，但全局受 Semaphore 限制）
        val nodeOutputs = mutableMapOf<String, ToolNodeOutput>()
        val executionOrder = mutableListOf<List<String>>()
        // Semaphore per-execute 创建：避免跨 DAG 调用相互阻塞，与 DataflowDAGExecutor 同款做法
        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))

        for ((layerIndex, layer) in layers.withIndex()) {
            Log.d(TAG, "执行第 ${layerIndex + 1}/${layers.size} 层: ${layer.map { nodes[it].id }}")
            executionOrder.add(layer.map { nodes[it].id })

            // supervisorScope：单个工具节点失败不影响同层其他节点
            val layerOutputs = supervisorScope {
                layer.map { nodeIndex ->
                    async {
                        val node = nodes[nodeIndex]
                        // ★ 限流入口：超过 maxConcurrency 的节点在此挂起等待槽位
                        semaphore.withPermit {
                            try {
                                executeNode(node, nodeOutputs, sessionId, toolExecutionCallback)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e  // 协程取消不吞掉
                            } catch (e: Exception) {
                                Log.e(TAG, "工具节点 ${node.id} 执行异常: ${e.message}", e)
                                ToolNodeOutput(
                                    nodeId = node.id,
                                    result = "执行异常: ${e.message}",
                                    isError = true,
                                    durationMs = 0
                                )
                            }
                        }
                    }
                }.awaitAll()
            }

            for (output in layerOutputs) {
                nodeOutputs[output.nodeId] = output
            }
        }

        val allSuccess = nodeOutputs.values.all { !it.isError }
        return ToolDAGResult(nodeOutputs, allSuccess, executionOrder)
    }

    /**
     * Kahn 算法拓扑排序，返回分层索引
     */
    private fun kahnTopologicalSort(
        nodes: List<ToolCallNode>,
        idToIndex: Map<String, Int>
    ): List<List<Int>> {
        val inDegree = IntArray(nodes.size)
        val dependents = Array(nodes.size) { mutableListOf<Int>() }

        nodes.forEachIndexed { index, node ->
            for (depId in node.dependsOn) {
                val depIndex = idToIndex[depId]
                if (depIndex != null) {
                    inDegree[index]++
                    dependents[depIndex].add(index)
                } else {
                    Log.w(TAG, "依赖 '$depId' 未找到对应节点，忽略")
                }
            }
        }

        val layers = mutableListOf<List<Int>>()
        val ready = mutableListOf<Int>()
        for (i in nodes.indices) {
            if (inDegree[i] == 0) ready.add(i)
        }

        val visited = mutableSetOf<Int>()
        while (ready.isNotEmpty()) {
            val layer = ready.toList()
            layers.add(layer)
            ready.clear()
            visited.addAll(layer)

            for (nodeIndex in layer) {
                for (dep in dependents[nodeIndex]) {
                    inDegree[dep]--
                    if (inDegree[dep] == 0) ready.add(dep)
                }
            }
        }

        // 循环依赖检测：强制加入未处理的节点
        if (visited.size < nodes.size) {
            val unvisited = nodes.indices.filter { it !in visited }
            Log.w(TAG, "检测到循环依赖，涉及节点: ${unvisited.map { nodes[it].id }}")
            layers.add(unvisited)
        }

        return layers
    }

    /**
     * 执行单个工具节点
     */
    private suspend fun executeNode(
        node: ToolCallNode,
        previousOutputs: Map<String, ToolNodeOutput>,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): ToolNodeOutput {
        val startTime = System.currentTimeMillis()

        // 解析 args 中的占位符
        val resolvedArgs = resolveArgsPlaceholders(node.args, node.dependsOn, previousOutputs)

        // 先通知工具开始执行（灵动岛显示 Loading）
        toolExecutionCallback?.onToolStart(node.tool, gson.toJson(resolvedArgs), null)

        val timeoutMs = toolExecutor.getTimeoutMs(node.tool)
        val toolResult = withTimeoutOrNull(timeoutMs) {
            toolExecutor.execute(node.tool, resolvedArgs, sessionId)
        }

        val result: String
        val isError: Boolean
        val isEmpty: Boolean
        if (toolResult != null) {
            result = toolResult.text
            isError = toolResult.isError
            isEmpty = toolResult.isEmpty
        } else {
            result = "错误: 工具执行超时"
            isError = true
            isEmpty = false
        }

        // 通知工具执行结果（灵动岛显示 Success/Error）
        toolExecutionCallback?.onToolResult(node.tool, result, isError, toolResult?.serverId, toolResult?.invokeResult)
        // 透传系统 extra（LLM 不可见的元数据）
        if (!toolResult?.extra.isNullOrEmpty()) {
            toolExecutionCallback?.onToolExtra(node.tool, toolResult!!.extra)
        }

        val output: Map<String, Any?> = toolResult?.structured?.takeIf { it.isNotEmpty() }
            ?: OutputExtractor.extract(result, gson)
        val durationMs = System.currentTimeMillis() - startTime
        Log.d(TAG, "[${node.id}] ${node.tool} ${if (isError) "失败" else "成功"} (${durationMs}ms)")

        return ToolNodeOutput(
            nodeId = node.id,
            result = result,
            isError = isError,
            output = output,
            durationMs = durationMs,
            isEmpty = isEmpty
        )
    }

    /**
     * 解析 args Map 中的占位符引用
     *
     * 支持：{{nodeId}}, {{nodeId.output.field}}, {{nodeId.result}}
     * 遍历所有 String 值做正则替换
     */
    private fun resolveArgsPlaceholders(
        args: Map<String, Any?>,
        dependsOn: List<String>,
        nodeOutputs: Map<String, ToolNodeOutput>
    ): Map<String, Any?> {
        if (dependsOn.isEmpty() || nodeOutputs.isEmpty()) return args

        val depIds = dependsOn.toSet()
        return args.mapValues { (_, value) ->
            resolveValue(value, depIds, nodeOutputs)
        }
    }

    private fun resolveValue(
        value: Any?,
        depIds: Set<String>,
        nodeOutputs: Map<String, ToolNodeOutput>
    ): Any? {
        return when (value) {
            is String -> resolveStringPlaceholders(value, depIds, nodeOutputs)
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                (value as Map<String, Any?>).mapValues { (_, v) ->
                    resolveValue(v, depIds, nodeOutputs)
                }
            }
            is List<*> -> value.map { resolveValue(it, depIds, nodeOutputs) }
            else -> value
        }
    }

    private fun resolveStringPlaceholders(
        text: String,
        depIds: Set<String>,
        nodeOutputs: Map<String, ToolNodeOutput>
    ): String {
        if (!text.contains("{{")) return text

        var resolved = text
        for (depId in depIds) {
            val nodeOutput = nodeOutputs[depId] ?: continue
            val pattern = Regex("\\{\\{${Regex.escape(depId)}(?:\\.([^}]+))?\\}\\}")
            resolved = pattern.replace(resolved) { match ->
                val path = match.groupValues[1]
                resolvePath(path, nodeOutput)
            }
        }
        return resolved
    }

    private fun resolvePath(path: String, nodeOutput: ToolNodeOutput): String {
        return when {
            path.isEmpty() || path == "result" -> nodeOutput.result
            path == "output" -> {
                if (nodeOutput.output.isEmpty()) nodeOutput.result
                else gson.toJson(nodeOutput.output)
            }
            path.startsWith("output.") -> {
                val subPath = path.removePrefix("output.")
                val value = DotPathResolver.resolveAsString(subPath, nodeOutput.output, gson)
                value.ifEmpty { nodeOutput.result }
            }
            else -> nodeOutput.result
        }
    }
}
