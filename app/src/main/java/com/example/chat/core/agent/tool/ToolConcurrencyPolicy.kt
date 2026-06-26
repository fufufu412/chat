package com.example.chat.core.agent.tool

import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.protocol.ToolCall

/**
 * 工具并发策略：判定同轮次多个 tool_call 能否并行执行。
 *
 * 规则：
 * 1. 内建元工具（finish / ask_user / delegate_tasks / load_skill）永远串行；
 * 2. 会修改设备状态或文件内容的写工具，按资源路径分组，同路径串行；
 * 3. Termux 工具（execute / executeScript / checkEnvironment）必须串行：
 *    Termux 端的 RUN_COMMAND service 对并发 Intent 处理不稳定 —— 它按到达顺序串行
 *    派发 worker，但对 PendingIntent callback 的去重策略会让后发 Intent 的回调被覆盖，
 *    表现为"静默失败"。这是 Termux:API 自身的限制，我们用 Android 层强制串行绕开；
 * 4. 人工协助工具（askUser）必须串行：HumanAssistManager 内部有请求排队机制，
 *    但 Overlay 同一时间只能显示一个弹窗，并行调用会导致 SharedFlow 请求覆盖，
 *    此层串行化从源头避免并行 askUser 导致的请求丢失；
 * 5. 其余工具默认并发。
 *
 * 注意：设备写操作在 [ToolExecutor] 内部还会被 [deviceMutex] 串行化，
 * 本层分组只是减少无意义的并发调度。
 */
object ToolConcurrencyPolicy {

    /** 已知的写工具集合（会修改外部状态）。 */
    private val WRITE_TOOLS = setOf(
        // 设备操控
        "tap", "longPress", "inputText", "swipe",
        "a11yTap", "a11yLongPress", "a11ySwipe", "a11yInputText",
        "pressBack", "pressHome",
        "globalAction", "clickByText", "scrollToFind",
        // 文件写操作
        "createFile", "writeFile", "appendFile", "deleteFile", "moveFile", "copyFile"
    )

    /**
     * Termux 脚本/命令工具集合。
     *
     * 全部强制串行。Termux RunCommandService 底层是单 worker + 单 PendingIntent
     * dispatch 队列，并发 Intent 会被它串行执行但 callback 会丢失，因此这里强制走串行组。
     */
    private val TERMUX_TOOLS = setOf("execute", "executeScript", "checkEnvironment")

    /**
     * 人工协助工具集合。
     *
     * 全部强制串行。askUser 内部走 HumanAssistManager 请求排队机制，
     * Overlay 同一时间只能显示一个弹窗；此层串行化从源头避免并行 askUser
     * 导致的 SharedFlow 请求覆盖和意外超时。
     */
    private val HUMAN_ASSIST_TOOLS = setOf("askUser")

    /**
     * 将 tool_call 列表分组。
     *
     * @return 每个组内的 tool_call 要么串行执行，要么可并发执行。
     *         调用方应顺序处理各组；组内若为并发组则并行执行。
     */
    fun group(toolCalls: List<ToolCall>, writeConflictDetection: Boolean): List<ToolGroup> {
        if (toolCalls.size <= 1) {
            return toolCalls.map { ToolGroup.Serial(listOf(it)) }
        }

        val groups = mutableListOf<ToolGroup>()
        val readBuffer = mutableListOf<ToolCall>()
        val writeBuffers = mutableMapOf<String, MutableList<ToolCall>>()

        fun flushReadBuffer() {
            if (readBuffer.isNotEmpty()) {
                groups.add(ToolGroup.Concurrent(readBuffer.toList()))
                readBuffer.clear()
            }
        }

        fun flushWriteBuffers() {
            writeBuffers.values.forEach { list ->
                if (list.isNotEmpty()) {
                    // 同一资源路径的写工具串行执行
                    groups.add(ToolGroup.Serial(list.toList()))
                }
            }
            writeBuffers.clear()
        }

        fun flushNonBuiltin() {
            flushReadBuffer()
            flushWriteBuffers()
        }

        for (toolCall in toolCalls) {
            val name = toolCall.function.name
            when {
                name in BuiltinToolNames.ALL -> {
                    // 内建工具强制打断当前分组，单独串行
                    flushNonBuiltin()
                    groups.add(ToolGroup.Serial(listOf(toolCall)))
                }
                name in TERMUX_TOOLS -> {
                    // Termux 命令串行执行：Termux 端 RUN_COMMAND service 对并发 Intent
                    // 的 callback 去重不稳定，Android 层强制串行最稳。
                    flushNonBuiltin()
                    groups.add(ToolGroup.Serial(listOf(toolCall)))
                }
                name in HUMAN_ASSIST_TOOLS -> {
                    // 人工协助工具串行执行：Overlay 同一时间只能显示一个弹窗，
                    // 并行 askUser 会导致请求覆盖和意外超时。
                    flushNonBuiltin()
                    groups.add(ToolGroup.Serial(listOf(toolCall)))
                }
                name in WRITE_TOOLS -> {
                    readBuffer.clear() // 写工具前不要与读工具同批并发
                    val key = if (writeConflictDetection) resourceKeyOf(toolCall) else name
                    writeBuffers.getOrPut(key) { mutableListOf() }.add(toolCall)
                }
                else -> {
                    flushWriteBuffers() // 读工具前先把写工具刷掉
                    readBuffer.add(toolCall)
                }
            }
        }
        flushNonBuiltin()

        return groups
    }

    /**
     * 从工具参数中提取资源标识（path / filePath / fileName / url 等）。
     * 提取失败时回退到工具名，使同工具名串行。
     */
    private fun resourceKeyOf(toolCall: ToolCall): String {
        val args = toolCall.function.arguments
        if (args.isBlank()) return toolCall.function.name
        return try {
            val obj = com.google.gson.JsonParser.parseString(args).asJsonObject
            val candidates = listOf("path", "filePath", "file_name", "fileName", "url", "uri", "target")
            for (key in candidates) {
                if (obj.has(key)) {
                    val value = obj.get(key)
                    if (value != null && !value.isJsonNull) {
                        return value.asString?.takeIf { it.isNotBlank() } ?: toolCall.function.name
                    }
                }
            }
            toolCall.function.name
        } catch (e: Exception) {
            toolCall.function.name
        }
    }

    /** 工具分组结果。 */
    sealed class ToolGroup(val toolCalls: List<ToolCall>) {
        /** 组内串行执行。 */
        class Serial(toolCalls: List<ToolCall>) : ToolGroup(toolCalls)

        /** 组内可并发执行。 */
        class Concurrent(toolCalls: List<ToolCall>) : ToolGroup(toolCalls)
    }
}
